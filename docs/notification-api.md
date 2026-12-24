# Notification API contract

See [API & Routes](api.md) for HTTP status codes, creation retries and complete request and response examples. This page describes the fields a caller can save and the [submission contract](#submission-fisb-67). Use the [supporting documents API](document-api.md) for attachments, not a notification PATCH.

## Request and response fields

`GET /notifications/{id}` requires `X-Organisation-Id` from a trusted caller acting for the authenticated viewer. The primary read matches both the ID and organisation, and the status when specified. For a receipt, use `GET /notifications/{id}?status=SUBMITTED`. A draft on this read, another organisation's record and an unknown ID all return `404`. The original signer and the browser's active draft are not part of this read.

Both writes require a non-blank JSON string `organisationId` and a nested `notification` object. The organisation identifies the owner on creation and must match that owner on update.

- [POST](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/SaveNotificationRequest.java) accepts only `transport` inside `notification`. It is required.
- `createdBy` is optional creation-only metadata. It contains a non-blank `userId` and `actingAs` equal to `IMPORTER` or `AGENT`. The frontend supplies it from the authenticated agent session on first save, not from form fields. It is returned unchanged and must match on a creation replay.
- [PATCH](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/NotificationFields.java) accepts one or more of `transport`, `arrival`, `countryOfExport` and `commodities`, with `ched` required for some countries. A single request can combine these sections. Omit sections to leave them unchanged; an empty `notification` or an explicit `null` section is invalid.

Unknown fields, trailing JSON, numeric enum values and non-string organisation IDs are rejected. Do not send the old flat `transportMethod`, private `creationRequest`, server-owned fields such as `id`, `status`, timestamps or `exportRegion`, or read-only sections such as `documents` and `fieldProvenance`.

The [response](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/NotificationResponse.java) exposes the notification ID, reference, organisation, status, UTC timestamps and nested content. It omits absent optional properties and MongoDB mapping fields. GET and PATCH can return stored fields that neither write accepts, including document references and provenance. See [ADR 0001](adr/0001-canonical-notification-contract.md) and [ADR 0002](adr/0002-idempotent-creation-replay.md) for the JSON and replay decisions.

## Transport mode

`notification.transport.mode` must be exactly `VESSEL`, `AIR_FREIGHT` or `ROAD_VEHICLE`. Changing the mode does not clear stored transport details such as a vessel name, flight number or vehicle registration. The API does not reconcile those fields with the new mode.

## Arrival details

Supply all three [arrival fields](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ArrivalFields.java) as strings in `notification.arrival`:

|         Field         |                                                           Rule                                                           |
|-----------------------|--------------------------------------------------------------------------------------------------------------------------|
| `portOfEntry`         | Upper-case code matching `^[A-Z0-9-]+$`. The backend does not check a port list or match the port to the transport mode. |
| `expectedArrivalDate` | Real calendar date in `YYYY-MM-DD` format.                                                                               |
| `expectedArrivalTime` | 24-hour local time in `HH:mm` format.                                                                                    |

The service interprets the date and time in `Europe/London` and returns `expectedArrivalAt` in UTC. It rejects a time skipped when clocks go forward. If clocks go back and the time occurs twice, it uses the earlier instant: `2027-10-31` at `01:30` becomes `2027-10-31T00:30:00Z`.

[ExpectedArrival](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ExpectedArrival.java) rejects instants before the application clock, but accepts equality. Both a skipped time and a past arrival produce an error at `notification.arrival.expectedArrivalTime`. A later PATCH that omits arrival does not revalidate it.

Neither `expectedArrivalAt` nor `borderControlPost` is writable. A stored border control post is retained even if the port changes.

## Country of export and CHED reference

`notification.countryOfExport` must match `^[A-Z]{2}$`. The backend checks the format, not whether the code identifies a real country. It derives `notification.exportRegion` using the [EU-27 code list](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/ExportRegion.java).

|    Country supplied     | Derived region  |                       Required action                       |
|-------------------------|-----------------|-------------------------------------------------------------|
| EU-27 member            | `EU`            | Omit `ched`. The service removes any previously saved CHED. |
| Any other accepted code | `REST_OF_WORLD` | Supply `ched.reference` in the same request.                |

A CHED without a country is invalid, even if the draft already has a country. The [reference](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ChedFields.java) must start with `CHEDP.GB.` followed by four digits, a dot and seven digits, for example `CHEDP.GB.2026.1234567`. The `GB` segment is fixed; the backend does not compare it to the country of export or check the year range.

## Commodity details

Supplying `notification.commodities` replaces the entire list. It must contain at least one [commodity](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/CommodityFields.java), each with at least one [species](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/SpeciesFields.java). For example, this PATCH uses a pairing in the bundled reference data:

```json
{
  "organisationId": "importer-123",
  "notification": {
    "commodities": [
      {
        "commodityCode": "03021400",
        "species": [
          {"speciesCode": "SAL", "netWeightKg": 12.5}
        ],
        "totalNetWeightKg": 12.5
      }
    ]
  }
}
```

- `commodityCode` and `speciesCode` must be non-blank strings. Each commodity must be unique in the request and each species unique within its commodity. The backend trims codes and ignores case for comparison, but saves the submitted codes.
- Each species must belong to the selected commodity. The backend ignores submitted `description`, `commonName` and `scientificName` values and uses the matched reference records. It omits `scientificName` if none is available.
- Weights must be finite JSON numbers, not quoted strings. Each species requires a positive `netWeightKg`; optional `netFisheryProductWeightKg` must also be positive when provided.
- `totalNetWeightKg` is required. `totalNetFisheryProductWeightKg` is optional. [Totals](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ValidCommodityTotals.java) must be non-negative and equal the corresponding sums. If no species declares a fishery product weight, its sum is zero.

Invalid selections return `400` with a field path such as `notification.commodities[0].species[0].speciesCode`. No part of the PATCH is saved if validation or reference lookup fails.

### Commodity reference data

[CommodityReferenceData](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/CommodityReferenceData.java) checks for duplicate codes before loading data. The first lookup sends a GET to the [configured endpoint](configuration.md#commodity-reference-data). The [HTTP client](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/configuration/RestClientConfig.java) uses 10-second connect and read timeouts and does not follow redirects.

The service expects a successful response containing a non-empty array of commodities with `code`, `name` and `species`. Species entries need `faoCode` and `commonName`; `scientificName` is optional. Duplicate commodity codes, or duplicate species codes or ambiguous common names within a commodity, invalidate the response.

Concurrent requests share a load. Successful loads, including fallback data, stay cached for the process lifetime. A failed load is retried on the next lookup. PATCH requests without commodities do not trigger a lookup.

The [bundled seed](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/reference-data/commodities.json) retains the fields needed for validation and name lookup from the [Defra importer frontend seed at `cff57c8`](https://github.com/DEFRA/trade-imports-fish-importer-fe/blob/cff57c8b64ee39d8b26ec45e0f1350b140ca2b61/src/server/services/reference-data/commodities.json), under the [Open Government Licence v3.0](https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/). See [CommodityReferenceDataTest](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/service/CommodityReferenceDataTest.java) for lookup, caching, fallback and retry cases.

## Submission (FISB-67)

`POST /notifications/{id}/submit` submits an existing draft. It does not create or patch the draft's answers. The frontend server supplies the organisation, its contact and the signer from verified identity data, not from browser form fields. For example:

```json
{
  "organisationId": "test-org-north-quay-seafood",
  "acceptedByUserId": "test-user-importer-north-quay",
  "importer": { "name": "North Quay Seafood Ltd", "email": "north-quay-seafood@example.com" },
  "concurrencyToken": 2,
  "declaration": {
    "optionVersion": "v1",
    "statements": [{ "code": "IMPORT_NOTIFICATION_DECLARATION", "accepted": true }]
  }
}
```

`concurrencyToken` must be the integer version shown to the signer. For a direct submission, the frontend sends the organisation's `importer.name` and `importer.email`, not the signer's details. At the API boundary, `importer` is optional; when supplied, its name must be non-blank and its email must be valid if present. The declaration version and sole accepted statement above are required.

An agent submission sends a non-blank `agentName` instead of `importer`. The frontend also sends `agentEmail`, which the API validates if present. The draft must belong to the agency and have `createdBy.actingAs: AGENT` from first save. The signer may differ from the creator. Agent submissions do not require a represented importer ID. Older drafts without agent creator metadata are not backfilled.

- New drafts start at version `0`. Drafts stored without a token are returned as version `0` until their next save. A successful PATCH (including an unchanged answer), attaching complete files through a new [document set](document-api.md), removing an attached file, and a successful submission each increment the version atomically. A creation replay still returns the original draft at version `0` while the record is a draft.
- The backend validates the proposed canonical record against the [submitted JSON Schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-submitted.schema.json), including the aggregate rules and formats. The positive declaration is an additional submission rule. There is no new time-window check on the saved expected arrival.
- One guarded update saves the supplied contact under `notification.importer` for a direct submission or under `notification.agent` with `notification.responsibleParty: AGENT` for an agent submission. It also writes the declaration, server-set acceptance and submission times, `updatedAt`, incremented version and `SUBMITTED` status. It preserves any party fields not supplied, as well as other answers, identity and reference. A failed operation does not record acceptance or change the draft. No email is sent by this operation.

|                                                                Result                                                                 |                                                                Response                                                                |
|---------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| Submitted, or same organisation, capacity, signer, reviewed version and declaration retried with any supplied contact fields matching | `200` with the canonical `SUBMITTED` record; contact, timestamps and version do not change on replay                                   |
| Malformed request or unapproved declaration                                                                                           | `400` problem detail                                                                                                                   |
| Notification not found                                                                                                                | `404` problem detail                                                                                                                   |
| Different organisation, mismatched agent capacity, invalid state, stale version or conflicting retry                                  | `409` problem detail                                                                                                                   |
| Draft not ready                                                                                                                       | `422` problem detail with an `errors` map keyed by JSON Pointer (for example `/notification/commodities`), without saved answer values |

Each `422` error value reads `Does not meet the submission requirement: <schema keyword>`. Request bodies that fail bean validation or have wrongly typed fields (for example a non-integer `concurrencyToken`, a non-boolean `accepted`, or a blank `agentName`) return `400`.

`GET /notifications/{id}` reads from the primary so it returns the saved submission without waiting for secondary replication. Ordinary draft PATCH cannot edit it.

Deploy matching frontend and backend versions: old callers do not send the required read header. Older receipts remain readable without a contact; this change does not backfill older data or persist the frontend's example document list. Restrict the backend to trusted callers: it checks the asserted organisation and recorded capacity but does not independently authenticate the creator, signer or contact. The submit route is always registered and all backend instances must advance the draft version.

The HTTP integration tests use the standard submission contract without overrides. They create drafts and save arrival, export/CHED and commodity details through the API before submitting EU and rest-of-world notifications. They check that stale versions are rejected and saved answers survive submission unchanged. They also cover agent submission with a different signer from the creator, rejection of a different agency or an older draft, and retry and failure behaviour.
