package uk.gov.defra.trade.imports.fish.be.service;

import com.mongodb.ClientSessionOptions;
import com.mongodb.MongoException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.bson.Document;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.AggregationUpdate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CreateDocumentSetRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationDocumentsResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationDocumentsResponse.AttachedDocument;
import uk.gov.defra.trade.imports.fish.be.controller.dto.RegisterUploadRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.UploadedFileFields;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentSet;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentType;
import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadSession;
import uk.gov.defra.trade.imports.fish.be.domain.UploadedFile;
import uk.gov.defra.trade.imports.fish.be.domain.repository.DocumentSetRepository;
import uk.gov.defra.trade.imports.fish.be.domain.repository.UploadSessionRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@Service
@RequiredArgsConstructor
public class DocumentService {
    private static final String DOCUMENTS_PATH = "notification.documents";
    private static final String ORGANISATION_ID_FIELD = "organisationId";
    private static final String REFERENCE_FIELD = "reference";
    private static final String CONCURRENCY_TOKEN_FIELD = "concurrencyToken";
    private static final TransactionOptions DOCUMENT_SET_TRANSACTION = TransactionOptions.builder()
        .readConcern(ReadConcern.SNAPSHOT)
        .readPreference(ReadPreference.primary())
        .writeConcern(WriteConcern.MAJORITY)
        .build();

    private final UploadSessionRepository uploadSessions;
    private final DocumentSetRepository documentSets;
    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    public NotificationDocumentsResponse getDocuments(UUID notificationId, String organisationId) {
        var notification = findOwnedNotification(notificationId, organisationId);
        var references = notification.getNotification().documents();
        if (references == null || references.isEmpty()) {
            return new NotificationDocumentsResponse(List.of());
        }

        var attachedIds = references.stream().map(DocumentRef::documentId).collect(Collectors.toSet());
        var metadataById = documentSets.findAllByNotificationReferenceNumber(notification.getReference()).stream()
            .flatMap(set -> set.files().stream()
                .filter(file -> file.fileStatus() == FileStatus.COMPLETE && file.deletedAt() == null
                    && attachedIds.contains(file.fileId()))
                .map(file -> new AttachedDocument(file.fileId(), set.uploadId(), file.filename(), file.uploadStartedAt())))
            .collect(Collectors.toMap(AttachedDocument::fileId, Function.identity()));

        return new NotificationDocumentsResponse(references.stream()
            .map(ref -> metadataById.get(ref.documentId())).filter(Objects::nonNull).toList());
    }

    public void register(UUID notificationId, RegisterUploadRequest request) {
        var notification = findOwnedNotification(notificationId, request.organisationId());
        var uploadId = normaliseUuid(request.uploadId());
        if (documentSets.existsByUploadId(uploadId)) {
            throw new ConflictException("A document set already exists for the uploadId");
        }
        try {
            uploadSessions.insert(new UploadSession(uploadId, notification.getId(), clock.instant()));
        } catch (DuplicateKeyException _) {
            throw new ConflictException("An upload session already exists for the uploadId");
        }
    }

    public boolean createDocumentSet(String requestedUploadId, CreateDocumentSetRequest request) {
        var uploadId = normaliseUuid(requestedUploadId);
        var files = request.files().stream().map(UploadedFileFields::toDomain).toList();
        var existing = documentSets.findByUploadId(uploadId);
        if (existing.isPresent()) {
            return replay(mongoTemplate, existing.get(), request, files);
        }

        var session = uploadSessions.findById(uploadId).orElse(null);
        var createdAt = clock.instant();
        if (session == null || session.notificationId() == null || !session.isActiveAt(createdAt)) {
            // A concurrent create may have committed before the session expired or was removed.
            var concurrent = documentSets.findByUploadId(uploadId);
            if (concurrent.isPresent()) {
                return replay(mongoTemplate, concurrent.get(), request, files);
            }
            throw new NotFoundException("No active upload session for uploadId: " + uploadId);
        }
        try (var clientSession = mongoTemplate.getMongoDatabaseFactory().getSession(ClientSessionOptions.builder().build())) {
            var operations = mongoTemplate.withSession(clientSession);
            return clientSession.withTransaction(
                () -> insertAndAttach(operations, session, createdAt, request, files), DOCUMENT_SET_TRANSACTION);
        } catch (DuplicateKeyException exception) {
            var concurrent = documentSets.findByUploadId(uploadId).orElseThrow(() -> exception);
            return replay(mongoTemplate, concurrent, request, files);
        }
    }

