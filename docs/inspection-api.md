# Inspection API

The frontend sends a signed JWT in `Authorization: Bearer <token>` on every inspection GET route. These routes read the `notifications` collection; they do not submit or update a notification.

|                         Route                          |                                                                                                                            Selection                                                                                                                             |
|--------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `GET /consignments?limit=10&offset=0`                  | A page of `SUBMITTED` notifications at the caller's port, newest `submittedAt` first, then descending ID. Port filtering happens before sorting and pagination. `limit` is 1 or greater, with no upper bound (default 10); `offset` is non-negative (default 0). |
| `GET /consignments/{reference}`                        | A `SUBMITTED` notification with this reference, at the caller's port. Used by both the dashboard search by reference and the consignment page.                                                                                                                   |
| `GET /consignments/{reference}/documents/{documentId}` | An entry in `notification.documents` whose `documentId` matches and whose `documentType` is `CATCH_CERTIFICATE`, on a `SUBMITTED` notification at the inspector's port. The consignment access check runs first.                                                 |

All three routes return stored data. A missing, draft or deleted reference returns `404`. A submitted reference at a different port returns `403`, so a caller with a valid port assignment can distinguish that case from a missing reference. On the document route, `403` takes precedence over document lookup, so a document at another port returns `403` whether or not it exists; a document absent from a consignment at the caller's port, or one that is not a catch certificate, returns `404`.

## List response

`GET /consignments` returns `200` with `items`, the requested `limit` and `offset`, and `total`: the number of `SUBMITTED` consignments at the caller's port, ignoring `limit` and `offset`, so the UI can show "Showing x of y results". A port with no consignments, or an `offset` past the end, returns `200` with empty `items` (`total` is still the port-wide count). Absent fields are omitted rather than sent as `null`.

```json
{
  "items": [
    {
      "reference": "GBN-FIS-26-M4X9B",
      "status": "SUBMITTED",
      "arrival": { "expectedArrivalAt": "2026-11-30T06:00:00Z" },
      "importer": { "name": "New England Seafood International Ltd" },
      "countryOfExport": "IS",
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

The query projects only these fields; fishery product weights, party EORI and contact details, and internal identifiers are not read or returned. See [`ConsignmentService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/ConsignmentService.java) for the query and `ConsignmentMapper` for the mapping.

## Detail response

`GET /consignments/{reference}` returns `200` with one consignment. It serves both the dashboard search by reference (which reads the same list-item values) and the consignment page, so the frontend picks the fields it needs. Absent fields are omitted rather than sent as `null`.

```json
{
  "reference": "GBN-FIS-26-M4X9B",
  "status": "SUBMITTED",
  "arrival": { "expectedArrivalAt": "2026-11-30T06:00:00Z" },
  "importer": { "name": "New England Seafood International Ltd", "eori": "GB123456789012" },
  "transport": {
    "mode": "VESSEL",
    "vesselName": "NORDIC STAR",
    "imoNumber": "9876543",
    "containerNumbers": ["MSCU1102101", "MSCU1102102"]
  },
  "countryOfExport": "IS",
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
```

Weights are the importer's declared weights. The notification stores no separate catch certificate, processing statement or non-manipulation declaration weights, so none are returned. Agent, exporter, contact details, addresses, `submittedAt`, CHED, border control post, fishery product weights and internal identifiers are not read or returned. The port of entry is read only to make the access decision.

## Catch certificate response

`GET /consignments/{reference}/documents/{documentId}` returns `200` with the matching catch certificate entry plus the consignment data a certificate page shows. Full party addresses and contact details are returned **only** on this route. Absent fields are omitted rather than sent as `null`.

