# Core Services

[`NotificationService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/NotificationService.java) implements draft creation, retrieval and partial draft updates. For the HTTP contract, see [API & Routes](api.md).

## MongoDB persistence

[`NotificationAggregate`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/NotificationAggregate.java) maps to the `notifications` collection. The canonical journey UUID is stored as the string `_id`; it is not a MongoDB ObjectId. `reference` has a unique index, created automatically with the default [MongoDB configuration](configuration.md#mongodb). A record stays `DRAFT` until [submission](notification-api.md#submission-fisb-67) succeeds.

`createdAt` is set from the application clock in UTC at millisecond precision, and `updatedAt` starts at the same instant. Both are BSON dates. [`Notification`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/Notification.java) holds the nested `notification` content. Arrival date and time are local strings; the derived `expectedArrivalAt` is a BSON date.

The document also stores a private `creationRequest` containing the organisation ID and nested notification content accepted at creation (currently the transport mode). It is stored outside `notification`, is not serialized to JSON and is not changed by updates. [ADR 0002](adr/0002-idempotent-creation-replay.md) records this decision.

[`NotificationRepository`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/repository/NotificationRepository.java) uses primary reads, overriding the MongoDB client's default preference for secondaries. The service uses the repository for lookups and inserts; it uses `MongoTemplate` for atomic updates.

## Creation and duplicate handling

The service looks up the key before inserting. On a new draft it allocates a `GBN-FIS-YY-XXXXX` reference: `YY` is the two-digit UTC year and `XXXXX` is five random uppercase letters or digits.

On a duplicate key during insert, the service looks up the notification ID again so concurrent requests using the same key are resolved against the winning insert. If there is no matching ID and the generated reference is already taken, it tries another reference, with at most five insert attempts in total. Other duplicate-key failures propagate; exhausting reference attempts raises an internal error.

For a [creation replay](api.md#create-or-replay-a-draft), the service checks the draft status, stored organisation, immutable `createdBy` and `creationRequest`. It reconstructs the original response without writing to MongoDB. A stored draft without `creationRequest` raises an internal error.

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

## Document persistence

[`DocumentService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/DocumentService.java) uses two collections alongside `notifications`. Both document repositories use primary reads.

|                                                                            Collection                                                                             |                                                                                                            Key and lifetime                                                                                                            |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`document_upload_sessions`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/UploadSession.java) | The string `_id` is the upload ID. The record links to the notification UUID. A TTL index on `created` expires registrations after 24 hours. The service also checks the deadline before first save, independently of MongoDB cleanup. |
| [`document_sets`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/DocumentSet.java)              | MongoDB ObjectId `_id`, unique `uploadId` and indexed `notificationReferenceNumber`. Stores the final status and ordered file metadata without a TTL.                                                                                  |

Creating a set and attaching its files run in one MongoDB transaction. Marking a file deleted and detaching it also run in one transaction. Both operations use snapshot reads, primary read preference and majority writes. A standalone MongoDB server cannot perform these transactions; [local Compose](architecture.md#running-locally) configures a replica set.

The append matches the owned draft and excludes IDs already present in `notification.documents`. It concatenates references to the existing array, treating a missing or null array as empty. Concurrent saves with distinct IDs can both append without replacing each other's changes. A duplicate attachment prevents the new set from committing. The service exposes transient MongoDB errors to the driver's transaction retry mechanism.

For [document-set retries](document-api.md#retry-after-an-uncertain-result) and reads, the saved set links to the notification by reference number, not through the temporary registration.

## JSON schema resources

The [aggregate schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-aggregate.schema.json) describes canonical notification JSON. [Schema assertions](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/NotificationSchemaAssertions.java) check canonical response JSON against the aggregate schema with format checks enabled. Draft writes accept the smaller payload described in the [draft contract](notification-api.md). Submission validates the proposed canonical record, not the raw MongoDB document, against the [submitted schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-submitted.schema.json), which includes the aggregate rules.
