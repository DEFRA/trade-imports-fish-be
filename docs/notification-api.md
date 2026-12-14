# Notification draft API contract

This document records the backend API contract for draft details and submission. For the completed declaration flow, see [Submission](#submission-fisb-67).

## Investigated baseline

- [Schema PR #6](https://github.com/DEFRA/trade-imports-fish-be/pull/6) merged on 19 November 2026.
- [Transport PR #7](https://github.com/DEFRA/trade-imports-fish-be/pull/7) remains open and unmerged. Its head is `68b6de603efa8559a8612f3857089e2020f48738`, on `feature/FISB-72-transport-details`.
- The inspected backend branch, `feature/FISB-73-arrival-details`, points at that same commit. It has no arrival implementation changes.
- The existing controller accepts flat `organisationId` / `transportMethod` requests and returns the MongoDB-mapped domain object. The service already provides first-save idempotency, reference collision retries and guarded atomic updates.
- The existing `creationTransportMethod` is persisted but hidden from JSON. A creation replay after an update reconstructs the original response; a read returns current state.
- The aggregate and submitted schemas are present, but no runtime code reads them. The Java status enum currently contains only `DRAFT`; schema-defined submission/deletion states are not implemented.
- The accessible frontend was inspected at commit `56cd39d`, on `feature/FISB-73-consignment-details`. Its client validates flat responses; its session service recovers a committed creation whose response was lost using GET before save. It was not modified.
- No glossary or ADR directory existed on the inspected backend branch. The accompanying [glossary](https://github.com/DEFRA/trade-imports-fish-be/blob/main/GLOSSARY.md), [canonical notification contract ADR](adr/0001-canonical-notification-contract.md), and [idempotent creation replay ADR](adr/0002-idempotent-creation-replay.md) establish the agreed terminology and architectural decisions.

## Agreed scope

1. Use `VESSEL`, `AIR_FREIGHT` and `ROAD_VEHICLE`, stored and returned as `notification.transport.mode`.
2. Accept small nested transport-only creation and patch requests. Do not require the whole aggregate.
3. Return the full canonical notification representation on every successful operation, with the historical creation representation on replay.
4. Introduce one general PATCH endpoint with a strict initial allowlist containing only transport mode.
5. Separate API request/response DTOs from persistence representation, retaining immutable creation-request metadata privately in the existing record.
6. Preserve identity, ownership, references, timestamps and successful-save/recovery behavior.
7. Validate requests strictly and test canonical JSON against the aggregate schema. Runtime aggregate validation remains separate work.

### Explicit non-goals

- Arrival saving (since added by FISB-73; see [Arrival details](#arrival-details)), submission, deletion or additional lifecycle behavior.
- Writers for document-derived fields or other notification sections.
- Transport-detail clearing or reconciliation, including provenance reconciliation.
- New UI fields or any frontend implementation.
- New concurrency controls, generated version tokens, replacement writes or upserts.
- Temporary compatibility with the flat contract, a compatibility reader or legacy-data migration.
- Changes to authentication/authorisation, reference generation or unrelated error handling.
- Provisioning environments, deployments, traffic pauses, rollback execution or data deletion.

Schema-defined optional fields may be retained and returned without making them writable in this ticket. This is not an implementation of every schema feature.

## HTTP contract

|                            Operation                            |          Endpoint           |    Success    |                                                Expected request/domain errors                                                 |
|-----------------------------------------------------------------|-----------------------------|---------------|-------------------------------------------------------------------------------------------------------------------------------|
| First save                                                      | `POST /notifications`       | `201 Created` | `400` invalid request; `409` creation-key conflict                                                                            |
| Identical creation replay                                       | `POST /notifications`       | `200 OK`      | `400` invalid request; `409` creation-key conflict                                                                            |
| Read                                                            | `GET /notifications/{id}`   | `200 OK`      | `400` invalid UUID; `404` missing notification                                                                                |
| Save transport mode, arrival, export details and/or commodities | `PATCH /notifications/{id}` | `200 OK`      | `400` invalid request; `404` missing notification; `409` ownership/state conflict; `503` commodity reference data unavailable |
| Register an upload session | `POST /notifications/{id}/document-uploads` | `201 Created` | `400` invalid request; `404` missing notification; `409` ownership or identifier conflict |
| Record final upload results | `POST /document-uploads/{uploadId}/document-sets` | `201 Created`; `200 OK` for an identical retry | `400` invalid request; `404` missing or expired session on first creation, or missing notification; `409` ownership or payload conflict |
| Remove a file from a document set | `DELETE /document-uploads/{uploadId}/document-sets/files/{fileId}?organisationId=` | `204 No Content` (also when already deleted) | `400` missing or blank `organisationId`; `404` missing set, file or notification; `409` other organisation or notification not a draft |
| Read attached supporting documents | `GET /notifications/{notificationId}/documents?organisationId=` | `200 OK` | `400` invalid UUID or missing/blank `organisationId`; `404` missing notification; `409` other organisation |

POST requires the existing canonical journey UUID in `Idempotency-Key`. That UUID becomes the notification ID. POST success, including replay, retains `Location: /notifications/{id}`.

GET has no body. PATCH uses the existing UUID in the path and does not use creation idempotency semantics. There is no retained `PUT /notifications/{id}` route and no dedicated transport-update route. Unsupported methods and media types use normal framework behavior (`405` and `415` respectively); no new error handler is part of this change.

Writes use `Content-Type: application/json`. Success bodies, where present, use `application/json`. The `400`, `404`, `409` and `503` errors use the `application/problem+json` contract and existing trace-ID behavior. Bean-validation failures retain the field-error map, using nested paths such as `notification.transport.mode`. Unexpected persistence failures retain existing server-error behavior; they must not become successful saves.

### POST request body

```json
{
  "organisationId": "importer",
  "notification": {
    "transport": {
      "mode": "AIR_FREIGHT"
    }
  }
}
```

The POST request accepts these fields:

- `organisationId`: required, a non-blank JSON string. On PATCH it is an ownership assertion, never an editable field.
- `createdBy`: optional creation-only metadata. It contains a non-blank `userId` and `actingAs` equal to `IMPORTER` or `AGENT`. The frontend supplies it from the authenticated agent session on first save, not from form fields. It is returned unchanged and must match on a creation replay.
- `notification`: required, a non-null object.
- `notification.transport`: required, a non-null object.
- `notification.transport.mode`: required, a non-null string equal to one of the three canonical values, case-sensitive.

Reject unknown fields at every level, including legacy `transportMethod`, arrival and export details on POST (PATCH accepts them; see [Arrival details](#arrival-details) and [Country of export and CHED reference](#country-of-export-and-ched-reference)), document-derived transport fields, provenance, server-owned identity/state/timestamps and private persistence metadata. Preserve existing rejection of malformed JSON, trailing content, non-string organisation IDs, numeric enum values and invalid UUIDs. Requests cannot create an empty draft or clear the mode.

PATCH is a documented partial-update contract, **not RFC JSON Merge Patch**. Omitted fields are preserved recursively; explicit nulls and empty/no-mode patches are rejected in this initial phase. Future field writers require their own agreed validation and update semantics; adding them to the aggregate schema alone does not authorise them.

POST and PATCH consume `application/json`; `application/merge-patch+json` is not accepted.

### Register a document upload session

After opening a session with cdp-uploader, register its identifiers against a notification:

```http
POST /notifications/8d2804a9-4bf1-4e31-b89a-bf609df32873/document-uploads
Content-Type: application/json

{"organisationId":"importer","uploadId":"upload-123"}
```

`organisationId` is the same non-blank ownership assertion used by PATCH; it is not authentication.
The uploader's `uploadId` must be a non-blank string of at most 100 ASCII letters, digits, dots,
underscores or hyphens. It is globally unique while its session exists. Multiple sessions may
belong to a notification. A duplicate upload ID or an ownership mismatch returns `409`, and an
unknown notification returns `404`.

The response has an empty body and no `Location` header:

```http
HTTP/1.1 201 Created
```

Registration does not upload a file or create a document set. The session stores the upload ID
as its MongoDB `_id`, the notification UUID and the registration time. Session records expire
24 hours after registration, subject to MongoDB's TTL monitor.

### Record final upload results

```http
POST /document-uploads/upload-123/document-sets
Content-Type: application/json

{
  "organisationId": "importer",
  "uploadStatus": "ready",
  "files": [
    {
      "fileId": "9fcaabe5-77ec-44db-8356-3a6e8dc51b13",
      "filename": "cert.pdf",
      "fileStatus": "complete",
      "removed": true,
      "uploadStartedAt": "2026-12-11T10:09:00Z",
      "s3Bucket": "uploads",
      "s3Key": "scanned/upload-123/a"
    },
    {
      "fileId": "5ab132be-5f7f-41fc-93c4-123020d57b60",
      "filename": "cert.pdf",
      "fileStatus": "complete",
      "uploadStartedAt": "2026-12-11T10:10:00Z",
      "s3Bucket": "uploads",
      "s3Key": "scanned/upload-123/b"
    }
  ]
}
```

The request accepts only `organisationId`, `uploadStatus` and a non-empty `files` array.
`organisationId` must be a non-blank JSON string. Only final results are accepted: the upload
status must be `ready`, and each file must have a unique UUID and status `complete` or `rejected`.
Optional file fields are `filename`, `contentType`, `detectedContentType`, `checksumSha256`,
`errorCode`, `errorMessage`, `contentLength` (a non-negative integer), `removed` (a boolean) and
`uploadStartedAt`. `errorCode` and `errorMessage` must be JSON strings and are stored with the file so that the reason for an
uploader rejection is preserved. A `complete` file requires non-blank `s3Bucket` and
`s3Key`. A `rejected` file must not include an S3 location. Unknown fields, including
`hasError` and `errorParams`, are rejected.

For FISB-78, the frontend sends the final set when CDP reports `ready`, before
Save and continue. Send `removed: true` for a file the importer removed before
the first set write. The backend sets `deletedAt` from its own clock and keeps
the file's final result for audit without attaching it. Send each file's
`uploadStartedAt` as an ISO-8601 UTC timestamp and reuse it on retry. With
JavaScript the importer frontend records selection time. Without JavaScript the
browser posts directly to CDP, so the frontend uses the first redirect back from
the uploader as an approximation of submission time. This includes transfer time
and is not the scan completion time. The backend stores the supplied instant in
either case. Older callers may omit the field. A supplied invalid value,
including `null` or a non-UTC offset, returns `400`. The original instant is
stored without losing fractional-second precision.

First creation requires a registered session less than 24 hours old and records the notification
reference number on the set. When upgrading a local environment from the previous registration
format, stop the old backend and drop only the `document_upload_sessions` collection before
starting the new backend. This clears legacy indexes and invalidates outstanding registrations
without deleting notifications or saved document sets.
The notification must exist and belong to the asserted organisation on both first creation
and retry. First creation requires a draft notification. In a single MongoDB transaction, it
saves the set and appends its complete, non-deleted files to `notification.documents` in request order,
creating the list if missing. Each new entry contains the saved `fileId` as `documentId` and
`CATCH_CERTIFICATE` as `documentType`. Existing entries are preserved. If any ID to be appended
is already attached to this notification, the request returns `409` and neither write is kept.
Concurrent uploads with distinct IDs can both succeed without losing either append. If they
share a document ID, only one can attach it. A concurrent draft edit is preserved; if a state
change takes the notification out of draft before the append, the new save returns `409`.
Rejected and removed files stay in the set and are not attached. A set with no attachable files
saves without changing the notification; `updatedAt` advances only when entries are appended.

Each upload has at most one set; the same status and ordered file list can be retried after the
session expires or is deleted. An identical retry is read-only and returns `200` even if the
notification is no longer a draft. It does not backfill attachments for historical sets.
Except for `uploadStartedAt`, omitted and explicit `null` optional file fields are equivalent.
An identical retry that omitted `uploadStartedAt` still returns `200` without rewriting the set.
Changing the recorded time or removal flag is a different payload and returns `409`. Both `201`
and `200` have an empty body and no `Location` header. Sets do not
expire. The only change this API makes to a saved set is marking a file as deleted (see below); deleted files stay in the set.

If a user removes a file after a write whose outcome is unknown, replay the
original request unchanged. After `200` or `201`, use the file `DELETE` below.
Do not add `removed: true` to a retry: the first write may already have
committed.

### Remove a file from a document set

```http
DELETE /document-uploads/upload-123/document-sets/files/9fcaabe5-77ec-44db-8356-3a6e8dc51b13?organisationId=importer
```

Marks the file as deleted by setting `deletedAt` on its entry in the set's `files`, and, if the file was
`complete`, removes the matching `documentId` entry from `notification.documents` and advances
`updatedAt`. Both changes happen in one MongoDB transaction. Rejected files are marked in the set only.
The notification must exist, belong to the asserted organisation and be a draft; otherwise the request
returns `409` (or `404` if the notification no longer exists) and nothing is written. An unknown set or
a file that is not in the set returns `404`. Repeating the request for a file that is already deleted
returns `204` and changes nothing.

The file entry is kept, with its scan result (`fileStatus`) and metadata, as an audit record, so a set
is never emptied. A retry of the original `POST` for that upload compares the payload including
the original `removed` flag but ignoring `deletedAt`: an identical retry returns `200` without
re-attaching the file, and a different payload returns `409`. The file's S3 object is not deleted.

This endpoint is for trusted internal callers. The organisation assertion is not authentication,
and the backend does not verify CDP scan results or S3 objects. Verify that platform access
controls restrict the endpoint and confirm the platform request-size limit before deployment.
There is no product-specific file-count limit.

### Read attached supporting documents

```http
GET /notifications/8d2804a9-4bf1-4e31-b89a-bf609df32873/documents?organisationId=importer
```

```json
{
  "documents": [
    {
      "fileId": "5ab132be-5f7f-41fc-93c4-123020d57b60",
      "uploadId": "upload-123",
      "filename": "cert.pdf",
      "uploadStartedAt": "2026-12-11T10:10:00Z"
    }
  ]
}
```

The trusted frontend supplies the represented `organisationId`. The backend checks it against
the notification owner before reading document metadata. This is an ownership assertion, not
authentication. Missing or blank `organisationId` or an invalid notification ID returns `400`,
an unknown notification returns `404`, and an ownership mismatch returns `409` without metadata.

The response contains only uploaded files still attached to the notification and not deleted,
in attachment order. A notification with no attached uploads returns `{"documents":[]}`.
The backend returns all four keys, with `null` for a missing historical `filename` or
`uploadStartedAt`; it does not omit the row or infer a timestamp. The read does not depend on
the uploader session or the frontend cache. It never includes storage locations, checksums,
content types or scan errors. Display the filename as text.

### First-save example

```http
POST /notifications
Content-Type: application/json
Idempotency-Key: 8d2804a9-4bf1-4e31-b89a-bf609df32873

{"organisationId":"importer","notification":{"transport":{"mode":"AIR_FREIGHT"}}}
```

```http
HTTP/1.1 201 Created
Content-Type: application/json
Location: /notifications/8d2804a9-4bf1-4e31-b89a-bf609df32873
```

```json
{
  "id": "8d2804a9-4bf1-4e31-b89a-bf609df32873",
  "reference": "GBN-FIS-26-A7K2Q",
  "organisationId": "importer",
  "status": "DRAFT",
  "createdAt": "2026-11-23T20:00:00.123Z",
  "updatedAt": "2026-11-23T20:00:00.123Z",
  "notification": {
    "transport": {
      "mode": "AIR_FREIGHT"
    }
  }
}
```

The server owns the reference, state and timestamps. Dates are UTC ISO 8601 strings with the existing millisecond precision. Absent optional fields are omitted, not emitted as null placeholders. No extra response wrapper is added.

### Patch and read example

```http
PATCH /notifications/8d2804a9-4bf1-4e31-b89a-bf609df32873
Content-Type: application/json

{"organisationId":"importer","notification":{"transport":{"mode":"ROAD_VEHICLE"}}}
```

PATCH returns `200 OK` with:

```json
{
  "id": "8d2804a9-4bf1-4e31-b89a-bf609df32873",
  "reference": "GBN-FIS-26-A7K2Q",
  "organisationId": "importer",
  "status": "DRAFT",
  "createdAt": "2026-11-23T20:00:00.123Z",
  "updatedAt": "2026-11-23T20:05:00.456Z",
  "notification": {
    "transport": {
      "mode": "ROAD_VEHICLE"
    }
  }
}
```

`GET /notifications/8d2804a9-4bf1-4e31-b89a-bf609df32873` returns `200 OK` with this current representation, including any other stored schema-defined sections and fields.

Repeating the original POST returns `200 OK`, the same Location and the **first-save response above**, including `AIR_FREIGHT` and `updatedAt` equal to `createdAt`. It does not revert the stored `ROAD_VEHICLE`. Reusing the key with `ROAD_VEHICLE` or another organisation returns `409`, because replay comparison uses the original request, not current content.

## Persistence and mapping

The [aggregate schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-aggregate.schema.json) describes canonical JSON. It is not a literal BSON collection schema:

- MongoDB retains the journey UUID as string `_id`; canonical JSON exposes `id`.
- Persisted timestamps remain BSON dates; API timestamps are UTC strings.
- Spring Data mapping metadata and private creation-request metadata are not schema-defined JSON properties.
- Do not apply the JSON schema directly as a MongoDB collection validator.

Request and response DTOs define the API boundary. Boundary mapping accepts only the supported request subset and projects the full canonical response; the service owns creation and update rules, and Spring Data owns identifier/date storage conversion. Do not serialize the persistence entity directly or blindly expose the raw BSON record. API-local serialization must omit absent optional fields without changing unrelated endpoints.

The envelope and transport have explicit fields. Other schema-defined sections and provenance are retained as read-only value maps, preserving nested values, arrays and explicit null provenance values without implementing future section writers or validation rules. The request DTOs do not accept those maps. Optional envelope metadata is retained when already stored; this change does not generate concurrency tokens, submission timestamps or creator details.

Retain the originally accepted organisation ID and nested transport mode as immutable private creation-request metadata in the same MongoDB record, outside `notification` content. Retain the accepted values, not only a hash or the current mode. The response projection must exclude this metadata, `_id`, `_class` and any legacy flat transport field.

Reconstruct replay JSON from that original request, immutable ID/reference/createdAt and the existing draft-state guard. It contains only the content present at creation and uses `createdAt` for both timestamps. Never write the reconstructed response back. A replay does not allocate another reference, change timestamps or count as another creation.

## Update and draft invariants

- PATCH retains the existing atomic guard on ID, matching organisation and `DRAFT` state, with primary-read behavior and no upsert.
- Its only write targets are `notification.transport.mode` and `updatedAt`; use a dotted-field update, not replacement of `notification` or `notification.transport`.
- Preserve ID, reference, organisation, createdAt, original creation-request metadata, every omitted notification section, all other transport fields and all provenance.
- Saving the same mode still returns `200` and refreshes updatedAt, as the existing successful-save behavior does.
- A missing target returns `404`. A present target that fails ownership/state checks returns `409`. Do not recreate it or allocate a replacement identity. Classify a failed PATCH guard by record existence, without requiring deserialization of a non-draft status the current Java model does not support.
- Concurrent identical first saves still create one record/reference. Existing bounded reference-collision retry behavior remains unchanged; no new concurrency feature is added.
- A mode change does not clear vessel names, IMO numbers, flight numbers, registrations, container numbers or transport-document references, even if some become irrelevant. The aggregate schema permits their coexistence. Reconciliation is deferred.
- The supplied organisation ID is not a new authenticated authorisation mechanism. Preserve the existing assertion/guard without broadening this ticket.

Draft validity is distinct from submission readiness. The [submitted schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-submitted.schema.json) must not be used to reject these transport-only drafts. Request validation can require mode even though the aggregate schema allows an incomplete draft without it.

Legacy flat records have no compatibility reader or migration in this scope. Use the existing isolated test setup with fresh test data. This does not authorise deletion, silent recreation, identity replacement or a claim that historical flat records are supported by the new contract. Any action on an existing shared dataset requires separate approval.

## Acceptance criteria

1. All three canonical modes create a nested draft with `201`, the supplied UUID and Location. Identical retry returns `200` without another record/reference; conflicting retry returns `409`.
2. GET and PATCH expose full canonical JSON with `notification.transport.mode`, required identity/state/timestamps and no flat/private/BSON fields. Aggregate-schema validation with format checking succeeds for every success representation, including historical replay.
3. Invalid or unsupported fields/types/values at every request level, explicit nulls and empty patches return `400` before persistence. Nested validation paths are reported through the existing error contract.
4. PATCH preserves ID/reference/ownership/createdAt and every omitted field. A fixture containing arrival, supporting-document references, transport details and provenance survives both a mode change and a same-mode save, as observed through GET.
5. Missing patches do not upsert; wrong-organisation/non-draft patches do not mutate data. Existing `404`/`409` behavior, reference collision handling and creation metrics remain intact.
6. Create, patch, replay-original and read-current preserves the historical response/current-state distinction. Persisted original creation metadata survives reload and remains unchanged and absent from every API response.
7. The existing journey UUID works for retries and GET-before-save recovery, including changing the transport selection after a lost creation response. A known saved draft is never silently recreated when missing.
8. An incomplete transport draft passes the aggregate schema without arrival/commodity/submission details. No runtime aggregate/submission validator, arrival writer (since added by FISB-73), new lifecycle state or generated concurrency field is introduced.
9. BSON mapping retains the string `_id`, unique reference and BSON-date timestamps with millisecond precision. Canonical projection retains all present schema-defined content instead of dropping sections without writers.
10. The flat body and old PUT route are not retained; API documentation and OpenAPI annotations describe the new POST/GET/PATCH contract.

## Test-first implementation and validation

### Agreed seams

|           Seam            |                            Existing test location                             |                                          Catches                                           |               Does not prove               |
|---------------------------|-------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------|--------------------------------------------|
| HTTP controller contract  | `NotificationControllerTest`                                                  | Binding, strict nested validation, verbs/statuses, response projection and problem details | Real persistence behavior                  |
| HTTP journey with MongoDB | `NotificationIT`                                                              | End-to-end backend create/read/patch/replay/recovery and omitted-field preservation        | Frontend presentation/integration          |
| MongoDB mapping boundary  | Mapping cases in `NotificationIT` using actual Spring Data/MongoDB operations | Persisted/reloaded identity, BSON dates and private replay metadata                        | UI behavior or business outcomes by itself |

Use the existing test files and isolated MongoDB setup. Storage assertions belong explicitly to the mapping seam; journey assertions use HTTP responses and GET rather than inspecting internal update commands. Keep directly dependent service tests consistent, without adding more tests of internal collaborator calls.

Implement one vertical red/green slice at a time, not all tests before all code:

1. **Canonical creation:** fail an HTTP contract case for a nested transport request and canonical response; implement strict request DTOs, canonical transport mode, nested creation content and explicit response projection. Parameterize the other two modes. Add a test-scoped Draft 2020-12 schema validator with format checking, not a runtime dependency.
2. **Replay and mapping:** fail a create/reload/retry case at the MongoDB boundary; retain immutable original request metadata, identity/reference/timestamp mappings and existing collision handling. Check that replay JSON passes the aggregate schema and excludes internal fields.
3. **Incremental PATCH:** fail an HTTP + MongoDB case changing mode on a valid draft seeded with other schema-defined content; implement the guarded leaf update and return its full current representation. Verify preservation through GET and same-mode save behavior.
4. **Historical replay after PATCH:** fail a create/patch/replay/read sequence; implement response-only original reconstruction and confirm conflicting payloads do not alter current state.
5. **Strict boundary failures and recovery:** adapt focused existing cases for nested malformed/unsupported input, missing targets and ownership/state guards. Verify that a present non-draft PATCH target returns `409` without expanding the lifecycle model; use existence-based classification when the update guard fails. Retain concurrent-first-save and reference-collision cases, and verify lost-response recovery using the same UUID and GET before PATCH. Do not add concurrency machinery.
6. **Contract completion:** remove the old PUT mapping, update OpenAPI annotations and existing dependent tests, and confirm incomplete draft responses against the aggregate schema without submission checks. No broader refactoring or coverage chasing.

Run targeted unit tests first:

```bash
mvn -Dtest=NotificationControllerTest,NotificationServiceTest test
```

Run the targeted MongoDB journey and mapping checks using the existing isolated setup and compiled tests:

```bash
mvn -Dit.test=NotificationIT failsafe:integration-test failsafe:verify
```

The schema checks use `com.networknt:json-schema-validator:1.5.9` with Draft 2020-12 and format assertions enabled. Schemas are loaded from the classpath with a base location so their relative identifiers resolve locally. FISB-67 also uses this validator at runtime for submission; it is not applied to incomplete drafts.

Implementation proceeded through failing creation, storage-metadata, PATCH-preservation, non-draft-guard, exact-mode and media-type tests before their corresponding changes. The controller test mapper uses Spring's ProblemDetail mixin, matching the production field-error response.

The full `mvn clean verify` quality gate passed under the repository's Corretto 25/Maven Docker build image with the existing Testcontainers setup: 93 unit tests, 31 integration tests, no failures or skips, and the coverage gate satisfied. This required no host Java/Maven installation, new environment, shared-dataset changes or deployment.

## Arrival details

FISB-73 extends `PATCH /notifications/{id}` to save the [arrival](https://github.com/DEFRA/trade-imports-fish-be/blob/main/GLOSSARY.md): the port of entry and expected arrival. It follows the transport contract above unless stated here.

### Request

```json
{
  "organisationId": "importer",
  "notification": {
    "arrival": {
      "portOfEntry": "FELIXSTOWE",
      "expectedArrivalDate": "2027-06-15",
      "expectedArrivalTime": "14:30"
    }
  }
}
```

- PATCH accepts `notification.transport`, `notification.arrival` or both; at least one is required. Both in one request are saved in one atomic update. Omitted sections are preserved; explicit nulls and `{}` are rejected.
- POST is unchanged and remains transport-only. Arrival is not part of the creation request, so creation replay ([ADR 0002](adr/0002-idempotent-creation-replay.md)) is unaffected.
- An arrival is saved as a whole: `portOfEntry`, `expectedArrivalDate` and `expectedArrivalTime` are all required JSON strings. It cannot be cleared or partially changed.
- `portOfEntry`: an upper-case code matching `^[A-Z0-9-]+$`, such as `FELIXSTOWE`. It is not yet checked against port reference data or against the transport mode.
- `expectedArrivalDate`: exactly `YYYY-MM-DD` and a real calendar date.
- `expectedArrivalTime`: exactly `HH:mm` on the 24-hour clock, matching the aggregate schema.
- `borderControlPost` and `expectedArrivalAt` are server-owned and rejected if sent.

### Derived arrival instant

The date and time are UK local time (`Europe/London`). The server derives `expectedArrivalAt` in UTC:

- A time that does not exist because the UK clocks go forward is rejected.
- A time that occurs twice because the UK clocks go back uses the earlier instant: `2027-10-31` `01:30` is `2027-10-31T00:30:00Z`.
- An arrival before the current time is rejected. Now itself is accepted. The frontend's stricter journey rules (at least 2 hours ahead, at most 1 year ahead) are not repeated in the backend.

Clock-change and past-arrival errors are reported at `notification.arrival.expectedArrivalTime` in the existing field-error map. All arrival validation happens before persistence.

### Response and storage

The response is the full current notification representation, including:

```json
"arrival": {
  "portOfEntry": "FELIXSTOWE",
  "expectedArrivalDate": "2027-06-15",
  "expectedArrivalTime": "14:30",
  "expectedArrivalAt": "2027-06-15T13:30:00Z"
}
```

Arrival is a typed part of notification content. `expectedArrivalDate` and `expectedArrivalTime` are stored as strings because they are local values. `expectedArrivalAt` is stored as a BSON date for sorting and querying, and serialised like the other timestamps. PATCH sets `notification.arrival.portOfEntry`, `.expectedArrivalDate`, `.expectedArrivalTime`, `.expectedArrivalAt` and `updatedAt` as individual fields, so `borderControlPost` and every other field are preserved.

There is no compatibility reader or migration for arrival maps stored in other shapes; no code wrote arrival before this change.

### Known limitations

- **Port and border control post are not reconciled.** `borderControlPost` is read-only and retained when the port of entry changes, so a stored border control post can go out of date, as transport details can after a mode change.
- **A stored arrival can go out of date.** Arrival is validated only when it is in the request. A saved arrival that later passes does not block other patches and is not checked again.

### Tests

- `NotificationControllerTest`: strict arrival request validation, nested error paths and the clocks-go-forward case.
- `NotificationIT`, with a fixed test `Clock` at `2026-11-01T00:00:00Z`: arrival-only and combined patches, overwriting while preserving `borderControlPost`, past and boundary arrivals, the clocks-go-back case and BSON storage of `expectedArrivalAt`.

## Frontend dependency and release coordination

The current frontend is incompatible with this target backend contract. A separate frontend change must:

- Send canonical modes in the nested POST/PATCH body and use `PATCH /notifications/{id}` rather than PUT.
- Validate and compare the nested response mode, and consume structured notification content rather than the flat field.
- Address radio values, any translation and saved-choice preselection in its own scope; those choices are not settled or implemented here.
- Preserve the session UUID, organisation/reference checks, accepted POST `200`/`201`, and GET-before-save lost-response recovery.
- Test first save, return-to-transport selection, same-ID updates and changed-selection recovery against the new contract.

No mixed old/new frontend/backend pairing is supported, and no backend alias or dual contract will be supplied. Matching versions must be coordinated before shared use.

Backend validation uses the existing isolated tests. This ticket does not provision a new environment or perform deployments. Shared-environment rollout, traffic management, deployment ownership, rollback arrangements and any action on existing datasets require a separate team decision.

### Team confirmations still required

- Ownership and PR sequencing for the still-open transport PR #7 and the backend alignment change.
- The separate frontend change, its presentation-mapping choices, owner and compatible release version.
- Shared-environment rollout and rollback arrangements, including suitability of existing datasets without a legacy migration.
- External BTMS/CDS confirmation of the existing reference format, already identified in PR #7; this ticket does not change that format.
- Ownership of the deferred runtime aggregate validator. Submission-specific validation is described below.
- Arrival (FISB-73), for Jason: who sets `borderControlPost`, from which reference data, and when is it reconciled after the port of entry changes?
- Arrival (FISB-73), for Jason: where should a stored arrival that is now in the past be caught, for example at submission?
- Arrival (FISB-73), for Jason: the frontend's seeded port-of-entry options are seaports only, so an air freight importer cannot choose an airport. Who owns the port and airport reference data, and when will it replace the seeded list?
- CHED (FISB-74), for Jason: which countries are covered by the SPS agreement, and when will MDM country data be available?
- CHED (FISB-74), for Jason: how should the frontend's British Antarctic Territory and Akrotiri and Dhekelia entries be represented when the backend currently requires two-letter codes?
- CHED (FISB-74), for Jason: create a separate ticket for CHED references with country codes other than `GB`, and correct the ticket's "month code" wording to match the agreed schema contract.
- CHED (FISB-74), for Jason: whether any CHED types other than CHED-P will apply.

The backend API shape, PATCH semantics, original replay behavior, JSON/BSON boundary and preservation rules are agreed; these team dependencies do not reopen those decisions.

## Country of export and CHED reference

FISB-74 extends `PATCH /notifications/{id}` with `notification.countryOfExport` and `notification.ched.reference`. These fields can be saved together with transport and arrival in one request. The server derives and returns `notification.exportRegion`; clients must not send it.

### Request

```json
{
  "organisationId": "importer",
  "notification": {
    "countryOfExport": "NO",
    "ched": {
      "reference": "CHEDP.GB.2026.1234567"
    }
  }
}
```

- `countryOfExport` is required when export details are patched and must match `^[A-Z]{2}$`. The backend checks format only; it does not check country membership.
- `exportRegion` is `EU` for one of the EU-27 countries and `REST_OF_WORLD` for every other two-letter code. The backend does not currently have country reference data.
- The SPS agreement exemption is deferred until MDM provides country data. For now, every country outside the EU-27 requires a CHED reference, including SPS countries.
- For a rest-of-the-world country, `ched.reference` is required in the same request as `countryOfExport`. A CHED without a country is rejected. An EU country with a CHED is rejected.
- Saving an EU country removes any stored `ched` value. Other notification fields omitted from the request are preserved.
- `ched.reference` must match the existing schema pattern `^CHEDP\.GB\.\d{4}\.\d{7}$`, for example `CHEDP.GB.2026.1234567`. Only CHED-P with the fixed `GB` segment is accepted; lowercase and other codes are rejected. The backend does not compare the segment with the country of export or check the year range.
- The ticket describes the segment as a month code, which conflicts with the schema's fixed `GB` code. Supporting other country codes requires a separate schema-change ticket, per Rajesh; correct the ticket wording as part of that follow-up.
- Sending `exportRegion`, `null` values, a malformed country code, or a country/CHED combination that violates these rules returns `400`. These checks apply to the sections in the request; previously stored sections are not revalidated by an unrelated patch.

### Response and storage

```json
{
  "notification": {
    "countryOfExport": "NO",
    "exportRegion": "REST_OF_WORLD",
    "ched": {
      "reference": "CHEDP.GB.2026.1234567"
    }
  }
}
```

`exportRegion` is a typed `EU` or `REST_OF_WORLD` value, and `ched` is a typed CHED reference. Country, derived region and CHED are written as dotted MongoDB fields; changing to an EU country unsets `notification.ched`.

### Tests

- `NotificationControllerTest`: malformed country and CHED values, missing country/reference, EU/CHED mismatch, explicit nulls and client-supplied `exportRegion`.
- `NotificationIT`: rest-of-the-world save and GET, a combined arrival/export-details patch, aggregate-schema validation, and changing to an EU country while confirming the stored CHED is removed.

## Commodity details

FISB-75 extends `PATCH /notifications/{id}` with `notification.commodities`. Supplying a non-empty commodity list replaces the stored list; omitting it leaves the list unchanged.

- Each commodity requires a code, at least one species and `totalNetWeightKg`. Each species requires a code and `netWeightKg`. The species field `netFisheryProductWeightKg` and the commodity field `totalNetFisheryProductWeightKg` are optional.
- After all selections pass validation, the backend saves the commodity description and species names from the reference records matched by code. Submitted `description`, `commonName` and `scientificName` fields are accepted for compatibility but ignored. If the reference record has no scientific name, the field is omitted from storage and responses.
- Weight values must be JSON numbers; quoted numeric strings are rejected.
- All four weight fields must be finite when provided. Species weights must be positive; commodity totals must be non-negative and match the corresponding sum of declared species weights.
- A value that overflows to infinity (for example, `1e309`) returns `400` with a nested field error before any data is saved.
- Commodity codes must exist in reference data and each species code must be listed under the submitted commodity code. Codes are compared after trimming and ignoring case. Each commodity code may appear once in the list, and each species code may appear once per commodity. Invalid or duplicate codes return `400` with a nested field error and leave the notification unchanged.

### Commodity reference data

Set `REFERENCE_DATA_API_URL` and `COMMODITIES_PATH` to the same values as the importer frontend. On the first PATCH that needs commodity reference data, the backend sends a GET to the path resolved against the base URL, with a 10-second timeout and no redirects. It validates the response before caching it in memory for the life of the process. Concurrent requests share the load, and a failed load is retried by a subsequent request.

Only when `ENVIRONMENT` is explicitly set to `local`, `dev`, `test`, `perf-test` or `ext-test` does a missing configuration, failed fetch or invalid response fall back to the bundled seed and log a warning. In all other environments, including when `ENVIRONMENT` is unset, PATCH requests that need unavailable reference data return `503` without writing. PATCH requests that omit commodities do not load reference data.

The bundled `src/main/resources/reference-data/commodities.json` seed retains the commodity and species fields used for code validation and name lookup from the [Defra importer frontend seed at `cff57c8`](https://github.com/DEFRA/trade-imports-fish-importer-fe/blob/cff57c8b64ee39d8b26ec45e0f1350b140ca2b61/src/server/services/reference-data/commodities.json), under the [Open Government Licence v3.0](https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/). Keep it aligned when updating the frontend seed.

`NotificationIT` verifies valid writes, including when a scientific name is unavailable, and that PATCH returns `400` without changing any saved fields for unknown codes, invalid pairings and duplicates. `CommodityReferenceDataTest` verifies API precedence, caching, fallback and retry behavior.

## Submission (FISB-67)

`POST /notifications/{id}/submit` submits an existing draft. It does not create a draft or accept changes to its saved answers. The JSON body contains `organisationId`, `acceptedByUserId`, the integer `concurrencyToken` returned for the version shown to the user, and `declaration`. New submissions require `"optionVersion": "v1"` and exactly one accepted statement: `{ "code": "IMPORT_NOTIFICATION_DECLARATION", "accepted": true }`. The frontend server supplies the organisation and signer from its authenticated session, not from form fields.

An agent submission also sends a non-blank `agentName` from the signed-in agent's organisation. The draft must belong to that organisation and have `createdBy.actingAs: AGENT` from first save. The signer may differ from the creator. Agent submissions do not require a represented importer ID, and older drafts without agent creator metadata are not backfilled.

- New drafts start at version `0`. Drafts stored without a token are returned as version `0` until their next save. A successful PATCH (including an unchanged answer) and a successful submission each increment the version atomically. A creation replay still returns the original draft at version `0` while the record is a draft.
- The backend validates the proposed canonical record against the [submitted JSON Schema](../src/main/resources/schemas/fis-notification-submitted.schema.json), including the aggregate rules and formats. The positive declaration is an additional submission rule. There is no new time-window check on the saved expected arrival.
- One guarded update writes `notification.declaration`, the server-set `acceptedAt` and `submittedAt`, `updatedAt`, the new version and `SUBMITTED` status. For agents it also writes `notification.agent.name` and `notification.responsibleParty: AGENT`. It preserves the other answers, identity and reference. No separate `receivedAt` is set in this increment. A failed operation does not change the draft.

| Result | Response |
| --- | --- |
| Submitted, or same organisation, signer, reviewed version, declaration and agent name (if applicable) retried | `200` with the current canonical `SUBMITTED` record; timestamps and version do not change on replay |
| Malformed request or unapproved declaration | `400` problem detail |
| Notification not found | `404` problem detail |
| Different organisation, mismatched agent capacity, invalid state, stale version or conflicting retry | `409` problem detail |
| Draft not ready | `422` problem detail with an `errors` map keyed by JSON Pointer (for example `/notification/commodities`), without saved answer values |

`GET /notifications/{id}` reads from the primary so it returns the saved submission without waiting for secondary replication. Ordinary draft PATCH cannot edit it.

The submit route is always registered and needs no submission-specific configuration. Deploy matching declaration versions in the frontend and backend. Restrict access to the deployed API to trusted callers: it checks the organisation and recorded capacity but does not independently authenticate the creator, signer or agent name asserted by the frontend. All backend instances must advance the draft version.

The HTTP integration tests use the standard submission contract without overrides. They create drafts and save arrival, export/CHED and commodity details through the API before submitting EU and rest-of-world notifications. They check that stale versions are rejected and saved answers survive submission unchanged. They also cover agent submission with a different signer from the creator, rejection of a different agency or an older draft, and retry and failure behaviour.