```json
{
  "reference": "GBN-FIS-26-M4X9B",
  "documentId": "CC-IS-2026-11021-01",
  "documentType": "CATCH_CERTIFICATE",
  "documentReference": "ISL 2026 CC 004417",
  "reviewStatus": "COMPLETE",
  "arrival": { "portOfEntry": "GBGSY", "expectedArrivalDate": "2026-11-30" },
  "transport": {
    "mode": "VESSEL",
    "vesselName": "NORDIC STAR",
    "imoNumber": "9876543",
    "containerNumbers": ["MSCU1102101", "MSCU1102102"],
    "transportDocumentReference": "BL-ISL-2026-0318"
  },
  "countryOfExport": "IS",
  "exporter": {
    "name": "Nordic Catch ehf",
    "address": { "addressLine1": "Hafnarbakki 2", "townOrCity": "Akureyri", "postcode": "600", "countryCode": "IS" }
  },
  "importer": {
    "name": "New England Seafood International Ltd",
    "contactName": "Jamie Example",
    "eori": "GB222333444000",
    "email": "imports@nesi.example",
    "phone": "+44 1472 000000",
    "address": { "addressLine1": "Genesis Way", "townOrCity": "Healing, Grimsby", "postcode": "DN37 9TU", "countryCode": "GB" }
  },
  "agent": {
    "name": "Example Customs Agents Ltd",
    "contactName": "Sam Agent",
    "eori": "GB555666777000",
    "email": "sam@examplecustoms.example",
    "phone": "+44 1394 000000",
    "address": { "addressLine1": "Port Road", "townOrCity": "Felixstowe", "postcode": "IP11 3XX", "countryCode": "GB" }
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

Only the matching document entry is returned, not the full `documents` list. `transport.vesselName` is the carrying vessel, not the fishing vessel, and `arrival.portOfEntry` / `expectedArrivalDate` stand in for the certificate's port and date of landing. Catch area, catch dates, fishing licence, flag state, call sign and validating authority are not stored in V1 and are not returned. Party fields are copied by name, so any other stored party keys, internal identifiers, `creationRequest` and `declaration` are never returned.

## How a token selects a port

1. Verify the signature using the trusted issuer's public keys, check issuer and audience, require an expiry, and validate the time window. A missing or invalid bearer token returns `401`.
2. Require `serviceId` to equal `trade-imports-fish-frontend` and `roles` to contain the exact entry `<currentRelationshipId>:CompetentAuthority:3`. A role on a different relationship or a different level does not count.
3. Find exactly one six-field `relationships[]` entry whose first field equals `currentRelationshipId`. Its third field must be an allowlisted port name. Unknown names, missing roles, duplicate active relationships and malformed entries return `403` before a Mongo lookup.
4. Resolve the name to accepted values: `Port of Grimsby` -> `GBGSY` / `GRIMSBY`; `Port of Dover` -> `GBDVR` / `DOVER`. The actual Dover relationship ID is not yet known; the ID in the signed token selects its active relationship entry, then the allowlisted name selects the values. Compare `portOfEntry` ignoring case and whitespace. The list query applies an anchored, case-insensitive Mongo regex before sort/skip/limit; detail and document normalize the stored value before checking it against the accepted set. `FELIXSTOWE` and `Port of Grimsby` are not accepted Mongo values.

## Trusted issuer configuration

Configure `INSPECTION_JWT_ISSUER` (the exact `iss`, including any trailing slash) and `INSPECTION_JWT_AUDIENCE` (the expected `aud`). Without both, the inspection routes deny access; this does not add authentication to the [notification draft routes](api.md). The `local` Spring profile defaults to the frontend stub's issuer `http://localhost:3007/131a35fb-0422-49c9-8753-15217cec5411/v2.0/` and audience `d6b8dacf-f58b-461b-b275-8ea3a75351a2`.

By default, the backend discovers signing keys from the issuer. Set `INSPECTION_JWT_JWK_SET_URI` if the keys must be fetched at a different address, for example when the backend runs in Docker and the stub runs on the host. Use the stub's published JWKS path with a host reachable from the backend; keep the issuer equal to the token's `iss`. Use HTTPS for deployed issuers and key endpoints.

With the backend running locally and a fresh token from the frontend in `PHA_TOKEN`:

```powershell
Invoke-RestMethod 'http://localhost:8085/consignments' -Headers @{ Authorization = "Bearer $env:PHA_TOKEN" }
```

For a successful Grimsby read, Mongo must contain a `SUBMITTED` notification with `notification.arrival.portOfEntry` matching `GBGSY` or `GRIMSBY` (case and whitespace ignored). Dover accepts `GBDVR` or `DOVER`. The [draft creation flow](api.md) alone does not produce submitted records.
