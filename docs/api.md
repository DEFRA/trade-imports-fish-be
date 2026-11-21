# API & Routes

The [notification API](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationController.java) creates, reads and updates fish import notification drafts. It does not expose list, delete or submit routes.

The local base URL is `http://localhost:8085`. Swagger UI is at `/swagger-ui.html`, and the OpenAPI definition is at `/v3/api-docs`. Send JSON for POST and PUT; successful responses return JSON. See [Error Handling](error-handling.md) for error response bodies and [Monitoring & Observability](monitoring.md#actuator-endpoints) for Actuator routes.

The controller does not authenticate callers or check organisation membership. On update, it checks that the organisation ID in the body matches the stored value; this is not an authorization check. GET looks up the notification by ID alone.

## Routes

| Method and path           | Success                                         | Input and domain errors                                                                    |
| ------------------------- | ----------------------------------------------- | ------------------------------------------------------------------------------------------ |
| `POST /notifications`     | `201 Created` on first save, `200 OK` on replay | `400` invalid request, `409` conflicting reuse of the key                                  |
| `GET /notifications/{id}` | `200 OK` with the current notification          | `400` invalid ID, `404` notification not found                                             |
| `PUT /notifications/{id}` | `200 OK` with the updated notification          | `400` invalid request, `404` notification not found, `409` organisation or status mismatch |

### Request validation

POST requires the `Idempotency-Key` header. The key and the `{id}` path parameter must use the canonical `8-4-4-4-12` hexadecimal UUID format. Either case is accepted; the service uses the lowercase UUID as the notification ID.

POST and PUT both require exactly these fields:

| Field             | Accepted values                                                           |
| ----------------- | ------------------------------------------------------------------------- |
| `organisationId`  | A non-blank JSON string. Numbers and booleans are not coerced to strings. |
| `transportMethod` | `ship-or-vessel`, `air-freight` or `road-vehicle`                         |

Unknown fields (including response-only fields such as `id`, `status` and timestamps), numeric enum values and trailing content after the JSON object are rejected. The [controller tests](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationControllerTest.java) cover these cases.

### Create or replay a draft

Use the journey UUID as the `Idempotency-Key`. Both a first save and a successful replay return `Location: /notifications/{id}` and a notification body. Reusing the key with the original organisation and transport method returns the original creation representation, even after an update. Reusing it with different values returns `409 Conflict`. Use GET to retrieve the latest transport method.

```bash
ID=$(uuidgen)
curl -i http://localhost:8085/notifications \
  -H "Idempotency-Key: $ID" \
  -H "Content-Type: application/json" \
  -d '{"organisationId":"importer-123","transportMethod":"air-freight"}'
```

Example `201 Created` response body:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "reference": "GBN-FIS-26-AXN04",
  "status": "DRAFT",
  "organisationId": "importer-123",
  "createdAt": "2026-11-16T16:00:00.123Z",
  "updatedAt": "2026-11-16T16:00:00.123Z",
  "transportMethod": "air-freight"
}
```

### Update and read a draft

PUT is not an upsert. For a `DRAFT` with a matching organisation ID, it sets the transport method and refreshes `updatedAt`, leaving the other response fields unchanged. Repeating the same PUT still performs an update.

```bash
curl -i -X PUT "http://localhost:8085/notifications/$ID" \
  -H "Content-Type: application/json" \
  -d '{"organisationId":"importer-123","transportMethod":"road-vehicle"}'

curl -i "http://localhost:8085/notifications/$ID"
```