    private boolean insertAndAttach(MongoOperations operations, UploadSession session, Instant createdAt,
        CreateDocumentSetRequest request, List<UploadedFile> files) {
        try {
            var existing = operations.findOne(primaryQuery(Criteria.where("uploadId").is(session.uploadId())),
                DocumentSet.class);
            if (existing != null) {
                return replay(operations, existing, request, files);
            }

            var draftQuery = primaryQuery(Criteria.where("_id").is(session.notificationId())
                .and(ORGANISATION_ID_FIELD).is(request.organisationId())
                .and("status").is(NotificationStatus.DRAFT));
            draftQuery.fields().include(REFERENCE_FIELD);
            var notification = operations.findOne(draftQuery, NotificationAggregate.class);
            if (notification == null) {
                if (!operations.exists(primaryQuery(Criteria.where("_id").is(session.notificationId())),
                    NotificationAggregate.class)) {
                    throw new NotFoundException("Notification not found with id: " + session.notificationId());
                }
                throw new ConflictException("Only a draft belonging to the same organisation can be updated");
            }

            var savedFiles = files.stream()
                .map(file -> Boolean.TRUE.equals(file.removed()) ? file.withDeletedAt(createdAt) : file).toList();
            operations.insert(new DocumentSet(null, session.uploadId(), notification.getReference(),
                createdAt, request.uploadStatus(), savedFiles));
            appendDocuments(operations, draftQuery, savedFiles);
            return true;
        } catch (DataAccessException exception) {
            throw unwrapTransient(exception);
        }
    }

    public void removeFile(String requestedUploadId, String fileId, String organisationId) {
        var uploadId = normaliseUuid(requestedUploadId);
        var normalisedFileId = normaliseUuid(fileId);
        try (var clientSession = mongoTemplate.getMongoDatabaseFactory().getSession(ClientSessionOptions.builder().build())) {
            var operations = mongoTemplate.withSession(clientSession);
            clientSession.withTransaction(() -> {
                detachFile(operations, uploadId, normalisedFileId, organisationId);
                return null;
            }, DOCUMENT_SET_TRANSACTION);
        }
    }

    private void detachFile(MongoOperations operations, String uploadId, String fileId, String organisationId) {
        try {
            var set = operations.findOne(primaryQuery(Criteria.where("uploadId").is(uploadId)), DocumentSet.class);
            if (set == null) {
                throw new NotFoundException("No document set for uploadId: " + uploadId);
            }
            var file = set.files().stream().filter(candidate -> fileId.equals(candidate.fileId())).findFirst()
                .orElseThrow(() -> new NotFoundException("No file " + fileId + " in document set " + uploadId));

            var reference = set.notificationReferenceNumber();
            var draftCriteria = Criteria.where(REFERENCE_FIELD).is(reference)
                .and(ORGANISATION_ID_FIELD).is(organisationId).and("status").is(NotificationStatus.DRAFT);
            if (!operations.exists(primaryQuery(draftCriteria), NotificationAggregate.class)) {
                throw draftUnavailable(operations, reference);
            }

            if (file.deletedAt() != null) {
                return;
            }

            var removed = operations.updateFirst(
                primaryQuery(Criteria.where("_id").is(set.id())
                    .and("files").elemMatch(Criteria.where("fileId").is(fileId).and("deletedAt").isNull())),
                new Update().set("files.$.deletedAt", clock.instant()), DocumentSet.class);
            if (removed.getModifiedCount() != 1) {
                throw new NotFoundException("No file " + fileId + " in document set " + uploadId);
            }
            if (file.fileStatus() == FileStatus.COMPLETE) {
                var detached = operations.updateFirst(primaryQuery(draftCriteria),
                    new Update().pull(DOCUMENTS_PATH, new Document("documentId", fileId))
                        .inc(CONCURRENCY_TOKEN_FIELD, 1).currentDate("updatedAt"),
                    NotificationAggregate.class);
                if (detached.getMatchedCount() != 1) {
                    throw new ConflictException("Only a draft belonging to the same organisation can be updated");
                }
            }
        } catch (DataAccessException exception) {
            throw unwrapTransient(exception);
        }
    }

