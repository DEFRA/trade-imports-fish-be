# Error Handling

[`GlobalExceptionHandler`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/exceptions/GlobalExceptionHandler.java) is Spring REST controller advice. The errors it handles use `application/problem+json`. Errors left to Spring, such as a missing route, may have a different format.

| Status |              Type suffix               |                                                         When returned                                                         |                              Response detail                              |
|--------|----------------------------------------|-------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------|
| `400`  | `validation-error`                     | A parsed body fails Bean Validation or a commodity selection is invalid                                                       | Validation summary and an `errors` map by field                           |
| `400`  | `validation-error`                     | Unreadable body, missing required header or query parameter, blank organisation query parameter or identifier binding failure | Generic guidance about the body, identifiers and headers; no `errors` map |
| `404`  | `not-found`                            | Missing notification, document set or file, or no active registration for a first document-set save                           | The service's resource-specific message                                   |
| `409`  | `conflict`                             | Conflicting replay, ownership or draft-state mismatch, duplicate registration or already attached document ID                 | The service's conflict message                                            |
| `503`  | `commodity-reference-data-unavailable` | Commodity reference data needed for a PATCH request is unavailable                                                            | `Commodity reference data is unavailable. Please try again later.`        |
| `500`  | `internal-error`                       | An unexpected runtime exception reaches the advice                                                                            | Generic message; the exception is logged server-side                      |

Each type is prefixed by `https://api.cdp.defra.cloud/problems/`. See [notification request validation](api.md#request-validation) and [supporting documents](document-api.md) for route-specific requirements. Malformed JSON is an unreadable body and returns `400`, not `500`.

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

The advice logs invalid requests, missing resources and conflicts at `WARN`. It logs unavailable commodity reference data and unexpected errors at `ERROR` with a stack trace. If the caller supplied a nonblank [tracing header](filters.md#request-tracing), the response includes `traceId`. Use it to find the corresponding `trace.id` in service logs.
