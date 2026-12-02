# Core Services

[`NotificationService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/NotificationService.java) implements draft creation, retrieval and transport updates. For the HTTP contract, see [API & Routes](api.md).

## MongoDB persistence

[`Notification`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/Notification.java) maps to the `notifications` collection. The canonical journey UUID is stored as the string `_id`; it is not a MongoDB ObjectId. `reference` has a unique index, created automatically with the default [MongoDB configuration](configuration.md#mongodb). `DRAFT` is the only implemented status.

`createdAt` is set from the application clock in UTC at millisecond precision, and `updatedAt` starts at the same instant. The document also stores `creationTransportMethod`, which is not serialized to JSON or changed by updates.

[`NotificationRepository`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/repository/NotificationRepository.java) uses primary reads, overriding the MongoDB client's default preference for secondaries. The service uses the repository for lookups and inserts; it uses `MongoTemplate` for atomic updates.

## Creation and duplicate handling

The service looks up the key before inserting. On a new draft it allocates a `GBN-FIS-YY-XXXXX` reference: `YY` is the two-digit UTC year and `XXXXX` is five random uppercase letters or digits.

On a duplicate key during insert, the service looks up the notification ID again so concurrent requests using the same key are resolved against the winning insert. If there is no matching ID and the generated reference is already taken, it tries another reference, with at most five insert attempts in total. Other duplicate-key failures propagate; exhausting reference attempts raises an internal error.

For a replay, the service checks the stored status, organisation and original transport method. It builds the response using the original transport method and sets both response timestamps to `createdAt`; it does not change the stored document.

## Atomic updates

The update matches `_id`, `organisationId` and `DRAFT` in a single `findAndModify` operation. It sets `transportMethod` and uses MongoDB's current date for `updatedAt`, then returns the updated document. If no document matches, a primary lookup distinguishes a missing notification from an organisation or status conflict.

The [notification integration tests](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/integration/NotificationIT.java) cover concurrent first saves, replay after update and the persisted fields.

## JSON schema resources

The [aggregate schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-aggregate.schema.json) and [submission schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-submitted.schema.json) describe a broader notification model. They are not used to validate the current draft request or MongoDB document. The implemented API accepts the smaller draft payload described in [Request validation](api.md#request-validation).