    private RuntimeException draftUnavailable(MongoOperations operations, String reference) {
        var query = primaryQuery(Criteria.where(REFERENCE_FIELD).is(reference));
        query.fields().include(ORGANISATION_ID_FIELD);
        var notification = operations.findOne(query, NotificationAggregate.class);
        if (notification == null) {
            return new NotFoundException("Notification not found with reference: " + reference);
        }
        return new ConflictException("Only a draft belonging to the same organisation can be updated");
    }

    // The driver retries labelled transaction failures, which Spring wraps during CRUD operations.
    private static RuntimeException unwrapTransient(DataAccessException exception) {
        if (exception.getCause() instanceof MongoException cause
            && cause.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) {
            return cause;
        }
        return exception;
    }

    private void appendDocuments(MongoOperations operations, Query draftQuery, List<UploadedFile> files) {
        var documentIds = files.stream()
            .filter(file -> file.fileStatus() == FileStatus.COMPLETE && file.deletedAt() == null)
            .map(UploadedFile::fileId).toList();
        if (documentIds.isEmpty()) {
            return;
        }

        var documents = documentIds.stream()
            .map(id -> new Document("documentId", id).append("documentType", DocumentType.CATCH_CERTIFICATE.name()))
            .toList();
        var append = AggregationUpdate.from(List.of(context -> new Document("$set",
            new Document(DOCUMENTS_PATH, new Document("$concatArrays", List.of(
                new Document("$ifNull", List.of("$" + DOCUMENTS_PATH, List.of())),
                new Document("$literal", documents))))
                .append(CONCURRENCY_TOKEN_FIELD, new Document("$add", List.of(
                    new Document("$ifNull", List.of("$" + CONCURRENCY_TOKEN_FIELD, 0)), 1)))
                .append("updatedAt", "$$NOW"))));

        draftQuery.addCriteria(Criteria.where(DOCUMENTS_PATH + ".documentId").nin(documentIds));
        var result = operations.updateFirst(draftQuery, append, NotificationAggregate.class);
        if (result.getMatchedCount() != 1) {
            throw new ConflictException("A document ID is already attached to the notification");
        }
    }

    private boolean replay(MongoOperations operations, DocumentSet existing, CreateDocumentSetRequest request,
        List<UploadedFile> files) {
        var reference = existing.notificationReferenceNumber();
        var query = primaryQuery(Criteria.where(REFERENCE_FIELD).is(reference));
        query.fields().include(ORGANISATION_ID_FIELD);
        var notification = operations.findOne(query, NotificationAggregate.class);
        if (notification == null) {
            throw new NotFoundException("Notification not found with reference: " + reference);
        }
        if (!request.organisationId().equals(notification.getOrganisationId())) {
            throw new ConflictException("Notification belongs to another organisation");
        }
        var storedFiles = existing.files().stream().map(file -> file.withDeletedAt(null)).toList();
        if (existing.uploadStatus() != request.uploadStatus() || !storedFiles.equals(files)) {
            throw new ConflictException("Upload already has a document set with different results");
        }
        return false;
    }

    private static String normaliseUuid(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private static Query primaryQuery(Criteria criteria) {
        return Query.query(criteria).withReadPreference(ReadPreference.primary());
    }

    private NotificationAggregate findOwnedNotification(UUID notificationId, String organisationId) {
        var notification = mongoTemplate.findOne(NotificationService.primaryById(notificationId), NotificationAggregate.class);
        if (notification == null) {
            throw new NotFoundException("Notification not found with id: " + notificationId);
        }
        if (!notification.getOrganisationId().equals(organisationId)) {
            throw new ConflictException("Notification belongs to another organisation");
        }
        return notification;
    }
}
