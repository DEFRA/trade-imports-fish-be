# Core Services

[`NotificationService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/NotificationService.java) implements draft creation, retrieval and partial draft updates; submission is described in [Submission](#submission). For the HTTP contract, see [API & Routes](api.md).

## MongoDB persistence

[`NotificationAggregate`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/NotificationAggregate.java) maps to the `notifications` collection. The canonical journey UUID is stored as the string `_id`; it is not a MongoDB ObjectId. `reference` has a unique index, created automatically with the default [MongoDB configuration](configuration.md#mongodb). A record stays `DRAFT` until [submission](notification-api.md#submission-fisb-67) succeeds.

The [inspection list](inspection-api.md#list-response) uses the `inspection_submitted_port` compound index. It starts with `status`, then `submittedAt` and `_id` in descending order so MongoDB can read submitted records in page order. The final key, `notification.arrival.portOfEntry`, lets MongoDB check the port from the index. The exact count can still examine all submitted index entries because the port comparison ignores case and surrounding whitespace.

`createdAt` is set from the application clock in UTC at millisecond precision, and `updatedAt` starts at the same instant. Both are BSON dates. [`Notification`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/domain/Notification.java) holds the nested `notification` content. Arrival date and time are local strings; the derived `expectedArrivalAt` is a BSON date. Notification content is stored in the nested `notification` field, using the same paths as the API JSON.

The document also stores a private `creationRequest` containing the organisation ID and nested notification content accepted at creation (currently the transport mode). It is stored outside `notification`, is not serialized to JSON and is not changed by updates. [ADR 0002](adr/0002-idempotent-creation-replay.md) records this decision.

The separate `inspectionStatus` field tracks the inspector workflow; it is initialized to `IN_PROGRESS` when submission succeeds. The existing `status` field remains the notification lifecycle (`DRAFT`, `SUBMITTED` or `DELETED`) and continues to control draft updates and inspection-route eligibility. Inspection status is not part of canonical notification JSON.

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

## Submission

[`NotificationSubmissionService`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/NotificationSubmissionService.java) implements `POST /notifications/{id}/submit`; the HTTP contract and responses are in [Submission](notification-api.md#submission-fisb-67). It reads `DRAFT` or `SUBMITTED` records from the primary and applies these steps in order:

1. A missing record returns `404`. A record in another status returns `409`.
2. A retry whose organisation, signer, declaration, agent name and reviewed version (stored version minus one) match the saved `SUBMITTED` record returns it unchanged.
3. Otherwise the draft must have the same organisation, `DRAFT` status and the requested `concurrencyToken`, and the agent capacity must match `createdBy.actingAs`; any mismatch returns `409`.
4. The declaration must use `optionVersion` `v1` and contain exactly one accepted `IMPORT_NOTIFICATION_DECLARATION` statement, otherwise `400`.
5. The service builds the proposed canonical record (declaration, `SUBMITTED` lifecycle status, incremented version, `submittedAt` and `updatedAt` from the application clock) and validates it against the submitted schema. Failures return `422`.
6. A `findAndModify` guarded by ID, organisation, `DRAFT` status and the current `concurrencyToken` writes the declaration, any supplied contact (`notification.agent` and `notification.responsibleParty` for an agent, otherwise `notification.importer`) and initializes `inspectionStatus` to `IN_PROGRESS`. If it matches nothing, the service rereads the record and returns it when it now matches the retry; otherwise it returns `409`.

## JSON schema resources

The [aggregate schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-aggregate.schema.json) describes canonical notification JSON. Draft writes accept the smaller payload described in [Request validation](api.md#request-validation). Submission validates the proposed canonical record, not the raw MongoDB document, against the [submitted schema](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/schemas/fis-notification-submitted.schema.json), which includes the aggregate rules.
