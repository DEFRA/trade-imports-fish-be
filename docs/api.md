# API & Routes

The [notification API](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationController.java) creates, reads and partially updates fish import notification drafts. The separate [submission controller](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationSubmissionController.java) serves `POST /notifications/{id}/submit`; see the [submission contract](notification-api.md#submission-fisb-67). The API does not expose list or delete routes.

The local base URL is `http://localhost:8085`. Swagger UI is at `/swagger-ui.html`, and the OpenAPI definition is at `/v3/api-docs`. Send `application/json` for POST and PATCH; `application/merge-patch+json` is not accepted. Successful responses return JSON. See [Error Handling](error-handling.md) for error response bodies and [Monitoring & Observability](monitoring.md#actuator-endpoints) for Actuator routes.

The controller does not authenticate callers or check organisation membership. PATCH checks the organisation asserted in the body; GET checks the organisation asserted in `X-Organisation-Id`. The caller must be trusted to assert the authenticated organisation.

## Routes

|       Method and path       |                     Success                     |                                                        Input and domain errors                                                         |
|-----------------------------|-------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| `POST /notifications`       | `201 Created` on first save, `200 OK` on replay | `400` invalid request, `409` conflicting reuse of the key                                                                              |
| `GET /notifications/{id}`   | `200 OK` with the matching notification         | `400` invalid UUID or status, or missing organisation header; `404` no matching notification                                           |
| `PATCH /notifications/{id}` | `200 OK` with the updated notification          | `400` invalid request, `404` notification not found, `409` organisation or status mismatch, `503` commodity reference data unavailable |

There is no `PUT /notifications/{id}` route; Spring returns `405 Method Not Allowed` for it.

### Request validation

POST requires the `Idempotency-Key` header. The key and the `{id}` path parameter must use the canonical `8-4-4-4-12` hexadecimal UUID format. Either case is accepted; the service uses the lowercase UUID as the notification ID.

See the [notification draft API contract](notification-api.md#request-and-response-fields) for the accepted POST and PATCH fields and the [controller tests](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationControllerTest.java) for invalid requests.
POST accepts exactly these fields:

|             Field             |                                            Accepted values                                             |
|-------------------------------|--------------------------------------------------------------------------------------------------------|
| `organisationId`              | A non-blank JSON string. Numbers and booleans are not coerced to strings.                              |
| `createdBy`                   | Optional first-save metadata with a non-blank string `userId` and `actingAs` of `IMPORTER` or `AGENT`. |
| `notification.transport.mode` | `VESSEL`, `AIR_FREIGHT` or `ROAD_VEHICLE` (case-sensitive)                                             |

PATCH requires `organisationId`, with the same rules, and a `notification` object containing at least one of these sections:

|            Section             |                                                                                                             Accepted values                                                                                                              |
|--------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `notification.transport.mode`  | As for POST                                                                                                                                                                                                                              |
| `notification.arrival`         | All of `portOfEntry` (upper-case code matching `^[A-Z0-9-]+$`), `expectedArrivalDate` (a real `YYYY-MM-DD` date) and `expectedArrivalTime` (24-hour `HH:mm`). Read as UK local time, the arrival must exist and must not be in the past. |
| `notification.countryOfExport` | Two upper-case letters                                                                                                                                                                                                                   |
| `notification.ched.reference`  | `CHEDP.GB.YYYY.NNNNNNN`. Required with a country outside the EU-27; rejected with an EU-27 country or without `countryOfExport`.                                                                                                         |
| `notification.commodities`     | A non-empty list. See [Commodity details](notification-api.md#commodity-details) for item validation and reference-data behavior.                                                                                                        |

Unknown fields are rejected at every level. This includes the legacy flat `transportMethod` field and server-owned fields such as `id`, `status`, timestamps, `exportRegion`, `arrival.expectedArrivalAt` and `arrival.borderControlPost`. PATCH also rejects explicit `null` sections. Numeric enum values and trailing content after the JSON object are rejected. The [controller tests](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationControllerTest.java) cover these cases.

### Create or replay a draft

Use the journey UUID as the `Idempotency-Key`. Both a first save and a successful replay return `Location: /notifications/{id}` and a notification body. Reusing the key with the original organisation, transport mode and creator metadata returns the original creation representation, even after an update. Its notification content contains only the original transport mode and `updatedAt` is set to `createdAt`. Reusing it with different values returns `409 Conflict`. Use GET to retrieve the current notification.

```bash
ID=$(uuidgen)
curl -i http://localhost:8085/notifications \
  -H "Idempotency-Key: $ID" \
  -H "Content-Type: application/json" \
  -d '{"organisationId":"importer-123","notification":{"transport":{"mode":"AIR_FREIGHT"}}}'
```

Example `201 Created` response body:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "reference": "GBN-FIS-26-AXN04",
  "organisationId": "importer-123",
  "status": "DRAFT",
  "createdAt": "2026-11-16T16:00:00.123Z",
  "updatedAt": "2026-11-16T16:00:00.123Z",
  "notification": {
    "transport": {
      "mode": "AIR_FREIGHT"
    }
  }
}
```

### Update and read a draft

PATCH is a partial update, not an upsert or RFC JSON Merge Patch. It returns the full current notification and refreshes `updatedAt` even when the supplied values are unchanged. [Core Services](services.md#atomic-updates) describes the atomic MongoDB update.

This example combines [arrival](notification-api.md#arrival-details) and [export details](notification-api.md#country-of-export-and-ched-reference). Use a future arrival date when running it. A [commodity list](notification-api.md#commodity-details) can be saved separately or in the same request.

GET requires `X-Organisation-Id`. For a submitted receipt, add `?status=SUBMITTED`; a draft will not match.

```bash
curl -i -X PATCH "http://localhost:8085/notifications/$ID" \
  -H "Content-Type: application/json" \
  -d '{"organisationId":"importer-123","notification":{"arrival":{"portOfEntry":"FELIXSTOWE","expectedArrivalDate":"2027-06-15","expectedArrivalTime":"14:30"},"countryOfExport":"NO","ched":{"reference":"CHEDP.GB.2026.1234567"}}}'

curl -i "http://localhost:8085/notifications/$ID" \
  -H "X-Organisation-Id: importer-123"
```

Example `200 OK` response body:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "reference": "GBN-FIS-26-AXN04",
  "organisationId": "importer-123",
  "status": "DRAFT",
  "createdAt": "2026-11-16T16:00:00.123Z",
  "updatedAt": "2026-11-16T16:05:00.456Z",
  "notification": {
    "transport": {
      "mode": "AIR_FREIGHT"
    },
    "arrival": {
      "portOfEntry": "FELIXSTOWE",
      "expectedArrivalDate": "2027-06-15",
      "expectedArrivalTime": "14:30",
      "expectedArrivalAt": "2027-06-15T13:30:00Z"
    },
    "countryOfExport": "NO",
    "exportRegion": "REST_OF_WORLD",
    "ched": {
      "reference": "CHEDP.GB.2026.1234567"
    }
  }
}
```
