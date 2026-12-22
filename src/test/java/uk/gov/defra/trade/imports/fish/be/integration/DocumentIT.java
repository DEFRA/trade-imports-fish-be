package uk.gov.defra.trade.imports.fish.be.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mongodb.client.ClientSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.UploadSession;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;

class DocumentIT extends IntegrationBase {
    private static final String COMPLETE_FILE_ID = "5ab132be-5f7f-41fc-93c4-123020d57b60";
    private static final String SECOND_FILE_ID = "0ddce525-5cc1-4f69-be5a-8d9ada2c5bd4";
    private static final String COMPLETE_FILE = """
        {"fileId":"%s","fileStatus":"complete",
         "s3Bucket":"uploads","s3Key":"scanned/file"}
        """.formatted(COMPLETE_FILE_ID);
    private static final String REMOVED_FILE = """
        {"fileId":"%s","filename":"cert.pdf","fileStatus":"complete","removed":true,
         "s3Bucket":"uploads","s3Key":"scanned/a"}
        """.formatted(COMPLETE_FILE_ID);
    private static final String REJECTED_FILE = """
        {"fileId":"9020ed91-f6f6-4f0f-8132-f24afb751aeb","fileStatus":"rejected"}
        """;
    private static final String COMPLETE_SET = documentSetBody(COMPLETE_FILE);
    private static volatile InstantSource timeSource = InstantSource.system();

    @Autowired private NotificationRepository repository;
    @MockitoSpyBean private MongoTemplate mongoTemplate;
    @TestBean(methodName = "documentTestClock", enforceOverride = true) private Clock clock;

    static Clock documentTestClock() {
        return ((InstantSource) () -> timeSource.instant()).withZone(ZoneOffset.UTC);
    }

    @AfterEach
    void resetTimeSource() {
        timeSource = InstantSource.system();
    }

