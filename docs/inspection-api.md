# Inspection API

Send the inspection organisation's UUID in the `Authorization` header on every inspection request. Each organisation maps to exactly one port. These routes read the `notifications` collection; they do not submit or update a notification.

|                             Route                              |                                                                                                             Selection                                                                                                             |
|----------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `GET /consignments?limit=10&offset=0`                          | A page of submitted notifications at the caller's port, newest `submittedAt` first, then descending ID. Port filtering happens before sorting and pagination. `limit` defaults to 10 and is capped at 10; `offset` defaults to 0. |
| `GET /consignments/{reference}`                                | A submitted notification with this reference, at the caller's port. Used by both the dashboard search by reference and the consignment page.                                                                                      |
| `GET /consignments/{reference}/documents/{documentId}`         | An entry in `notification.documents` whose `documentId` matches and whose `documentType` is `CATCH_CERTIFICATE`, on a submitted notification at the inspector's port. The consignment access check runs first.                    |
| `GET /consignments/{reference}/documents/{documentId}/content` | The original catch certificate PDF for that document, streamed inline from S3. The same consignment and catch certificate checks run first. See [PDF content](#pdf-content).                                                      |

The first three routes return stored data; the content route streams the uploaded file. A missing, draft or deleted reference returns `404`. A submitted reference at a different port returns `403`, so a caller with a valid port assignment can distinguish that case from a missing reference. On the document route, `403` takes precedence over document lookup, so a document at another port returns `403` whether or not it exists; a document absent from a consignment at the caller's port, or one that is not a catch certificate, returns `404`.

The consignment response's `status` is the inspection workflow status, stored separately as `inspectionStatus`. A successful notification submission initializes it to `IN_PROGRESS`. The possible values are `SUBMITTED`, `REQUIRES_DOCUMENT_CHECK`, `IN_PROGRESS`, `REQUEST_ADDITIONAL_INFORMATION`, `REFERRED_TO_MMO`, `COMPLETED`, `REQUIRES_PHYSICAL_INSPECTION`, `APPEAL_UNDER_REVIEW`, `REFERRED_TO_ENFORCEMENT`, `REJECTED` and `CLOSED`. A record without a stored value returns no `status`. The notification lifecycle `status` remains `SUBMITTED` and continues to control draft/submission behavior and consignment visibility. These inspection routes do not yet provide an endpoint to change workflow status. Risk flags are not currently stored, derived or returned by this API.

## Authorization header

Send one UUID as plain text, with no prefix or quotes. For example, to list Grimsby consignments locally:

```powershell
$headers = @{ Authorization = '7c9e6679-7425-40de-944b-e07fc1f90ae7' }
Invoke-RestMethod 'http://localhost:8085/consignments' -Headers $headers
```

[`InspectionController`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/InspectionController.java) checks the header before pagination or database access. A missing header returns `401`. A present value that does not exactly match one of the following keys returns `403`, including an empty value, a prefixed UUID, an unknown UUID or multiple values.

|         `Authorization` value          |  Port   |
|----------------------------------------|---------|
| `7c9e6679-7425-40de-944b-e07fc1f90ae7` | Grimsby |
| `b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05` | Dover   |

[`InspectionPortResolver`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/InspectionPortResolver.java) holds this fixed map. The UUID selects a port; it does not verify the caller's identity. There is no separate role check. The header does not apply to the [notification draft routes](api.md).

All four routes match only the port name in `notification.arrival.portOfEntry`, ignoring case and leading or trailing whitespace, including non-breaking spaces and other Unicode separators. For example, ` gRiMsBy ` matches Grimsby, but `Grim sby`, `Port of Grimsby` and the UN/LOCODE `GBGSY` do not. Only `SUBMITTED` records are visible; creating a draft alone will not populate the list.

## Country names

List, detail and catch certificate responses use English country names for `countryOfExport`. On catch certificates, `exporter.address.countryCode`, `importer.address.countryCode` and `agent.address.countryCode` also contain display names, so clients can show addresses without looking up country codes.

The API converts recognised two-letter ISO country codes to English names, ignoring case and surrounding whitespace. For example, `IS` becomes `Iceland`. Both `GB` and `UK` become `United Kingdom`. Unrecognised values are returned unchanged.

## List response

`GET /consignments` returns `200` with `items`, the effective `limit`, the requested `offset` and `total`. The service honours limits of 1 to 10. Larger limits return `200` with `limit: 10` and at most 10 items. A limit below 1 or a negative offset returns `400`.

`total` counts all `SUBMITTED` consignments at the caller's port, regardless of pagination. For example, with 46 matches, request offsets 0, 10, 20, 30 and 40 at the default limit and append each page. The last page contains six items and still reports `limit: 10` and `total: 46`. A port with no consignments or an offset at or beyond the end returns `200` with empty `items`. Absent fields are omitted rather than sent as `null`.

```json
{
  "items": [
    {
      "reference": "GBN-FIS-26-M4X9B",
      "status": "IN_PROGRESS",
      "arrival": { "portOfEntry": "Grimsby", "expectedArrivalAt": "2026-11-30T06:00:00Z" },
      "importer": { "name": "New England Seafood International Ltd" },
      "countryOfExport": "Iceland",
      "commodities": [
        {
          "commodityCode": "03024400",
          "description": "Mackerel, fresh or chilled",
          "totalNetWeightKg": 2000.0,
          "species": [
            { "speciesCode": "MAC", "commonName": "Atlantic mackerel", "scientificName": "Scomber scombrus", "netWeightKg": 1200.0 }
          ]
        }
      ],
      "documents": [
        { "documentId": "CC-IS-2026-11021-01", "documentType": "CATCH_CERTIFICATE", "documentReference": "ISL 2026 CC 004417", "reviewStatus": "COMPLETE" }
      ]
    }
  ],
  "limit": 10,
  "offset": 0,
  "total": 31
}
```

The list omits fishery product weights, party EORI and contact details, and internal identifiers. See [`ConsignmentService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/ConsignmentService.java) for the query and [`ConsignmentMapper`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/ConsignmentMapper.java) for the mapping.

## Detail response

`GET /consignments/{reference}` returns `200` with one consignment. It serves both the dashboard search by reference (which reads the same list-item values) and the consignment page, so the frontend picks the fields it needs. Absent fields are omitted rather than sent as `null`.

For every document type, `documents[].documentName` is the original upload filename. The catch certificate response returns `documentName` at the top level. The paginated list does not include it.

Both detail routes match `documentId` to `files[].fileId` in `document_sets` for the same notification reference. Only complete files in ready sets that have not been removed or deleted qualify. If no file matches or the filename is blank, the API omits `documentName` and keeps `documentId`. Use `documentId` in URLs and as the fallback label. `documentReference` comes from the notification, never from the filename.

```json
{
  "reference": "GBN-FIS-26-M4X9B",
  "status": "IN_PROGRESS",
  "submittedAtDate": "2026-11-27T10:15:00Z",
  "arrival": { "portOfEntry": "Grimsby", "expectedArrivalAt": "2026-11-30T06:00:00Z" },
  "importer": { "name": "New England Seafood International Ltd", "eori": "GB123456789012" },
  "transport": {
    "mode": "VESSEL",
    "vesselName": "NORDIC STAR",
    "imoNumber": "9876543",
    "containerNumbers": ["MSCU1102101", "MSCU1102102"]
  },
  "countryOfExport": "Iceland",
  "commodities": [
    {
      "commodityCode": "03024400",
      "description": "Mackerel, fresh or chilled",
      "totalNetWeightKg": 2000.0,
      "species": [
        { "speciesCode": "MAC", "commonName": "Atlantic mackerel", "scientificName": "Scomber scombrus", "netWeightKg": 1200.0 }
      ]
    }
  ],
  "documents": [
    { "documentId": "CC-IS-2026-11021-01", "documentName": "Catch certificate.pdf", "documentType": "CATCH_CERTIFICATE", "documentReference": "ISL 2026 CC 004417", "reviewStatus": "COMPLETE" }
  ]
}
```

Weights are the importer's declared weights. The notification stores no separate catch certificate, processing statement or non-manipulation declaration weights, so none are returned. The [detail response](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ConsignmentDetailResponse.java) returns the notification's `submittedAt` timestamp as `submittedAtDate`. `arrival.portOfEntry` is the assigned port's display name (`Grimsby` or `Dover`) on list items, details and certificates. On list items and details, `arrival` is omitted when the notification has no arrival, or when it has neither a stored `portOfEntry` nor an `expectedArrivalAt`. The detail `importer` is omitted when it has neither a `name` nor an `eori`. Agent, exporter, contact details, addresses, CHED, border control post, fishery product weights and internal identifiers are not read or returned.

## Catch certificate response

If multiple document types share a `documentId`, the route selects the first `CATCH_CERTIFICATE` with that ID, regardless of where other types appear in the list.

`GET /consignments/{reference}/documents/{documentId}` returns `200` with the matching catch certificate entry plus the consignment data a certificate page shows. Full party addresses and contact details are returned **only** on this route. Absent fields are omitted rather than sent as `null`.

**Document ID lookup:** After checking consignment access, the service returns the first entry matching both the requested `documentId` and the `CATCH_CERTIFICATE` type, ignoring entries of other types. If no such entry exists, it returns `404`.

```json
{
  "reference": "GBN-FIS-26-M4X9B",
  "documentId": "CC-IS-2026-11021-01",
  "documentName": "Catch certificate.pdf",
  "documentType": "CATCH_CERTIFICATE",
  "documentReference": "ISL 2026 CC 004417",
  "reviewStatus": "COMPLETE",
  "arrival": { "portOfEntry": "Grimsby", "expectedArrivalDate": "2026-11-30" },
  "transport": {
    "mode": "VESSEL",
    "vesselName": "NORDIC STAR",
    "imoNumber": "9876543",
    "containerNumbers": ["MSCU1102101", "MSCU1102102"],
    "transportDocumentReference": "BL-ISL-2026-0318"
  },
  "countryOfExport": "Iceland",
  "exporter": {
    "name": "Nordic Catch ehf",
    "address": { "addressLine1": "Hafnarbakki 2", "townOrCity": "Akureyri", "postcode": "600", "countryCode": "Iceland" }
  },
  "importer": {
    "name": "New England Seafood International Ltd",
    "contactName": "Jamie Example",
    "eori": "GB222333444000",
    "email": "imports@nesi.example",
    "phone": "+44 1472 000000",
    "address": { "addressLine1": "Genesis Way", "townOrCity": "Healing, Grimsby", "postcode": "DN37 9TU", "countryCode": "United Kingdom" }
  },
  "agent": {
    "name": "Example Customs Agents Ltd",
    "contactName": "Sam Agent",
    "eori": "GB555666777000",
    "email": "sam@examplecustoms.example",
    "phone": "+44 1394 000000",
    "address": { "addressLine1": "Port Road", "townOrCity": "Felixstowe", "postcode": "IP11 3XX", "countryCode": "United Kingdom" }
  },
  "commodities": [
    {
      "commodityCode": "03024400",
      "description": "Mackerel, fresh or chilled",
      "totalNetWeightKg": 2000.0,
      "totalNetFisheryProductWeightKg": 1900.0,
      "species": [
        { "speciesCode": "MAC", "commonName": "Atlantic mackerel", "scientificName": "Scomber scombrus", "netWeightKg": 1200.0, "netFisheryProductWeightKg": 1150.0 }
      ]
    }
  ]
}
```

Only the matching document entry is returned, not the full `documents` list. `transport.vesselName` is the carrying vessel, not the fishing vessel, and `arrival.portOfEntry` / `expectedArrivalDate` stand in for the certificate's port and date of landing. Catch area, catch dates, fishing licence, flag state, call sign and validating authority are not stored in V1 and are not returned. `countryOfExport` (on all consignment routes) and each certificate address `countryCode` are converted to English country names when the stored value is an ISO 3166-1 alpha-2 code (case-insensitive, surrounding whitespace ignored, and `UK` is treated as `GB`); any other value is returned unchanged. Party fields are copied by name, so any other stored party keys, internal identifiers, `creationRequest` and `declaration` are never returned.

## PDF content

`GET /consignments/{reference}/documents/{documentId}/content` returns `200` with `application/pdf`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff` and an inline `Content-Disposition` (with a sanitized filename when the upload has one). `Content-Length` is set when S3 reports it. Access checks match the certificate route: `401`/`403` for the header or port, `404` for a missing consignment or a document that is not a catch certificate.

[`DocumentContentService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/DocumentContentService.java) then finds the file in the `document_sets` collection:

- It reads document sets with `notificationReferenceNumber` equal to the reference and `uploadStatus` of `READY`.
- It selects the file whose `fileId` equals the `documentId`, with `fileStatus` of `COMPLETE`, no `deletedAt` and `removed` not `true`. These are MongoDB values; the [upload results API](document-api.md#record-final-upload-results) accepts lowercase `ready` and `complete`.
- More than one matching active file, or a file whose `s3Bucket` is not the configured documents bucket, fails with `500`.
- A file without `s3Bucket` or `s3Key`, a missing S3 object, or an object that does not start with `%PDF-` returns `404`. The bytes are checked rather than the stored content type.
- Other S3 or read failures surface as `500`.

The bucket is `cdp.s3.documents-bucket` (`CDP_DOCUMENTS_BUCKET`, default `trade-imports-fish-documents`); see [Configuration](configuration.md#s3-documents).
