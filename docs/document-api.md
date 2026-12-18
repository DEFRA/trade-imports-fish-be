# Supporting documents API

Use these routes to associate a CDP Uploader session with an [existing notification](api.md#create-or-replay-a-draft), record its final results, list attached files or remove a file. The [controller](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/DocumentController.java) accepts metadata, not file bytes. The backend does not initiate uploads, verify scan results or check S3 objects.

Every route requires a non-blank `organisationId`, in the JSON body for POST and the query string for GET and DELETE. This is an ownership assertion, not authentication. A mismatch returns `409`; a missing notification returns `404`. Invalid bodies, invalid notification or upload UUIDs and missing or blank organisation IDs return `400`. See [Error Handling](error-handling.md) for response bodies.

## Register an upload session

After obtaining an upload ID from CDP Uploader, register it with `POST /notifications/{id}/document-uploads`:

```http
POST /notifications/550e8400-e29b-41d4-a716-446655440000/document-uploads
Content-Type: application/json

{"organisationId":"importer-123","uploadId":"30be473a-9fc7-4b42-9873-aeb26c33b1a2"}
```

The [upload ID](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/RegisterUploadRequest.java) must be a UUID string in `8-4-4-4-12` hexadecimal form. It is case-insensitive: the backend lowercases it before storing or matching it, so two spellings that differ only by case refer to the same upload, and GET returns it in lowercase. The `{uploadId}` path variable on the POST and DELETE document-set routes is bound as [`UuidText`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/UuidText.java), which accepts only the same format in either case; the service lowercases it. The `{id}` and `{notificationId}` notification path variables must also match, and are lowercased when bound. Shortened forms such as `1-1-1-1-1` are rejected with `400` (see [`StrictUuidEditor`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/configuration/StrictUuidEditor.java)).

Registration returns `201 Created` with no body or `Location` header. It does not create a document set. A notification can have several sessions, but registering the exact ID already used by a session or a saved document set returns `409`, even for the same notification. A saved set still blocks registration after its upload session has been cleaned up.

## Record final upload results

Send `POST /document-uploads/{uploadId}/document-sets` once the upload is `ready`. The example records two files with the same name. Only the second will be attached.

```http
POST /document-uploads/30be473a-9fc7-4b42-9873-aeb26c33b1a2/document-sets
Content-Type: application/json

{
  "organisationId": "importer-123",
  "uploadStatus": "ready",
  "files": [
    {
      "fileId": "9fcaabe5-77ec-44db-8356-3a6e8dc51b13",
      "filename": "cert.pdf",
      "fileStatus": "complete",
      "removed": true,
      "uploadStartedAt": "2026-12-11T10:09:00Z",
      "s3Bucket": "trade-imports-fish-documents",
      "s3Key": "scanned/30be473a-9fc7-4b42-9873-aeb26c33b1a2/a"
    },
    {
      "fileId": "5ab132be-5f7f-41fc-93c4-123020d57b60",
      "filename": "cert.pdf",
      "fileStatus": "complete",
      "uploadStartedAt": "2026-12-11T10:10:00Z",
      "s3Bucket": "trade-imports-fish-documents",
      "s3Key": "scanned/30be473a-9fc7-4b42-9873-aeb26c33b1a2/b"
    }
  ]
}
```

The [request](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/CreateDocumentSetRequest.java) accepts only `organisationId`, `uploadStatus` and a non-empty `files` array. All three are required. [File validation](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/ValidDocumentSet.java) applies even to files marked as removed.

|                                           File fields                                           |                                                                    Rules                                                                    |
|-------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------|
| `fileId`                                                                                        | Required UUID string in `8-4-4-4-12` form. IDs are lowercased and must be unique within the set.                                            |
| `fileStatus`                                                                                    | Required: `complete` or `rejected`. Pending results are not accepted.                                                                       |
| `s3Bucket`, `s3Key`                                                                             | Both must be non-blank strings for complete files. Omit both for rejected files.                                                            |
| `filename`, `contentType`, `detectedContentType`, `checksumSha256`, `errorCode`, `errorMessage` | Optional strings. Rejection details are retained in the set. Unknown fields such as `hasError` and `errorParams` are rejected.              |
| `contentLength`                                                                                 | Optional non-negative JSON integer.                                                                                                         |
| `removed`                                                                                       | Optional JSON boolean. Set `true` if removed before the first save. The service records its own deletion time and does not attach the file. |
| `uploadStartedAt`                                                                               | Optional ISO 8601 timestamp with a UTC offset of zero. Explicit `null`, a missing offset or a non-zero offset returns `400`.                |

The caller supplies the upload start time, not the scan completion time. If a client without JavaScript uses the first uploader redirect as an approximation, that time includes the transfer. The backend does not infer the time. It [normalises the instant to UTC text](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/UploadedFileFields.java) without truncating fractional seconds.

First creation requires a registration less than 24 hours old (`404` if missing or expired) and an owned `DRAFT` (`409` otherwise). It returns `201 Created`. Complete, non-deleted files are appended to `notification.documents` in request order as `documentId` and `documentType: CATCH_CERTIFICATE`. The same update refreshes `updatedAt` and increments the draft's `concurrencyToken`, so a [submission](notification-api.md#submission-fisb-67) using the previously reviewed token returns `409`. Rejected and removed files remain in the set only. A set with no attachments leaves the notification, its `updatedAt` and its `concurrencyToken` unchanged. An already attached ID causes `409` and rolls back the whole save. See [document persistence](services.md#document-persistence) for transaction requirements.

### Retry after an uncertain result

Repeat the original POST with the same upload ID, status and ordered file results. A matching set returns `200 OK` without changing timestamps or restoring deleted attachments. Neither `201` nor `200` includes a body or `Location` header.

The service checks an existing set before looking for a session. A replay still requires the notification and matching owner, but not a live session or draft status. It compares the original file metadata, including `removed` and the upload start instant, ignoring only the server's `deletedAt`. Other optional fields treat omission and `null` alike. Changing an omitted `removed` to `false`, changing the instant or reordering files returns `409`.

If the user removes a file while the save outcome is unknown, **retry the unchanged request first**. After `200` or `201`, use DELETE rather than changing `removed` on the retry.

## Read attached supporting documents

`GET /notifications/{notificationId}/documents?organisationId=...` returns `200 OK` with metadata for the current attachments:

```http
GET /notifications/550e8400-e29b-41d4-a716-446655440000/documents?organisationId=importer-123
```

```json
{
  "documents": [
    {
      "fileId": "5ab132be-5f7f-41fc-93c4-123020d57b60",
      "uploadId": "30be473a-9fc7-4b42-9873-aeb26c33b1a2",
      "filename": "cert.pdf",
      "uploadStartedAt": "2026-12-11T10:10:00Z"
    }
  ]
}
```

The service matches notification references to complete, non-deleted files in saved sets, in attachment order. It skips unmatched references and returns `{"documents":[]}` if none match. No live upload session is needed. The [response](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/dto/NotificationDocumentsResponse.java) always includes all four keys, using `null` for missing filenames or start times. It excludes S3 locations, checksums, content types and scan errors.

GET returns the stored `uploadId` unchanged. Previously saved non-UUID upload IDs can still appear in the response, but are no longer accepted in POST or DELETE requests.

## Remove a file from a document set

Use `DELETE /document-uploads/{uploadId}/document-sets/files/{fileId}?organisationId=...` with the file UUID, not the filename. The service lowercases the file ID in the path before matching, so it is case-insensitive; GET still returns it in lowercase. The controller does not validate the file ID's format, so a malformed value matches no file and returns `404`.

```http
DELETE /document-uploads/30be473a-9fc7-4b42-9873-aeb26c33b1a2/document-sets/files/5ab132be-5f7f-41fc-93c4-123020d57b60?organisationId=importer-123
```

An unknown set or file returns `404`. The notification must still be an owned draft, including for a repeat deletion. Success returns `204 No Content`.

The service sets `deletedAt` and keeps the file metadata and scan result for audit. For a complete file it also removes the matching reference, refreshes the notification's `updatedAt` and increments its `concurrencyToken`. Removing a rejected file changes only the set. A repeat deletion makes no changes. The backend does not delete the S3 object.

[DocumentIT](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/java/uk/gov/defra/trade/imports/fish/be/integration/DocumentIT.java) exercises session expiry, concurrent saves, replay, metadata retrieval and deletion against MongoDB.