    @Test
    void registersAnUploadSessionForAnOwnedNotification() throws Exception {
        String id = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(id);
        Instant before = Instant.now().minusSeconds(1);

        mockMvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","uploadId":"%s"}
                    """.formatted(uploadId)))
            .andExpect(status().isCreated())
            .andExpect(header().doesNotExist("Location"))
            .andExpect(content().string(""));

        var stored = mongoTemplate.getCollection("document_upload_sessions")
            .find(new Document("_id", uploadId)).first();
        assertThat(stored).containsEntry("notificationId", id)
            .doesNotContainKeys("uploadId", "correlationId", "notificationReferenceNumber");
        assertThat(stored.getDate("created")).isAfter(Date.from(before))
            .isBefore(Date.from(Instant.now().plusSeconds(1)));
    }

    @Test
    void registrationRequiresAnExistingNotificationOwnedByTheOrganisation() throws Exception {
        String id = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String body = """
            {"organisationId":"other","uploadId":"%s"}
            """.formatted(uploadId);
        mockMvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNotFound());
        create(id);
        mockMvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict());
        assertThat(mongoTemplate.getCollection("document_upload_sessions")
            .countDocuments(new Document("_id", uploadId))).isZero();
    }

    @Test
    void registrationRejectsDuplicateUploadIdsAcrossDraftsAndAllowsMultipleSessions() throws Exception {
        String id = UUID.randomUUID().toString();
        String otherId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(id);
        create(otherId);
        registerUpload(id, uploadId, 201);
        registerUpload(otherId, uploadId, 409);
        registerUpload(id, UUID.randomUUID().toString(), 201);
        var stored = mongoTemplate.getCollection("document_upload_sessions")
            .find(new Document("_id", uploadId)).first();
        assertThat(stored).containsEntry("notificationId", id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"upload-123", "1-1-1-1-1", "507f1f77bcf86cd799439011"})
    void rejectsNonUuidUploadIdsOnAllWriteRoutes(String uploadId) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        create(notificationId);

        assertAll(
            () -> registerUpload(notificationId, uploadId, 400),
            () -> postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isBadRequest()),
            () -> removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isBadRequest()));
    }

    @Test
    void matchesUploadUuidsCaseInsensitivelyAndStoresThemInLowercase() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String otherNotificationId = UUID.randomUUID().toString();
        String uploadId = "30BE473A-9FC7-4B42-9873-AEB26C33B1A2";
        String lowercaseUploadId = uploadId.toLowerCase(Locale.ROOT);
        String mixedCaseUploadId = "30be473a-9FC7-4b42-9873-aeb26c33B1A2";
        create(notificationId);
        create(otherNotificationId);
        registerUpload(notificationId, uploadId, 201);
        registerUpload(otherNotificationId, lowercaseUploadId, 409);
        assertThat(mongoTemplate.getCollection("document_upload_sessions")
            .find(new Document("_id", lowercaseUploadId)).first()).containsEntry("notificationId", notificationId);

        postDocumentSet(lowercaseUploadId, COMPLETE_SET).andExpect(status().isCreated());
        postDocumentSet(mixedCaseUploadId, COMPLETE_SET).andExpect(status().isOk());
        getDocuments(notificationId, "represented-importer")
            .andExpect(jsonPath("$.documents[0].uploadId").value(lowercaseUploadId));

        removeFile(mixedCaseUploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNoContent());
        assertThat(deletedAt(lowercaseUploadId, COMPLETE_FILE_ID)).isNotNull();
    }

    @Test
    void sessionsHaveA24HourTtlIndex() {
        assertThat(mongoTemplate.indexOps(UploadSession.class).getIndexInfo())
            .anySatisfy(index -> {
                assertThat(index.getIndexFields()).singleElement()
                    .satisfies(field -> assertThat(field.getKey()).isEqualTo("created"));
                assertThat(index.getExpireAfter()).hasValueSatisfying(
                    expiry -> assertThat(expiry.toSeconds()).isEqualTo(86400));
            });
    }

    @Test
    void createsADocumentSetForTheNotificationLinkedToTheUploadSession() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        assertThat(mongoTemplate.getCollection("document_upload_sessions")
            .find(new Document("_id", uploadId)).first()).isNotNull();
        Instant before = Instant.now().minusSeconds(1);

        postDocumentSet(uploadId, COMPLETE_SET)
            .andExpect(status().isCreated())
            .andExpect(content().string(""))
            .andExpect(header().doesNotExist("Location"));

        var stored = mongoTemplate.getCollection("document_sets")
            .find(new Document("uploadId", uploadId)).first();
        assertThat(stored).containsEntry("notificationReferenceNumber",
                repository.findById(notificationId).orElseThrow().getReference())
            .doesNotContainKey("notificationId")
            .doesNotContainKey("organisationId");
        assertThat(stored.getObjectId("_id")).isNotNull();
        assertThat(stored.getDate("createdAt")).isBetween(Date.from(before), new Date());
        mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.documents.length()").value(1))
            .andExpect(jsonPath("$.notification.documents[0].documentId").value(COMPLETE_FILE_ID))
            .andExpect(jsonPath("$.notification.documents[0].documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.notification.documents[0].documentReference").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.notification.documents[0].reviewStatus").doesNotHaveJsonPath());
    }

    @Test
    void recordsAFileRemovedDuringUploadWithoutAttachingItOrRemovingItsNamesake() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        var savedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        timeSource = () -> savedAt;

        postDocumentSet(uploadId, documentSetBody(REMOVED_FILE, """
            {"fileId":"%s","filename":"cert.pdf","fileStatus":"complete",
             "s3Bucket":"uploads","s3Key":"scanned/b"}
            """.formatted(SECOND_FILE_ID)))
            .andExpect(status().isCreated())
            .andExpect(content().string(""));

        mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.documents.length()").value(1))
            .andExpect(jsonPath("$.notification.documents[0].documentId").value(SECOND_FILE_ID));
        assertThat(deletedAt(uploadId, COMPLETE_FILE_ID)).isEqualTo(Date.from(savedAt));
        assertThat(deletedAt(uploadId, SECOND_FILE_ID)).isNull();
    }

    @Test
    void replaysAnAllRemovedSetWithoutAttachingFilesOrChangingTheirDeletionTime() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        var before = mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var savedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        timeSource = () -> savedAt;
        var body = documentSetBody(REMOVED_FILE);
        postDocumentSet(uploadId, body).andExpect(status().isCreated());

        timeSource = () -> savedAt.plusSeconds(5);
        postDocumentSet(uploadId, body).andExpect(status().isOk()).andExpect(content().string(""));
        postDocumentSet(uploadId, body.replace("\"removed\":true,", "")).andExpect(status().isConflict());
        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNoContent());

        assertThat(deletedAt(uploadId, COMPLETE_FILE_ID)).isEqualTo(Date.from(savedAt));
        mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk()).andExpect(content().json(before));
    }

    @Test
    void treatsTheOriginalUploadStartTimeAsPartOfTheReplayPayload() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        var body = documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
            "\"uploadStartedAt\":\"2026-12-11T10:10:00.123456789Z\",\"s3Key\":"));

        postDocumentSet(uploadId, body).andExpect(status().isCreated()).andExpect(content().string(""));
        postDocumentSet(uploadId, body).andExpect(status().isOk()).andExpect(content().string(""));
        postDocumentSet(uploadId, body.replace(".123456789Z", ".123456788Z")).andExpect(status().isConflict());
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isConflict());
    }

    @Test
    void restoresOnlyAttachedDocumentMetadataForTheOwningOrganisation() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        String removedAfterUpload = "1ddce525-5cc1-4f69-be5a-8d9ada2c5bd4";
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, documentSetBody(REMOVED_FILE, """
            {"fileId":"%s","filename":"cert.pdf","fileStatus":"complete",
             "uploadStartedAt":"2026-12-11T10:10:00Z","detectedContentType":"application/pdf",
             "checksumSha256":"checksum","s3Bucket":"uploads","s3Key":"scanned/b"}
            """.formatted(SECOND_FILE_ID), COMPLETE_FILE.replace(COMPLETE_FILE_ID, removedAfterUpload), REJECTED_FILE))
            .andExpect(status().isCreated());
        removeFile(uploadId, removedAfterUpload, "represented-importer").andExpect(status().isNoContent());

        getDocuments(notificationId, "represented-importer")
            .andExpect(status().isOk())
            .andExpect(content().json("""
                {"documents":[{"fileId":"%s","uploadId":"%s","filename":"cert.pdf",
                 "uploadStartedAt":"2026-12-11T10:10:00Z"}]}
                """.formatted(SECOND_FILE_ID, uploadId), JsonCompareMode.STRICT));
        getDocuments(notificationId, "other")
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/conflict"))
            .andExpect(jsonPath("$.documents").doesNotHaveJsonPath());
        getDocuments(UUID.randomUUID().toString(), "represented-importer").andExpect(status().isNotFound());
        getDocuments(notificationId, " ")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/validation-error"))
            .andExpect(jsonPath("$.detail").value("Check the request body, identifiers and required headers"));
        mockMvc.perform(get("/notifications/{id}/documents", notificationId))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/validation-error"))
            .andExpect(jsonPath("$.detail").value("Check the request body, identifiers and required headers"));
    }

    @Test
    void restoresLegacyFilesWithExplicitNullMetadataAlongsideNewUploads() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String legacyUploadId = UUID.randomUUID().toString();
        String newUploadId = UUID.randomUUID().toString();
        create(notificationId);
        getDocuments(notificationId, "represented-importer")
            .andExpect(status().isOk())
            .andExpect(content().json("{\"documents\":[]}", JsonCompareMode.STRICT));
        registerUpload(notificationId, legacyUploadId, 201);
        postDocumentSet(legacyUploadId, COMPLETE_SET).andExpect(status().isCreated());
        registerUpload(notificationId, newUploadId, 201);
        postDocumentSet(newUploadId, documentSetBody("""
            {"fileId":"%s","filename":"new.pdf","fileStatus":"complete",
             "uploadStartedAt":"2026-12-11T10:11:00.123456789Z","s3Bucket":"uploads","s3Key":"scanned/new"}
            """.formatted(SECOND_FILE_ID))).andExpect(status().isCreated());
        postDocumentSet(legacyUploadId, COMPLETE_SET).andExpect(status().isOk());

        getDocuments(notificationId, "represented-importer")
            .andExpect(status().isOk())
            .andExpect(content().json("""
                {"documents":[
                 {"fileId":"%s","uploadId":"%s","filename":null,"uploadStartedAt":null},
                 {"fileId":"%s","uploadId":"%s","filename":"new.pdf",
                  "uploadStartedAt":"2026-12-11T10:11:00.123456789Z"}
                ]}
                """.formatted(COMPLETE_FILE_ID, legacyUploadId, SECOND_FILE_ID, newUploadId), JsonCompareMode.STRICT));
    }

    @Test
    void listsOnlyFilesWithBothAnAttachmentAndStoredMetadata() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, COMPLETE_FILE.replace(COMPLETE_FILE_ID, SECOND_FILE_ID)))
            .andExpect(status().isCreated());

        var unmatched = new Document("documentId", UUID.randomUUID().toString())
            .append("documentType", "CATCH_CERTIFICATE");
        var matched = new Document("documentId", SECOND_FILE_ID).append("documentType", "CATCH_CERTIFICATE");
        mongoTemplate.getCollection("notifications").updateOne(new Document("_id", notificationId),
            new Document("$set", new Document("notification.documents", List.of(unmatched, matched))));

        getDocuments(notificationId, "represented-importer")
            .andExpect(status().isOk())
            .andExpect(content().json("""
                {"documents":[{"fileId":"%s","uploadId":"%s","filename":null,"uploadStartedAt":null}]}
                """.formatted(SECOND_FILE_ID, uploadId), JsonCompareMode.STRICT));
    }

    @Test
    void appendsOnlyCompleteFilesInOrderAndPreservesExistingDocuments() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        timeSource = () -> Instant.now().minusSeconds(10);
        create(notificationId);
        var draft = repository.findById(notificationId).orElseThrow();
        var existing = new Document("documentId", "existing")
            .append("documentType", "ADDITIONAL")
            .append("documentReference", "certificate-1")
            .append("reviewStatus", "COMPLETE");
        mongoTemplate.getCollection("notifications").updateOne(new Document("_id", notificationId),
            new Document("$set", new Document("notification.documents", List.of(existing))));
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE,
            COMPLETE_FILE.replace(COMPLETE_FILE_ID, SECOND_FILE_ID))).andExpect(status().isCreated());

        mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.documents.length()").value(3))
            .andExpect(jsonPath("$.notification.documents[0]").value(existing))
            .andExpect(jsonPath("$.notification.documents[1].documentId").value(COMPLETE_FILE_ID))
            .andExpect(jsonPath("$.notification.documents[2].documentId").value(SECOND_FILE_ID));
        var updated = repository.findById(notificationId).orElseThrow();
        assertThat(updated.getUpdatedAt()).isAfter(draft.getUpdatedAt());
        assertThat(updated.getCreatedAt()).isEqualTo(draft.getCreatedAt());
    }

    @Test
    void savesAnAllRejectedSetWithoutChangingTheNotification() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        var draft = repository.findById(notificationId).orElseThrow();
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, documentSetBody(REJECTED_FILE)).andExpect(status().isCreated());

        assertThat(repository.findById(notificationId)).hasValue(draft);
        assertThat(mongoTemplate.getCollection("document_sets")
            .countDocuments(new Document("uploadId", uploadId))).isEqualTo(1);
    }

    @Test
    void rollsBackTheNewSetIfAnyCompleteFileIsAlreadyAttached() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String originalUploadId = UUID.randomUUID().toString();
        String duplicateUploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, originalUploadId, 201);
        registerUpload(notificationId, duplicateUploadId, 201);
        postDocumentSet(originalUploadId, COMPLETE_SET).andExpect(status().isCreated());
        var before = repository.findById(notificationId).orElseThrow();

        postDocumentSet(duplicateUploadId, documentSetBody(
            COMPLETE_FILE.replace(COMPLETE_FILE_ID, SECOND_FILE_ID),
            COMPLETE_FILE.replace(COMPLETE_FILE_ID, COMPLETE_FILE_ID.toUpperCase(Locale.ROOT))))
            .andExpect(status().isConflict());
        postDocumentSet(originalUploadId, COMPLETE_SET).andExpect(status().isOk());

        assertThat(repository.findById(notificationId)).hasValue(before);
        assertThat(mongoTemplate.getCollection("document_sets")
            .countDocuments(new Document("uploadId", duplicateUploadId))).isZero();
    }

    @Test
    void rejectsNewSavesForNonDraftsButReplaysAnExistingSetWithoutBackfilling() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String priorUploadId = UUID.randomUUID().toString();
        String newUploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, priorUploadId, 201);
        registerUpload(notificationId, newUploadId, 201);
        postDocumentSet(priorUploadId, COMPLETE_SET).andExpect(status().isCreated());
        var notifications = mongoTemplate.getCollection("notifications");
        var byId = new Document("_id", notificationId);
        notifications.updateOne(byId, new Document("$set", new Document("status", "SUBMITTED"))
            .append("$unset", new Document("notification.documents", "")));
        var before = notifications.find(byId).first();

        postDocumentSet(newUploadId, COMPLETE_SET).andExpect(status().isConflict());
        postDocumentSet(priorUploadId, COMPLETE_SET).andExpect(status().isOk());

        assertThat(notifications.find(byId).first()).isEqualTo(before);
        assertThat(mongoTemplate.getCollection("document_sets")
            .countDocuments(new Document("uploadId", newUploadId))).isZero();
    }

    @Test
    void replaysOnlyTheSamePayloadForTheNotificationOwnerAfterSessionDeletion() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        create(notificationId);
        String uploadId = UUID.randomUUID().toString();
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        mongoTemplate.getCollection("document_upload_sessions").deleteOne(new Document("_id", uploadId));

        postDocumentSet(uploadId, COMPLETE_SET)
            .andExpect(status().isOk())
            .andExpect(content().string(""))
            .andExpect(header().doesNotExist("Location"));
        postDocumentSet(uploadId, COMPLETE_SET.replace("scanned/file", "scanned/other"))
            .andExpect(status().isConflict());
        postDocumentSet(uploadId, COMPLETE_SET.replace("represented-importer", "other"))
            .andExpect(status().isConflict());
        assertInvalidOrganisationIds(uploadId);
        repository.deleteById(notificationId);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isNotFound());
    }

    @Test
    void rejectsRegistrationOfAnUploadWithASavedSetAfterSessionCleanup() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String otherId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        create(otherId);
        var otherBefore = mockMvc.perform(get("/notifications/{id}", otherId))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        var sessions = mongoTemplate.getCollection("document_upload_sessions");
        var byUploadId = new Document("_id", uploadId);
        assertThat(sessions.deleteOne(byUploadId).getDeletedCount()).isOne();

        registerUpload(otherId, uploadId, 409);
        assertThat(sessions.countDocuments(byUploadId)).isZero();
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isOk());
        mockMvc.perform(get("/notifications/{id}", otherId))
            .andExpect(status().isOk()).andExpect(content().json(otherBefore, JsonCompareMode.STRICT));
    }

    @Test
    void enforcesTheSessionLifetimeBeforeTtlCleanupButStillAllowsReplay() throws Exception {
        Instant registeredAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        timeSource = () -> registeredAt;
        String notificationId = UUID.randomUUID().toString();
        String expiringUploadId = UUID.randomUUID().toString();
        String replayedUploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, expiringUploadId, 201);
        registerUpload(notificationId, replayedUploadId, 201);
        Instant expiresAt = registeredAt.plus(Duration.ofHours(24));
        timeSource = () -> expiresAt.minusMillis(1);
        postDocumentSet(replayedUploadId, COMPLETE_SET).andExpect(status().isCreated());

        timeSource = () -> expiresAt;
        postDocumentSet(expiringUploadId, COMPLETE_SET).andExpect(status().isNotFound());
        postDocumentSet(replayedUploadId, COMPLETE_SET).andExpect(status().isOk());
    }

    @Test
    void firstCreationRequiresARegisteredSessionAndAnExistingOwnedNotification() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        create(notificationId);
        String uploadId = UUID.randomUUID().toString();
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isNotFound());
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET.replace("represented-importer", "other"))
            .andExpect(status().isConflict());
        repository.deleteById(notificationId);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentCreatesPersistOneSetAndResolveTheOtherRequest(boolean identical) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        var beforeInsert = new CyclicBarrier(2);
        timeSource = () -> {
            assertDoesNotThrow(() -> beforeInsert.await(5, TimeUnit.SECONDS));
            return Instant.now();
        };
        String otherBody = identical ? COMPLETE_SET : COMPLETE_SET.replace("scanned/file", "scanned/other");

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> postDocumentSet(uploadId, COMPLETE_SET).andReturn());
            var second = executor.submit(() -> postDocumentSet(uploadId, otherBody).andReturn());

            assertThat(new int[] {first.get(10, TimeUnit.SECONDS).getResponse().getStatus(),
                second.get(10, TimeUnit.SECONDS).getResponse().getStatus()})
                .containsExactlyInAnyOrder(201, identical ? 200 : 409);
        }
        assertThat(mongoTemplate.getCollection("document_sets")
            .countDocuments(new Document("uploadId", uploadId))).isEqualTo(1);
        assertThat(repository.findById(notificationId).orElseThrow().getNotification().documents()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentUploadsPreserveDistinctDocumentsAndRejectDuplicateIds(boolean sameFileId) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String firstUpload = UUID.randomUUID().toString();
        String secondUpload = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, firstUpload, 201);
        registerUpload(notificationId, secondUpload, 201);
        var beforeInsert = new CyclicBarrier(2);
        timeSource = () -> {
            assertDoesNotThrow(() -> beforeInsert.await(5, TimeUnit.SECONDS));
            return Instant.now();
        };
        var secondBody = sameFileId ? COMPLETE_SET : COMPLETE_SET.replace(COMPLETE_FILE_ID, SECOND_FILE_ID);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> postDocumentSet(firstUpload, COMPLETE_SET).andReturn());
            var second = executor.submit(() -> postDocumentSet(secondUpload, secondBody).andReturn());

            assertThat(new int[] {first.get(10, TimeUnit.SECONDS).getResponse().getStatus(),
                second.get(10, TimeUnit.SECONDS).getResponse().getStatus()})
                .containsExactlyInAnyOrder(201, sameFileId ? 409 : 201);
        }

        var documentIds = repository.findById(notificationId).orElseThrow().getNotification().documents().stream()
            .map(DocumentRef::documentId).toList();
        assertThat(documentIds).containsExactlyInAnyOrderElementsOf(sameFileId
            ? List.of(COMPLETE_FILE_ID) : List.of(COMPLETE_FILE_ID, SECOND_FILE_ID));
        assertThat(mongoTemplate.getCollection("document_sets").countDocuments(
            new Document("uploadId", new Document("$in", List.of(firstUpload, secondUpload)))))
            .isEqualTo(sameFileId ? 1 : 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retriesAnAppendWhenTheNotificationChangesAfterTheTransactionRead(boolean submitted) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        var notifications = mongoTemplate.getCollection("notifications");
        var byId = new Document("_id", notificationId);
        notifications.updateOne(byId, new Document("$set", new Document("notification.documents", null)));

        var readyToAppend = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var appendAttempts = new AtomicInteger();
        doAnswer(binding -> {
            var operations = spy((MongoTemplate) binding.callRealMethod());
            doAnswer(append -> {
                if (appendAttempts.incrementAndGet() == 1) {
                    readyToAppend.countDown();
                    assertThat(resume.await(5, TimeUnit.SECONDS)).isTrue();
                }
                return append.callRealMethod();
            }).when(operations).updateFirst(any(Query.class), any(UpdateDefinition.class),
                eq(NotificationAggregate.class));
            return operations;
        }).when(mongoTemplate).withSession(any(ClientSession.class));

        try (var executor = Executors.newSingleThreadExecutor()) {
            var upload = executor.submit(() -> postDocumentSet(uploadId, COMPLETE_SET).andReturn());
            try {
                assertThat(readyToAppend.await(5, TimeUnit.SECONDS)).isTrue();
                if (submitted) {
                    notifications.updateOne(byId, new Document("$set", new Document("status", "SUBMITTED")));
                } else {
                    mockMvc.perform(patch("/notifications/{id}", notificationId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                {"organisationId":"represented-importer",
                                 "notification":{"transport":{"mode":"ROAD_VEHICLE"}}}
                                """))
                        .andExpect(status().isOk());
                }
            } finally {
                resume.countDown();
            }
            assertThat(upload.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(submitted ? 409 : 201);
        }

        assertThat(mongoTemplate.getCollection("document_sets")
            .countDocuments(new Document("uploadId", uploadId))).isEqualTo(submitted ? 0 : 1);
        if (submitted) {
            var stored = notifications.find(byId).first();
            assertThat(stored).containsEntry("status", "SUBMITTED");
            assertThat(stored.get("notification", Document.class)).containsEntry("documents", null);
        } else {
            assertThat(appendAttempts.get()).isGreaterThan(1);
            mockMvc.perform(get("/notifications/{id}", notificationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification.transport.mode").value("ROAD_VEHICLE"))
                .andExpect(jsonPath("$.notification.documents.length()").value(1))
                .andExpect(jsonPath("$.notification.documents[0].documentId").value(COMPLETE_FILE_ID));
        }
    }

    @Test
    void replaysASetCommittedWhileTheOtherRequestWasCheckingSessionExpiry() throws Exception {
        var registeredAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        timeSource = () -> registeredAt;
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        var firstRequest = new AtomicBoolean(true);
        var checkingExpiry = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        timeSource = () -> {
            if (firstRequest.getAndSet(false)) {
                checkingExpiry.countDown();
                assertThat(assertDoesNotThrow(() -> resume.await(5, TimeUnit.SECONDS))).isTrue();
                return registeredAt.plus(Duration.ofHours(24));
            }
            return registeredAt;
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = executor.submit(() -> postDocumentSet(uploadId, COMPLETE_SET).andReturn());
            try {
                assertThat(checkingExpiry.await(5, TimeUnit.SECONDS)).isTrue();
                postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
                mongoTemplate.getCollection("document_upload_sessions").deleteOne(new Document("_id", uploadId));
            } finally {
                resume.countDown();
            }
            assertThat(waiting.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        }
    }

    @Test
    void replaysRejectedFilesWithEquivalentOptionalFieldsButNotWithChangesOrReordering() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        String rejected = """
            {"fileId":"9020ed91-f6f6-4f0f-8132-f24afb751aeb","fileStatus":"rejected",
             "filename":"upload.pdf","contentType":"application/pdf","contentLength":10,
             "detectedContentType":"text/plain","checksumSha256":"checksum"}
            """;

        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, rejected)).andExpect(status().isCreated());
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
            "\"filename\":null,\"contentLength\":null,\"s3Key\":"),
            rejected.replace("\"fileStatus\":\"rejected\",",
                "\"fileStatus\":\"rejected\",\"s3Bucket\":null,\"s3Key\":null,")))
            .andExpect(status().isOk());
        postDocumentSet(uploadId, documentSetBody(rejected, COMPLETE_FILE)).andExpect(status().isConflict());
    }

    @Test
    void storesRejectedFileErrorDetailsAndTreatsChangesAsConflicts() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        String rejected = REJECTED_FILE.replace("\"rejected\"",
            "\"rejected\",\"errorCode\":\"EMPTY\",\"errorMessage\":\"The file is empty\"");

        postDocumentSet(uploadId, documentSetBody(rejected)).andExpect(status().isCreated());

        var stored = mongoTemplate.getCollection("document_sets")
            .find(new Document("uploadId", uploadId)).first();
        assertThat(stored.getList("files", Document.class)).singleElement()
            .satisfies(file -> assertThat(file)
                .containsEntry("errorCode", "EMPTY")
                .containsEntry("errorMessage", "The file is empty"));
        postDocumentSet(uploadId, documentSetBody(rejected)).andExpect(status().isOk());
        postDocumentSet(uploadId, documentSetBody(rejected.replace("EMPTY", "FILE_INVALID_TYPE")))
            .andExpect(status().isConflict());
    }

    @Test
    void firstCreationRejectsInvalidOrganisationIds() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        assertInvalidOrganisationIds(uploadId);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidResults")
    void rejectsInvalidFinalResults(String reason, String body) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, body).andExpect(status().isBadRequest());
    }

    @Test
    void reportsBothRequiredFieldsWhenUploadResultsAreMissing() throws Exception {
        postDocumentSet(UUID.randomUUID().toString(), """
            {"organisationId":"represented-importer"}
            """)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors.uploadStatus").value("must not be null"))
            .andExpect(jsonPath("$.errors.files").value("must not be empty"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inconsistentUploadResults")
    void reportsWhichFieldMakesAnUploadResultInvalid(String field, String message, String body) throws Exception {
        postDocumentSet(UUID.randomUUID().toString(), body)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['" + field + "']").value(message));
    }

    private static Stream<Arguments> inconsistentUploadResults() {
        return Stream.of(
            Arguments.of("uploadStatus", "must be ready", COMPLETE_SET.replace("\"ready\"", "\"initiated\"")),
            Arguments.of("files[0].fileId", "must not be null",
                documentSetBody(COMPLETE_FILE.replace("\"fileId\":\"" + COMPLETE_FILE_ID + "\",", ""))),
            Arguments.of("files[0].s3Bucket", "must not be blank for a complete file",
                documentSetBody(COMPLETE_FILE.replace("\"uploads\"", "\" \""))),
            Arguments.of("files[0].s3Key", "must not be blank for a complete file",
                documentSetBody(COMPLETE_FILE.replace(",\"s3Key\":\"scanned/file\"", ""))),
            Arguments.of("files[0].fileStatus", "rejected files must not include an S3 location",
                documentSetBody(COMPLETE_FILE.replace("\"complete\"", "\"rejected\"")
                    .replace("\"s3Bucket\":\"uploads\",", "")))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"true\"", "1", "[]", "{}"})
    void rejectsNonBooleanRemovalFlagsWithoutWritingTheSet(String value) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, documentSetBody(REMOVED_FILE.replace(":true,", ":" + value + ",")))
            .andExpect(status().isBadRequest());
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "1796983800", "\"2026-12-11\"", "\"2026-12-11T10:10:00\"",
        "\"2026-12-11T10:10:00+01:00\"", "\"2026-02-30T10:10:00Z\""})
    void rejectsSuppliedValuesThatAreNotUtcUploadTimestamps(String value) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, COMPLETE_SET.replace("\"s3Key\":", "\"uploadStartedAt\":" + value + ",\"s3Key\":"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/validation-error"));
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
    }

    private static Stream<Arguments> invalidResults() {
        return Stream.of(
            Arguments.of("server-owned fields", COMPLETE_SET.replace("\"uploadStatus\":",
                "\"notificationId\":\"other\",\"uploadStatus\":")),
            Arguments.of("unrecognised file fields", documentSetBody(COMPLETE_FILE.replace("\"fileId\":",
                "\"hasError\":false,\"fileId\":"))),
            Arguments.of("empty files", documentSetBody()),
            Arguments.of("null file", documentSetBody("null")),
            Arguments.of("non-final upload", COMPLETE_SET.replace("\"ready\"", "\"pending\"")),
            Arguments.of("uppercase status", COMPLETE_SET.replace("\"ready\"", "\"READY\"")),
            Arguments.of("padded status", COMPLETE_SET.replace("\"ready\"", "\" ready \"")),
            Arguments.of("numeric status", COMPLETE_SET.replace("\"ready\"", "2")),
            Arguments.of("non-final file", documentSetBody(COMPLETE_FILE.replace("\"complete\"", "\"pending\""))),
            Arguments.of("invalid UUID", documentSetBody(COMPLETE_FILE.replace(
                "5ab132be-5f7f-41fc-93c4-123020d57b60", "not-a-uuid"))),
            Arguments.of("nonstandard UUID encoding", documentSetBody(COMPLETE_FILE.replace(
                "5ab132be-5f7f-41fc-93c4-123020d57b60", "WrEyvlt/QfyTxBIwINV7YA=="))),
            Arguments.of("duplicate UUID (mixed case)", documentSetBody(COMPLETE_FILE, COMPLETE_FILE.replace(
                "5ab132be-5f7f-41fc-93c4-123020d57b60", "5AB132BE-5F7F-41FC-93C4-123020D57B60"))),
            Arguments.of("complete without a bucket", documentSetBody(COMPLETE_FILE.replace("\"s3Bucket\":\"uploads\",", ""))),
            Arguments.of("complete with a blank key", documentSetBody(COMPLETE_FILE.replace("scanned/file", " "))),
            Arguments.of("rejected with an S3 location", documentSetBody(COMPLETE_FILE.replace("\"complete\"", "\"rejected\""))),
            Arguments.of("non-string errorCode", documentSetBody(REJECTED_FILE.replace("\"rejected\"",
                "\"rejected\",\"errorCode\":42"))),
            Arguments.of("non-string errorMessage", documentSetBody(REJECTED_FILE.replace("\"rejected\"",
                "\"rejected\",\"errorMessage\":[]"))),
            Arguments.of("errorParams field", documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
                "\"errorParams\":{\"mimeTypes\":[\"image/png\"]},\"s3Key\":"))),
            Arguments.of("rejected file with errorParams", documentSetBody("""
                {"fileId":"5ab132be-5f7f-41fc-93c4-123020d57b60","fileStatus":"rejected","errorParams":[]}
                """)),
            Arguments.of("negative content length", documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
                "\"contentLength\":-1,\"s3Key\":"))),
            Arguments.of("fractional content length", documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
                "\"contentLength\":-0.5,\"s3Key\":"))),
            Arguments.of("string content length", documentSetBody(COMPLETE_FILE.replace("\"s3Key\":",
                "\"contentLength\":\"1\",\"s3Key\":")))
        );
    }

    private void assertInvalidOrganisationIds(String uploadId) throws Exception {
        for (String value : List.of("null", "\"  \"", "42", "true", "{}", "[]")) {
            postDocumentSet(uploadId, COMPLETE_SET.replace("\"represented-importer\"", value))
                .andExpect(status().isBadRequest());
        }
        postDocumentSet(uploadId, COMPLETE_SET.replace("\"organisationId\":\"represented-importer\",", ""))
            .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        COMPLETE_FILE_ID, "5AB132BE-5F7F-41FC-93C4-123020D57B60", "5aB132bE-5F7f-41Fc-93C4-123020d57B60"
    })
    void removesACompleteFileFromTheSetAndTheDraftNotification(String requestedFileId) throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        timeSource = () -> Instant.now().minusSeconds(10);
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE,
            COMPLETE_FILE.replace(COMPLETE_FILE_ID, SECOND_FILE_ID))).andExpect(status().isCreated());
        var before = repository.findById(notificationId).orElseThrow();

        removeFile(uploadId, requestedFileId, "represented-importer")
            .andExpect(status().isNoContent())
            .andExpect(content().string(""));

        mockMvc.perform(get("/notifications/{id}", notificationId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.documents.length()").value(1))
            .andExpect(jsonPath("$.notification.documents[0].documentId").value(SECOND_FILE_ID));
        assertThat(repository.findById(notificationId).orElseThrow().getUpdatedAt()).isAfter(before.getUpdatedAt());
        assertThat(storedFileIds(uploadId)).hasSize(2).doesNotContain(COMPLETE_FILE_ID);
        var deletedAt = deletedAt(uploadId, COMPLETE_FILE_ID);
        assertThat(deletedAt).isNotNull();
        var afterDeletion = repository.findById(notificationId).orElseThrow();

        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNoContent());

        assertThat(deletedAt(uploadId, COMPLETE_FILE_ID)).isEqualTo(deletedAt);
        assertThat(repository.findById(notificationId)).hasValue(afterDeletion);
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE,
            COMPLETE_FILE.replace(COMPLETE_FILE_ID, SECOND_FILE_ID))).andExpect(status().isOk());
        assertThat(repository.findById(notificationId)).hasValue(afterDeletion);
    }

    @Test
    void attachingAndRemovingDocumentsInvalidatesThePreviouslyReviewedToken() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        mongoTemplate.getCollection("notifications").updateOne(new Document("_id", notificationId),
            new Document("$unset", new Document("concurrencyToken", "")));
        registerUpload(notificationId, uploadId, 201);

        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        var attached = repository.findById(notificationId).orElseThrow();
        assertThat(attached.getConcurrencyToken()).isEqualTo(1);
        submit(notificationId, 0).andExpect(status().isConflict());
        assertThat(repository.findById(notificationId)).hasValue(attached);

        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNoContent());
        var detached = repository.findById(notificationId).orElseThrow();
        assertThat(detached.getConcurrencyToken()).isEqualTo(2);
        submit(notificationId, 1).andExpect(status().isConflict());
        assertThat(repository.findById(notificationId)).hasValue(detached);
        // The current token passes the version check and reaches validation of this incomplete draft.
        submit(notificationId, 2).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void removingEveryFileKeepsTheSetAndItsScanResultsForAudit() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE))
            .andExpect(status().isCreated());

        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNoContent());
        removeFile(uploadId, "9020ed91-f6f6-4f0f-8132-f24afb751aeb", "represented-importer")
            .andExpect(status().isNoContent());

        getDocuments(notificationId, "represented-importer")
            .andExpect(status().isOk())
            .andExpect(content().json("{\"documents\":[]}", JsonCompareMode.STRICT));
        assertThat(storedFileIds(uploadId)).isEmpty();
        var files = mongoTemplate.getCollection("document_sets").find(new Document("uploadId", uploadId))
            .first().getList("files", Document.class);
        assertThat(files).hasSize(2).allSatisfy(file -> assertThat(file.getDate("deletedAt")).isNotNull());
        assertThat(files).extracting(file -> file.getString("fileStatus")).containsExactly("COMPLETE", "REJECTED");
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE)).andExpect(status().isOk());
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE)).andExpect(status().isConflict());
    }

    @Test
    void removingARejectedFileLeavesTheNotificationUnchanged() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, documentSetBody(COMPLETE_FILE, REJECTED_FILE))
            .andExpect(status().isCreated());
        var before = repository.findById(notificationId).orElseThrow();

        removeFile(uploadId, "9020ed91-f6f6-4f0f-8132-f24afb751aeb", "represented-importer")
            .andExpect(status().isNoContent());

        assertThat(repository.findById(notificationId)).hasValue(before);
        assertThat(storedFileIds(uploadId)).containsExactly(COMPLETE_FILE_ID);
    }

    @Test
    void removalRequiresAKnownSetFileAndOrganisation() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        var before = repository.findById(notificationId).orElseThrow();

        removeFile(UUID.randomUUID().toString(), COMPLETE_FILE_ID, "represented-importer").andExpect(status().isNotFound());
        removeFile(uploadId, SECOND_FILE_ID, "represented-importer").andExpect(status().isNotFound());
        removeFile(uploadId, COMPLETE_FILE_ID, "other").andExpect(status().isConflict());
        mockMvc.perform(delete("/document-uploads/{uploadId}/document-sets/files/{fileId}",
                uploadId, COMPLETE_FILE_ID))
            .andExpect(status().isBadRequest());
        removeFile(uploadId, COMPLETE_FILE_ID, " ").andExpect(status().isBadRequest());

        assertThat(repository.findById(notificationId)).hasValue(before);
        assertThat(storedFileIds(uploadId)).containsExactly(COMPLETE_FILE_ID);
    }

    @Test
    void removalIsRefusedOnceTheNotificationIsNoLongerADraft() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        var notifications = mongoTemplate.getCollection("notifications");
        var byId = new Document("_id", notificationId);
        notifications.updateOne(byId, new Document("$set", new Document("status", "SUBMITTED")));
        var before = notifications.find(byId).first();

        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer")
            .andExpect(status().isConflict());

        assertThat(notifications.find(byId).first()).isEqualTo(before);
        assertThat(storedFileIds(uploadId)).containsExactly(COMPLETE_FILE_ID);
    }

    @Test
    void cannotRemoveAFileWhenItsNotificationNoLongerExists() throws Exception {
        String notificationId = UUID.randomUUID().toString();
        String uploadId = UUID.randomUUID().toString();
        create(notificationId);
        registerUpload(notificationId, uploadId, 201);
        postDocumentSet(uploadId, COMPLETE_SET).andExpect(status().isCreated());
        repository.deleteById(notificationId);

        removeFile(uploadId, COMPLETE_FILE_ID, "represented-importer")
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/not-found"));
    }

    private ResultActions removeFile(String uploadId, String fileId, String organisationId) throws Exception {
        return mockMvc.perform(delete("/document-uploads/{uploadId}/document-sets/files/{fileId}", uploadId, fileId)
            .param("organisationId", organisationId));
    }

    private ResultActions submit(String notificationId, int concurrencyToken) throws Exception {
        return mockMvc.perform(post("/notifications/{id}/submit", notificationId)
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"represented-importer","acceptedByUserId":"test-signer","concurrencyToken":%d,
                 "declaration":{"optionVersion":"v1",
                   "statements":[{"code":"IMPORT_NOTIFICATION_DECLARATION","accepted":true}]}}
                """.formatted(concurrencyToken)));
    }

    private ResultActions getDocuments(String notificationId, String organisationId) throws Exception {
        return mockMvc.perform(get("/notifications/{id}/documents", notificationId)
            .param("organisationId", organisationId));
    }

    private Date deletedAt(String uploadId, String fileId) {
        return mongoTemplate.getCollection("document_sets").find(new Document("uploadId", uploadId)).first()
            .getList("files", Document.class).stream()
            .filter(file -> fileId.equals(file.getString("fileId"))).findFirst().orElseThrow()
            .getDate("deletedAt");
    }

    private List<String> storedFileIds(String uploadId) {
        return mongoTemplate.getCollection("document_sets").find(new Document("uploadId", uploadId)).first()
            .getList("files", Document.class).stream().filter(file -> file.get("deletedAt") == null)
            .map(file -> file.getString("fileId")).toList();
    }

    private static String documentSetBody(String... files) {
        return """
            {"organisationId":"represented-importer","uploadStatus":"ready","files":[%s]}
            """.formatted(String.join(",", files));
    }

    private ResultActions postDocumentSet(String uploadId, String body) throws Exception {
        return mockMvc.perform(post("/document-uploads/{uploadId}/document-sets", uploadId)
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void create(String id) throws Exception {
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{"transport":{"mode":"VESSEL"}}}
                    """))
            .andExpect(status().isCreated());
    }

    private void registerUpload(String id, String uploadId, int statusCode) throws Exception {
        String body = """
            {"organisationId":"represented-importer","uploadId":"%s"}
            """.formatted(uploadId);
        mockMvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().is(statusCode));
    }
}
