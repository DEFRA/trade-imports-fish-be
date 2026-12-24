# Error Handling

[`GlobalExceptionHandler`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/exceptions/GlobalExceptionHandler.java) is Spring REST controller advice. The errors it handles use `application/problem+json`. Errors left to Spring, such as a missing route, may have a different format.

| Status |              Type suffix               |                                                                                                     When returned                                                                                                     |                                                   Response detail                                                   |
|--------|----------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| `400`  | `validation-error`                     | A parsed body fails Bean Validation                                                                                                                                                                                   | Validation summary and an `errors` map by field                                                                     |
| `400`  | `validation-error`                     | A PATCH commodity selection has an unknown or duplicate commodity code, or a duplicate species code or a species not listed for the commodity                                                                         | Validation summary and an `errors` map with one entry keyed by the offending field                                  |
| `400`  | `validation-error`                     | The body is unreadable, a non-Authorization required header or query parameter is missing, `organisationId` is blank, or an identifier or pagination parameter cannot be bound                                        | Generic guidance about the body, identifiers and headers; no `errors` map                                           |
| `400`  | `validation-error`                     | An [inspection list](inspection-api.md#list-response) request has `limit` below 1 or a negative `offset`                                                                                                              | `limit must be 1 or greater` or `offset must be zero or greater`; no `errors` map                                   |
| `400`  | `validation-error`                     | A submit request has an unapproved declaration version or does not accept the declaration exactly once                                                                                                                | `Notification submission validation failed` and an `errors` map keyed by JSON Pointer                               |
| `401`  | `unauthorized`                         | An [inspection](inspection-api.md#authorization-header) request has no `Authorization` header                                                                                                                         | `Authorization header is required`                                                                                  |
| `403`  | `forbidden`                            | The inspection header does not match a known organisation UUID, or the submitted consignment is not at its assigned port                                                                                              | `Not authorised for this inspection`                                                                                |
| `404`  | `not-found`                            | No submitted consignment matches the reference, no catch certificate matches the document ID at the selected port, or a notification, document set, file or active upload registration is missing                     | Resource-specific message, such as `Consignment not found with reference: ...` or `Document not found with id: ...` |
| `409`  | `conflict`                             | A create key is reused for a different request; an update or submission has an ownership, status, version or agent-capacity conflict; or a document operation conflicts with ownership, replay or an existing file ID | The service's conflict message                                                                                      |
| `422`  | `validation-error`                     | A submitted draft fails the [submitted schema](notification-api.md#submission-fisb-67)                                                                                                                                | `Notification submission validation failed` and an `errors` map keyed by JSON Pointer                               |
| `503`  | `commodity-reference-data-unavailable` | Commodity reference data needed for a PATCH request is unavailable                                                                                                                                                    | `Commodity reference data is unavailable. Please try again later.`                                                  |
| `500`  | `internal-error`                       | An unexpected runtime exception reaches the advice                                                                                                                                                                    | Generic message; the exception is logged server-side                                                                |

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
