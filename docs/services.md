# Core Services

[`NotificationService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/NotificationService.java) implements draft creation, retrieval and partial draft updates. For the HTTP contract, see [API & Routes](api.md).

## MongoDB persistence

[`NotificationAggregate`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/NotificationAggregate.java) maps to the `notifications` collection. The canonical journey UUID is stored as the string `_id`; it is not a MongoDB ObjectId. `reference` has a unique index, created automatically with the default [MongoDB configuration](configuration.md#mongodb). A record stays `DRAFT` until [submission](notification-api.md#submission-fisb-67) succeeds.

`createdAt` is set from the application clock in UTC at millisecond precision, and `updatedAt` starts at the same instant. Notification content is stored in the nested `notification` field, using the same paths as the API JSON.

The document also stores a private `creationRequest` containing the organisation ID and nested notification content accepted at creation (currently the transport mode). It is stored outside `notification`, is not serialized to JSON and is not changed by updates. [ADR 0002](adr/0002-idempotent-creation-replay.md) records this decision.

[`NotificationRepository`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/repository/NotificationRepository.java) uses primary reads, overriding the MongoDB client's default preference for secondaries. The service uses the repository for lookups and inserts; it uses `MongoTemplate` for atomic updates.

## Creation and duplicate handling

The service looks up the key before inserting. On a new draft it allocates a `GBN-FIS-YY-XXXXXX` reference: `YY` is the two-digit UTC year and `XXXXXX` is six random Crockford base32 characters (digits and upper-case letters without I, L, O and U).

On a duplicate key during insert, the service looks up the notification ID again so concurrent requests using the same key are resolved against the winning insert. If there is no matching ID and the generated reference is already taken, it tries another reference, with at most five insert attempts in total. Other duplicate-key failures propagate; exhausting reference attempts raises an internal error.

For a replay, the service checks that the stored status is `DRAFT` and that the request's organisation, immutable `createdBy` and transport mode match the first save; otherwise it returns a conflict. It reconstructs the original response, with the original transport mode and both timestamps set to `createdAt`. It does not change the stored document. A stored draft without `creationRequest` raises an internal error.

## Atomic updates

The update matches `_id`, `organisationId` and `DRAFT` in a single `findAndModify` operation that reads from the primary. Omitted sections are preserved. For scalar and object sections, it writes only the supplied dotted fields, preserving other fields in the same section. A supplied commodities list is resolved and replaces the entire stored `notification.commodities` array:

|       Request section        |                                                                               Fields written                                                                               |
|------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `transport`                  | `notification.transport.mode`                                                                                                                                              |
| `arrival`                    | `notification.arrival.portOfEntry`, `.expectedArrivalDate`, `.expectedArrivalTime` and the derived `.expectedArrivalAt` (UK local time converted to UTC)                   |
| `countryOfExport` and `ched` | `notification.countryOfExport` and the derived `notification.exportRegion`; then `notification.ched.reference` for `REST_OF_WORLD`, or unsets `notification.ched` for `EU` |
| `commodities`                | The complete resolved `notification.commodities` list                                                                                                                      |

Every update also sets `updatedAt` to MongoDB's current date and returns the updated document. If no document matches, a primary lookup distinguishes a missing notification from an organisation or status conflict.

The [notification integration tests](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/integration/NotificationIT.java) cover concurrent first saves, replay after update, partial updates and the persisted fields.

## JSON schema resources

`src/main/resources/schemas/gbn-fis-v1/` holds the GBN-FIS profile, version 1: the profile and submitted schemas, the canonical core and the codelists. `GbnFisMapper` maps the stored notification to the profile and `GbnFisPayloadValidator` checks the result before every save. Submission maps the proposed submitted record and checks it against `gbn-fis-v1.submitted.schema.json`. See [GBN-FIS profile](gbn-fis-profile.md). Draft writes still accept the smaller payload described in [Request validation](api.md#request-validation).
