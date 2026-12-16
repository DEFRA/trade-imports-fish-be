# Error Handling

[`GlobalExceptionHandler`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/exceptions/GlobalExceptionHandler.java) is Spring REST controller advice. The errors it handles use `application/problem+json`. Errors left to Spring, such as a missing route, may have a different format.

| Status |              Type suffix               |                                                                 When returned                                                                 |                              Response detail                              |
|--------|----------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------|
| `400`  | `validation-error`                     | A parsed body fails Bean Validation                                                                                                           | Validation summary and an `errors` map by field                           |
| `400`  | `validation-error`                     | The body is unreadable (for example malformed JSON or an unknown field), a required header is missing, or an identifier cannot be bound       | Generic guidance about the body, identifiers and headers; no `errors` map |
| `403`  | `forbidden`                            | An [inspection](inspection-api.md#how-a-token-selects-a-port) request has no valid port assignment, or the consignment is at a different port | `Not authorised for this inspection`                                      |
| `404`  | `not-found`                            | A valid ID does not match a notification                                                                                                      | `Notification not found with id: ...`                                     |
| `409`  | `conflict`                             | The create key has already been used for a different request, or an update targets a different organisation or non-draft status               | The service's conflict message                                            |
| `503`  | `commodity-reference-data-unavailable` | Commodity reference data needed for a PATCH request is unavailable                                                                            | `Commodity reference data is unavailable. Please try again later.`        |
| `500`  | `internal-error`                       | An unexpected runtime exception reaches the advice                                                                                            | Generic message; the exception is logged server-side                      |

Each type is prefixed by `https://api.cdp.defra.cloud/problems/`. See [Request validation](api.md#request-validation) for the accepted payload and UUID format. Malformed JSON is an unreadable body and returns `400`, not `500`.

## Field validation example

The following valid JSON fails Bean Validation because the organisation is blank and the notification content is missing. Errors for nested fields use dotted paths, such as `notification.transport.mode`.

```bash
curl -i http://localhost:8085/notifications \
  -H "Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000" \
  -H "x-cdp-request-id: docs-validation-example" \
  -H "Content-Type: application/json" \
  -d '{"organisationId":""}'
```

Example response body:

```json
{
  "type": "https://api.cdp.defra.cloud/problems/validation-error",
  "title": "Validation Error",
  "status": 400,
  "detail": "Validation failed for one or more fields",
  "instance": "/notifications",
  "traceId": "docs-validation-example",
  "errors": {
    "organisationId": "Organisation ID is required",
    "notification": "Notification content is required"
  }
}
```

## Log correlation

The advice logs invalid requests, missing notifications and conflicts at `WARN`, and unexpected errors at `ERROR` with a stack trace. If the caller supplied a nonblank [tracing header](filters.md#request-tracing), the response includes `traceId`. Use it to find the corresponding `trace.id` in service logs.
