package uk.gov.defra.trade.imports.fish.be.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.defra.trade.imports.fish.be.NotificationSchemaAssertions.assertAggregate;
import static uk.gov.defra.trade.imports.fish.be.NotificationSchemaAssertions.assertSubmitted;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import com.mongodb.ConnectionString;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentSet;
import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.InspectionStatus;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.UploadStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadedFile;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("integration-test")
class NotificationIT {
    private static final String GRIMSBY_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String BUCKET = "trade-imports-fish-documents";
    private static final String OBJECT_KEY = "scanned/sample.pdf";
    private static final ClassPathResource PDF = new ClassPathResource("s3/" + BUCKET + "/" + OBJECT_KEY);
    private static final String COMMODITY_REFERENCE_DATA = """
        [
          {"code":"03021400","name":"Atlantic salmon","species":[
            {"faoCode":"SAL","commonName":"Atlantic salmon","scientificName":"Salmo salar"}]},
          {"code":"03025100","name":"Fresh cod","species":[
            {"faoCode":"COD","commonName":"Atlantic cod"}]},
          {"code":"03024400","name":"Mackerel","species":[
            {"faoCode":"MAC","commonName":"Atlantic mackerel","scientificName":"Scomber scombrus"},
            {"faoCode":"MAS","commonName":"Chub mackerel","scientificName":"Scomber japonicus"}]},
          {"code":"03019985","name":"Other fish","species":[
            {"faoCode":"YFM","commonName":"Corkwing wrasse","scientificName":"Symphodus melops"}]}
        ]
        """;
    private static MongoDBContainer mongoContainer;
    private static HttpServer dependencyServer;
    @Autowired private MockMvc mockMvc;
    @Autowired private NotificationRepository repository;
    @Autowired private MongoTemplate mongoTemplate;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private ConsignmentService consignments;

    @DynamicPropertySource
    static void testDependencies(DynamicPropertyRegistry registry) throws IOException {
        String uri = System.getProperty("test.mongodb.uri");
        String database;
        if (uri == null) {
            mongoContainer = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
            mongoContainer.start();
            uri = mongoContainer.getReplicaSetUrl();
            database = "fisb72_" + UUID.randomUUID().toString().replace("-", "");
        } else {
            database = new ConnectionString(uri).getDatabase();
            if (database == null || !database.startsWith("fisb72_")) {
                throw new IllegalArgumentException("External test MongoDB URI must name an isolated fisb72_ database");
            }
        }
        String mongoUri = uri;
        String mongoDatabase = database;
        registry.add("spring.data.mongodb.uri", () -> mongoUri);
        registry.add("spring.data.mongodb.database", () -> mongoDatabase);
        registry.add("spring.data.mongodb.ssl.enabled", () -> false);

        dependencyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dependencyServer.createContext("/commodities", exchange -> {
            try (exchange) {
                byte[] body = COMMODITY_REFERENCE_DATA.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        dependencyServer.createContext("/" + BUCKET + "/" + OBJECT_KEY, exchange -> {
            try (exchange; var pdf = PDF.getInputStream()) {
                exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_OCTET_STREAM_VALUE);
                exchange.sendResponseHeaders(200, PDF.contentLength());
                pdf.transferTo(exchange.getResponseBody());
            }
        });
        dependencyServer.start();
        String endpoint = "http://127.0.0.1:" + dependencyServer.getAddress().getPort();
        registry.add("cdp.s3.endpoint", () -> endpoint);
        registry.add("cdp.s3.documents-bucket", () -> BUCKET);
        registry.add("reference-data.api-url", () -> endpoint);
        registry.add("reference-data.commodities-path", () -> "/commodities");
    }

    @AfterAll
    static void stopTestDependencies() {
        if (dependencyServer != null) {
            dependencyServer.stop(0);
        }
        if (mongoContainer != null) {
            mongoContainer.stop();
        }
    }

    @TestConfiguration
    static class TestDependencies {
        @Bean
        @Primary
        AwsCredentialsProvider localCredentials() {
            return AnonymousCredentialsProvider.create();
        }

        // Before the arrival dates used below, and before Mongo's currentDate used for updatedAt.
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FR", "IS"})
    void submitsACompleteDraftAndReadsBackTheSameNotification(String country) throws Exception {
        String id = createCompleteDraft(country);
        var draft = readNotification(id);
        assertThat(draft.path("concurrencyToken").intValue()).isEqualTo(2);

        mockMvc.perform(submit(id, 1)).andExpect(status().isConflict());
        assertThat(readNotification(id)).isEqualTo(draft);

        String submitted = mockMvc.perform(submit(id, 2))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.concurrencyToken").value(3))
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.reference").value(draft.path("reference").asText()))
            .andExpect(jsonPath("$.notification.importer.name").value("North Quay Seafood Ltd"))
            .andExpect(jsonPath("$.notification.importer.email").value("north-quay-seafood@example.com"))
            .andExpect(jsonPath("$.notification.declaration.acceptedByUserId").value("test-signer"))
            .andExpect(jsonPath("$.notification.declaration.optionVersion").value("v1"))
            .andExpect(jsonPath("$.notification.declaration.statements.length()").value(1))
            .andExpect(jsonPath("$.notification.declaration.statements[0].code").value("IMPORT_NOTIFICATION_DECLARATION"))
            .andExpect(jsonPath("$.notification.declaration.acceptedAt").value("2026-11-01T00:00:00Z"))
            .andExpect(jsonPath("$.submittedAt").value("2026-11-01T00:00:00Z"))
            .andExpect(jsonPath("$.inspectionStatus").doesNotExist())
            .andReturn().getResponse().getContentAsString();

        assertSubmitted(submitted);
        assertThat(repository.findById(id).orElseThrow().getInspectionStatus())
            .isEqualTo(InspectionStatus.IN_PROGRESS);
        var saved = new ObjectMapper().readTree(submitted);
        assertThat(readNotification(id)).isEqualTo(saved);
        var savedAnswers = (ObjectNode) saved.path("notification");
        savedAnswers.remove(List.of("declaration", "importer"));
        assertThat(savedAnswers).isEqualTo(draft.path("notification"));
    }

    @Test
    void rejectsConflictingOrIncompleteAgentContactWithoutChangingTheDraft() throws Exception {
        String id = createCompleteDraft("FR", "harbourgate", agencyDraftBody());
        var draft = readNotification(id, "harbourgate");
        int version = draft.path("concurrencyToken").intValue();
        var body = agentSubmissionBody(version).put("organisationId", "harbourgate");
        body.putObject("importer").put("name", "North Quay Seafood Ltd");

        mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isBadRequest());
        assertThat(readNotification(id, "harbourgate")).isEqualTo(draft);

        body.remove(List.of("importer", "agentName"));
        mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isBadRequest());
        assertThat(readNotification(id, "harbourgate")).isEqualTo(draft);
    }

    @Test
    void submitsAnAgencyDraftWithoutAnEmailAddress() throws Exception {
        String id = createCompleteDraft("FR", "harbourgate", agencyDraftBody());
        var body = agentSubmissionBody(2).put("organisationId", "harbourgate");
        body.remove("agentEmail");

        mockMvc.perform(submit(id, 2).content(body.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.notification.agent.name").value("Harbourgate Customs Services Ltd"))
            .andExpect(jsonPath("$.notification.agent.email").doesNotExist());
    }

    private String agencyDraftBody() {
        return """
            {
              "organisationId":"harbourgate",
              "createdBy":{"userId":"priya","actingAs":"AGENT"},
              "notification":{"transport":{"mode":"AIR_FREIGHT"}}
            }
            """;
    }

    @Test
    void submitsAnAgencyDraftWithTheAgentWhoActuallyAcceptedTheDeclaration() throws Exception {
        String firstSave = agencyDraftBody();
        String id = createCompleteDraft("FR", "harbourgate", firstSave);
        var draft = readNotification(id, "harbourgate");
        assertThat(draft.path("createdBy").path("userId").asText()).isEqualTo("priya");
        assertThat(draft.path("createdBy").path("actingAs").asText()).isEqualTo("AGENT");
        assertThat(draft.path("notification").has("declaration")).isFalse();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(firstSave))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.createdBy.userId").value("priya"))
            .andExpect(jsonPath("$.concurrencyToken").value(0));
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(firstSave.replace("priya", "sam")))
            .andExpect(status().isConflict());

        int version = draft.path("concurrencyToken").intValue();
        var body = agentSubmissionBody(version);
        body.put("organisationId", "another-agency");
        body.put("agentName", "Another agency");
        mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isConflict());
        assertThat(readNotification(id, "harbourgate")).isEqualTo(draft);

        body.put("organisationId", "harbourgate")
            .put("acceptedByUserId", "sam")
            .put("agentName", "Harbourgate Customs Services Ltd");
        var invalidEmail = body.deepCopy().put("agentEmail", "not-an-email-address");
        mockMvc.perform(submit(id, version).content(invalidEmail.toString())).andExpect(status().isBadRequest());
        assertThat(readNotification(id, "harbourgate")).isEqualTo(draft);

        String submitted = mockMvc.perform(submit(id, version).content(body.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.reference").value(draft.path("reference").asText()))
            .andExpect(jsonPath("$.organisationId").value("harbourgate"))
            .andExpect(jsonPath("$.importerOrganisationId").doesNotExist())
            .andExpect(jsonPath("$.createdBy.userId").value("priya"))
            .andExpect(jsonPath("$.createdBy.actingAs").value("AGENT"))
            .andExpect(jsonPath("$.notification.agent.name").value("Harbourgate Customs Services Ltd"))
            .andExpect(jsonPath("$.notification.agent.email").value("harbourgate-customs-services@example.com"))
            .andExpect(jsonPath("$.notification.importer").doesNotExist())
            .andExpect(jsonPath("$.notification.responsibleParty").value("AGENT"))
            .andExpect(jsonPath("$.notification.declaration.acceptedByUserId").value("sam"))
            .andReturn().getResponse().getContentAsString();

        assertSubmitted(submitted);
        var saved = new ObjectMapper().readTree(submitted);
        assertThat(readNotification(id, "harbourgate")).isEqualTo(saved);
        var retried = mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(new ObjectMapper().readTree(retried)).isEqualTo(saved);
        body.put("agentEmail", "new-contact@example.com");
        mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isConflict());
    }

    @Test
    void submittedReceiptRetainsTheDocumentAttachedToTheDraft() throws Exception {
        String id = createCompleteDraft();
        String uploadId = UUID.randomUUID().toString();
        String fileId = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"organisationId":"represented-importer","uploadId":"%s"}
                    """.formatted(uploadId)))
            .andExpect(status().isCreated());
        mockMvc.perform(post("/document-uploads/{uploadId}/document-sets", uploadId)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"organisationId":"represented-importer","uploadStatus":"ready","files":[
                      {"fileId":"%s","filename":"cert.pdf","fileStatus":"complete",
                       "s3Bucket":"uploads","s3Key":"scanned/file"}]}
                    """.formatted(fileId)))
            .andExpect(status().isCreated());

        int version = readNotification(id).path("concurrencyToken").intValue();
        mockMvc.perform(submit(id, version)).andExpect(status().isOk());
        mockMvc.perform(ownedRead(id).param("status", "SUBMITTED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.documents[0].documentId").value(fileId));
    }

    @Test
    void onlyTheOwningOrganisationCanReadASubmittedReceipt() throws Exception {
        String id = createCompleteDraft();
        var owner = get("/notifications/{id}", id).header("X-Organisation-Id", "represented-importer")
            .param("status", "SUBMITTED");
        mockMvc.perform(owner).andExpect(status().isNotFound());
        var submitted = mockMvc.perform(submit(id, 2)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var receipt = mockMvc.perform(owner).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(receipt)).isEqualTo(mapper.readTree(submitted));
        mockMvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", "another-importer")
                .param("status", "SUBMITTED"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.notification").doesNotExist());
        mockMvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", "another-importer"))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/notifications/{id}", id).param("status", "SUBMITTED")).andExpect(status().isBadRequest());
    }

    @Test
    void replaysAnImporterSubmissionWithoutContactDetails() throws Exception {
        String id = createCompleteDraft();
        var mapper = new ObjectMapper();
        var body = (ObjectNode) mapper.readTree(submissionBody(2));
        body.remove("importer");

        String submitted = mockMvc.perform(submit(id, 2).content(body.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.notification.importer").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String replayed = mockMvc.perform(submit(id, 2).content(body.toString()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(replayed)).isEqualTo(mapper.readTree(submitted));
    }

    @Test
    void submitsAndReplaysWithoutTheOrganisationsConfirmationEmail() throws Exception {
        String id = createCompleteDraft();
        var draft = readNotification(id);
        var mapper = new ObjectMapper();
        var body = (ObjectNode) mapper.readTree(submissionBody(2));
        body.withObject("/importer").put("email", "not-an-email-address");
        mockMvc.perform(submit(id, 2).content(body.toString())).andExpect(status().isBadRequest());
        assertThat(readNotification(id)).isEqualTo(draft);

        body.withObject("/importer").remove("email");
        String submitted = mockMvc.perform(submit(id, 2).content(body.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.notification.importer.name").value("North Quay Seafood Ltd"))
            .andExpect(jsonPath("$.notification.importer.email").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String replay = mockMvc.perform(submit(id, 2).content(body.toString()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(replay)).isEqualTo(mapper.readTree(submitted));
    }

    @Test
    void retriesAnIdenticalSubmissionWithoutOverwritingTheDeclaration() throws Exception {
        String id = createCompleteDraft();
        int version = readNotification(id).path("concurrencyToken").intValue();
        String submitted = mockMvc.perform(submit(id, version)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        String replayed = mockMvc.perform(submit(id, version)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        mockMvc.perform(submit(id, version).content(submissionBody(version).replace("test-signer", "other-signer")))
            .andExpect(status().isConflict());
        mockMvc.perform(submit(id, version).content(submissionBody(version)
                .replace("north-quay-seafood@example.com", "new-contact@example.com")))
            .andExpect(status().isConflict());
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(body("ROAD_VEHICLE")))
            .andExpect(status().isConflict());

        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(replayed)).isEqualTo(mapper.readTree(submitted));
        assertThat(readNotification(id)).isEqualTo(mapper.readTree(submitted));
    }

    @Test
    void reportsTheChedFieldForAnEuDraftWithoutRecordingTheDeclaration() throws Exception {
        String id = createCompleteDraft();
        mongoTemplate.getCollection("notifications").updateOne(new org.bson.Document("_id", id),
            new org.bson.Document("$set", new org.bson.Document("notification.countryOfExport", "FR")
                .append("notification.exportRegion", "EU")));
        var draft = readNotification(id);

        mockMvc.perform(submit(id, draft.path("concurrencyToken").intValue())
                .header("x-cdp-request-id", "submit-validation-trace"))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errors['/notification/ched']").isString())
            .andExpect(jsonPath("$.traceId").value("submit-validation-trace"));

        assertThat(readNotification(id)).isEqualTo(draft);
    }

    @Test
    void rejectsMalformedOrUnapprovedDeclarationsWithoutSubmitting() throws Exception {
        String id = createCompleteDraft();
        var draft = readNotification(id);
        int version = draft.path("concurrencyToken").intValue();
        String body = submissionBody(version);
        String[] invalidBodies = {
            body.replace("\"accepted\":true", "\"accepted\":\"true\""),
            body.replace("\"concurrencyToken\":" + version, "\"concurrencyToken\":" + version + ".9"),
            body.replace("\"accepted\":true", "\"accepted\":false"),
            body.replace("{\"code\":\"IMPORT_NOTIFICATION_DECLARATION\",\"accepted\":true}", ""),
            body.replace("\"statements\":[", "\"statements\":[{\"code\":\"IMPORT_NOTIFICATION_DECLARATION\",\"accepted\":true},"),
            body.replace("IMPORT_NOTIFICATION_DECLARATION", "NOT_REQUIRED"),
            body.replace("\"v1\"", "\"unknown-version\"")
        };
        for (String invalid : invalidBodies) {
            mockMvc.perform(submit(id, version).content(invalid)).andExpect(status().isBadRequest());
        }
        assertThat(readNotification(id)).isEqualTo(draft);
    }

    @Test
    void reportsMissingSubmissionFieldsWithoutChangingTheIncompleteDraft() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        var draft = readNotification(id);

        mockMvc.perform(submit(id, draft.path("concurrencyToken").intValue()))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errors['/notification/arrival']").isString())
            .andExpect(jsonPath("$.errors['/notification/commodities']").isString());

        assertThat(readNotification(id)).isEqualTo(draft);
    }

    @Test
    void leavesAnIncompleteAgentDraftUnchangedAfterSubmissionValidationFails() throws Exception {
        String id = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
            .contentType(MediaType.APPLICATION_JSON).content("""
                {
                  "organisationId":"represented-importer",
                  "createdBy":{"userId":"test-agent","actingAs":"AGENT"},
                  "notification":{"transport":{"mode":"AIR_FREIGHT"}}
                }
                """)).andExpect(status().isCreated());
        var draft = readNotification(id);
        var body = agentSubmissionBody(0);

        mockMvc.perform(submit(id, 0).content(body.toString()))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.errors['/notification/arrival']").isString())
            .andExpect(jsonPath("$.errors['/notification/commodities']").isString());

        assertThat(readNotification(id)).isEqualTo(draft);
    }

    @Test
    void rejectsAgentSubmissionOfAnOlderDraftEvenFromItsOwningOrganisation() throws Exception {
        String id = createCompleteDraft();
        var draft = readNotification(id);
        int version = draft.path("concurrencyToken").intValue();
        var body = agentSubmissionBody(version);

        mockMvc.perform(submit(id, version).content(body.toString())).andExpect(status().isConflict());
        assertThat(readNotification(id)).isEqualTo(draft);
    }

    @Test
    void rejectsSubmissionOfTheReviewedVersionAfterTheDraftIsEdited() throws Exception {
        String id = createCompleteDraft();
        mongoTemplate.getCollection("notifications").updateOne(new org.bson.Document("_id", id),
            new org.bson.Document("$unset", new org.bson.Document("concurrencyToken", "")));
        var reviewedToken = readNotification(id).path("concurrencyToken");
        assertThat(reviewedToken.isIntegralNumber()).isTrue();
        int reviewedVersion = reviewedToken.intValue();
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(body("ROAD_VEHICLE")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.concurrencyToken").value(reviewedVersion + 1));
        var newerDraft = readNotification(id);

        mockMvc.perform(submit(id, reviewedVersion)).andExpect(status().isConflict());
        assertThat(readNotification(id)).isEqualTo(newerDraft);
    }

    @Test
    void submittingAndEditingTheSameDraftCannotBothSucceed() throws Exception {
        String id = createCompleteDraft();
        int version = readNotification(id).path("concurrencyToken").intValue();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var submission = executor.submit(() -> mockMvc.perform(submit(id, version)).andReturn().getResponse());
            var edit = executor.submit(() -> mockMvc.perform(patch("/notifications/{id}", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("ROAD_VEHICLE"))).andReturn().getResponse());

            var submitResponse = submission.get();
            var editResponse = edit.get();
            assertThat(new int[]{submitResponse.getStatus(), editResponse.getStatus()})
                .containsExactlyInAnyOrder(200, 409);
            var winningResponse = submitResponse.getStatus() == 200 ? submitResponse : editResponse;
            assertThat(readNotification(id)).isEqualTo(new ObjectMapper().readTree(winningResponse.getContentAsString()));
        }
    }

    @Test
    void doesNotSubmitADeletedNotification() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        mongoTemplate.getCollection("notifications").updateOne(new org.bson.Document("_id", id),
            new org.bson.Document("$set", new org.bson.Document("status", "DELETED")));

        mockMvc.perform(submit(id, 0)).andExpect(status().isConflict());
    }

    @Test
    void inspectionPagesReturnEverySubmittedConsignmentAtThePortExactlyOnce() throws Exception {
        var records = mongoTemplate.getCollection("notifications");
        var fixtures = new ArrayList<Document>();
        var expected = new ArrayList<String>();
        Instant newest = Instant.parse("2026-11-12T14:30:00Z");
        String prefix = UUID.randomUUID() + "-";
        for (int i = 1; i <= 23; i++) {
            String suffix = "%02d".formatted(i);
            String reference = "GBN-FIS-26-GSY" + suffix;
            Instant submittedAt = newest.minusSeconds(i == 11 ? 10 : i);
            fixtures.add(inspectionRecord(prefix + suffix, reference, "SUBMITTED", "GRIMSBY", submittedAt));
            expected.add(reference);
        }
        // Records 10 and 11 tie across the page boundary. The higher ID must come first.
        Collections.swap(expected, 9, 10);
        fixtures.add(inspectionRecord(prefix + "24", "GBN-FIS-26-DVR24", "SUBMITTED", "Dover", newest.minusSeconds(3)));
        fixtures.add(inspectionRecord(prefix + "25", "GBN-FIS-26-GSY25", "DRAFT", "Grimsby", newest.minusSeconds(8)));
        fixtures.add(inspectionRecord(prefix + "26", "GBN-FIS-26-GSY26", "DELETED", "Grimsby", newest.minusSeconds(15)));

        try {
            records.insertMany(fixtures);
            var references = new ArrayList<>(inspectionPage("/consignments", 0, 10));
            references.addAll(inspectionPage("/consignments?limit=50&offset=10", 10, 10));
            references.addAll(inspectionPage("/consignments?offset=20", 20, 3));
            assertThat(references).containsExactlyElementsOf(expected);
            assertThat(inspectionPage("/consignments?offset=23", 23, 0)).isEmpty();
        } finally {
            var ids = fixtures.stream().map(fixture -> fixture.getString("_id")).toList();
            records.deleteMany(new Document("_id", new Document("$in", ids)));
        }
    }

    private List<String> inspectionPage(String path, int offset, int size) throws Exception {
        String body = mockMvc.perform(get(path).header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.limit").value(10))
            .andExpect(jsonPath("$.offset").value(offset))
            .andExpect(jsonPath("$.total").value(23))
            .andExpect(jsonPath("$.items.length()").value(size))
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items[*].reference");
    }

    private static Document inspectionRecord(String id, String reference, String status, String port, Instant submittedAt) {
        var notificationRecord = new Document("_id", id).append("reference", reference).append("status", status)
            .append("submittedAt", Date.from(submittedAt));
        if ("SUBMITTED".equals(status)) {
            notificationRecord.append("inspectionStatus", "IN_PROGRESS");
        }
        return notificationRecord
            .append("notification", new Document("arrival", new Document("portOfEntry", port))
                .append("documents", List.of(new Document("documentId", "doc-1")
                    .append("documentType", "CATCH_CERTIFICATE"))));
    }

    @Test
    void returnsUploadNamesOnInspectionDetailsAndStreamsTheOriginalCertificate() throws Exception {
        String reference = "GBN-FIS-26-PDF01";
        String fileId = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        var records = mongoTemplate.getCollection("notifications");
        var notificationRecord = inspectionRecord(id, reference, "SUBMITTED", " GrImSbY ", Instant.now());
        notificationRecord.get("notification", Document.class).put("documents", List.of(
            new Document("documentId", fileId).append("documentType", "CATCH_CERTIFICATE"),
            new Document("documentId", "ps").append("documentType", "PROCESSING_STATEMENT"),
            new Document("documentId", "missing").append("documentType", "ADDITIONAL")));
        var file = new UploadedFile(fileId, "Catch certificate.pdf", null, FileStatus.COMPLETE, null, null,
            null, OBJECT_KEY, BUCKET, null, null, null, null, null);
        var statement = new UploadedFile("ps", "Statement.pdf", null, FileStatus.COMPLETE, null, null,
            null, null, null, null, null, null, null, null);
        var set = mongoTemplate.insert(new DocumentSet(null, UUID.randomUUID().toString(), reference,
            Instant.now(), UploadStatus.READY, List.of(statement, file)));
        try {
            records.insertOne(notificationRecord);
            mockMvc.perform(get("/consignments/" + reference).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documents[0].documentId").value(fileId))
                .andExpect(jsonPath("$.documents[0].documentName").value("Catch certificate.pdf"))
                .andExpect(jsonPath("$.documents[0].documentReference").doesNotExist())
                .andExpect(jsonPath("$.documents[1].documentName").value("Statement.pdf"))
                .andExpect(jsonPath("$.documents[2].documentId").value("missing"))
                .andExpect(jsonPath("$.documents[2].documentName").doesNotExist());
            String path = "/consignments/" + reference + "/documents/" + fileId;
            mockMvc.perform(get(path).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.documentId").value(fileId))
                .andExpect(jsonPath("$.documentName").value("Catch certificate.pdf"))
                .andExpect(jsonPath("$.documentReference").doesNotExist())
                .andExpect(jsonPath("$.s3Key").doesNotExist());
            mockMvc.perform(get(path + "/content").header(AUTHORIZATION, GRIMSBY_ID).accept(MediaType.APPLICATION_PDF))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"Catch certificate.pdf\""))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, PDF.contentLength()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().bytes(PDF.getContentAsByteArray()));
        } finally {
            records.deleteOne(new Document("_id", id));
            mongoTemplate.remove(set);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Grimsby", " GRIMSBY\t", " gRimSbY ", "\u00a0Grimsby\u00a0", "\u2003Grimsby\u202f"})
    void inspectionRoutesRecogniseTheSameStoredPort(String port) throws Exception {
        var records = mongoTemplate.getCollection("notifications");
        String id = UUID.randomUUID().toString();
        String ref = "GBN-FIS-26-GSY01";
        records.insertOne(inspectionRecord(id, ref, "SUBMITTED", port, Instant.parse("2026-11-12T14:30:00Z")));
        try {
            mockMvc.perform(get("/consignments/{reference}", ref).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reference").value(ref))
                .andExpect(jsonPath("$.arrival.portOfEntry").value("Grimsby"))
                .andExpect(jsonPath("$.submittedAtDate").value("2026-11-12T14:30:00Z"))
                .andExpect(jsonPath("$.submittedAt").doesNotExist());
            mockMvc.perform(get("/consignments/{reference}/documents/doc-1", ref).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentId").value("doc-1"))
                .andExpect(jsonPath("$.arrival.portOfEntry").value("Grimsby"));
            mockMvc.perform(get("/consignments").header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[*].reference", hasItem(ref)))
                .andExpect(jsonPath("$.items[0].arrival.portOfEntry").value("Grimsby"))
                .andExpect(jsonPath("$.total").value(1));
        } finally {
            records.deleteOne(new Document("_id", id));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"GBGSY", " gbGsY\t", "Grim\u00a0sby", "Port of Grimsby", "Dover"})
    void inspectionRoutesRejectNonMatchingPortNamesAndCodes(String port) throws Exception {
        var records = mongoTemplate.getCollection("notifications");
        String id = UUID.randomUUID().toString();
        String ref = "GBN-FIS-26-GSY01";
        records.insertOne(inspectionRecord(id, ref, "SUBMITTED", port, Instant.parse("2026-11-12T14:30:00Z")));
        try {
            mockMvc.perform(get("/consignments").header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(0));
            mockMvc.perform(get("/consignments/{reference}", ref).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isForbidden());
            mockMvc.perform(get("/consignments/{reference}/documents/doc-1", ref).header(AUTHORIZATION, GRIMSBY_ID))
                .andExpect(status().isForbidden());
            mockMvc.perform(get("/consignments/{reference}/documents/doc-1/content", ref)
                    .header(AUTHORIZATION, GRIMSBY_ID).accept(MediaType.APPLICATION_PDF))
                .andExpect(status().isForbidden());
        } finally {
            records.deleteOne(new Document("_id", id));
        }
    }

    @Test
    void inspectionPortFilterIgnoresCaseAndWhitespaceAndOnlyReadsSubmittedRecords() throws Exception {
        var records = mongoTemplate.getCollection("notifications");
        String id = UUID.randomUUID().toString();
        String ref = "GBN-FIS-26-GSY01";
        Document filter = new Document("_id", id);
        records.insertOne(new Document("_id", id).append("reference", ref).append("status", "DRAFT")
            .append("submittedAt", Date.from(Instant.parse("2026-11-12T14:30:00Z")))
            .append("notification", new Document("arrival", new Document("portOfEntry", " grimsby ")
                    .append("expectedArrivalDate", "2026-11-30")
                    .append("expectedArrivalAt", Date.from(Instant.parse("2026-11-30T06:00:00Z"))))
                .append("countryOfExport", "IS")
                .append("transport", new Document("mode", "VESSEL").append("vesselName", "NORDIC STAR")
                    .append("imoNumber", "9876543").append("containerNumbers", List.of("MSCU1102101"))
                    .append("transportDocumentReference", "BL-ISL-2026-0318"))
                .append("importer", new Document("name", "New England Seafood International Ltd")
                    .append("contactName", "Jamie Example").append("eori", "GB222333444000")
                    .append("email", "imports@nesi.example").append("phone", "+44 1472 000000")
                    .append("address", new Document("addressLine1", "Genesis Way")
                        .append("townOrCity", "Healing, Grimsby").append("postcode", "DN37 9TU")
                        .append("countryCode", "GB")))
                .append("exporter", new Document("name", "Nordic Catch ehf")
                    .append("address", new Document("addressLine1", "Hafnarbakki 2")
                        .append("townOrCity", "Akureyri").append("postcode", "600").append("countryCode", "IS")))
                .append("agent", new Document("name", "Example Customs Agents Ltd")
                    .append("contactName", "Sam Agent").append("eori", "GB555666777000")
                    .append("email", "agent@example.org").append("phone", "+44 1394 000000")
                    .append("address", new Document("townOrCity", "Felixstowe")))
                .append("commodities", List.of(new Document("commodityCode", "03024400")
                    .append("description", "Mackerel, fresh or chilled")
                    .append("totalNetWeightKg", 2000.0).append("totalNetFisheryProductWeightKg", 1900.0)
                    .append("species", List.of(new Document("speciesCode", "MAC")
                        .append("commonName", "Atlantic mackerel").append("scientificName", "Scomber scombrus")
                        .append("netWeightKg", 1200.0)
                        .append("netFisheryProductWeightKg", 1150.0)))))
                .append("documents", List.of(
                    new Document("documentId", "doc-1").append("documentType", "CATCH_CERTIFICATE")
                        .append("documentReference", "ISL 2026 CC 004417").append("reviewStatus", "COMPLETE"),
                    new Document("documentId", "doc-2").append("documentType", "PROCESSING_STATEMENT")))));
        String grimsby = "Grimsby";
        try {
            assertThatThrownBy(() -> consignments.findByReference(grimsby, ref))
                .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> consignments.findCatchCertificate(grimsby, ref, "doc-1"))
                .isInstanceOf(NotFoundException.class);
            assertThat(consignments.findAll(grimsby, 10, 0).items())
                .noneMatch(item -> ref.equals(item.reference()));
            records.updateOne(filter, new Document("$set", new Document("status", "SUBMITTED")
                .append("inspectionStatus", "IN_PROGRESS")));
            var page = consignments.findAll(grimsby, 10, 0);
            assertThat(page.total()).isGreaterThanOrEqualTo(1);
            var item = page.items().stream().filter(candidate -> ref.equals(candidate.reference())).findFirst()
                .orElseThrow();
            assertInspectionListItem(item);
            var detail = consignments.findByReference(grimsby, ref);
            assertInspectionDetail(detail, item);
            var certificate = consignments.findCatchCertificate(grimsby, ref, "doc-1");
            assertInspectionCertificate(certificate, detail);
            assertThatThrownBy(() -> consignments.findCatchCertificate(grimsby, ref, "doc-2"))
                .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> consignments.findCatchCertificate(grimsby, ref, "doc-9"))
                .isInstanceOf(NotFoundException.class);

            String doverId = "b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05";
            String detailPath = "/consignments/" + ref;
            String certificatePath = detailPath + "/documents/doc-1";
            mockMvc.perform(get("/consignments").header(AUTHORIZATION, doverId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].reference", not(hasItem(ref))));
            mockMvc.perform(get(detailPath).header(AUTHORIZATION, doverId)).andExpect(status().isForbidden());
            mockMvc.perform(get(certificatePath).header(AUTHORIZATION, doverId)).andExpect(status().isForbidden());
            mockMvc.perform(get(certificatePath + "/content").header(AUTHORIZATION, doverId))
                .andExpect(status().isForbidden());
            mockMvc.perform(get(detailPath + "/documents/doc-9").header(AUTHORIZATION, doverId))
                .andExpect(status().isForbidden());

            records.updateOne(filter,
                new Document("$set", new Document("notification.arrival.portOfEntry", " doVer ")));
            mockMvc.perform(get("/consignments").header(AUTHORIZATION, doverId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].reference", hasItem(ref)));
            mockMvc.perform(get(detailPath).header(AUTHORIZATION, doverId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reference").value(ref));
            mockMvc.perform(get(certificatePath).header(AUTHORIZATION, doverId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentId").value("doc-1"));
        } finally {
            records.deleteOne(filter);
        }
    }

    private static void assertInspectionListItem(ConsignmentListItem item) {
        assertThat(item.status()).isEqualTo("IN_PROGRESS");
        assertThat(item.arrival().expectedArrivalAt()).isEqualTo(Instant.parse("2026-11-30T06:00:00Z"));
        assertThat(item.importer().name()).isEqualTo("New England Seafood International Ltd");
        assertThat(item.countryOfExport()).isEqualTo("Iceland");
        assertThat(item.commodities()).containsExactly(new ConsignmentListItem.CommodityLine(
            "03024400", "Mackerel, fresh or chilled", 2000.0, List.of(new ConsignmentListItem.SpeciesLine(
                "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0))));
        assertThat(item.documents()).containsExactly(
            new ConsignmentListItem.DocumentSummary("doc-1", null, "CATCH_CERTIFICATE", "ISL 2026 CC 004417", "COMPLETE"),
            new ConsignmentListItem.DocumentSummary("doc-2", null, "PROCESSING_STATEMENT", null, null));
    }

    private static void assertInspectionDetail(ConsignmentDetailResponse detail, ConsignmentListItem item) {
        assertThat(detail.reference()).isEqualTo(item.reference());
        assertThat(detail.status()).isEqualTo(item.status());
        assertThat(detail.countryOfExport()).isEqualTo(item.countryOfExport());
        assertThat(detail.arrival()).isEqualTo(item.arrival());
        assertThat(detail.importer().name()).isEqualTo(item.importer().name());
        assertThat(detail.importer().eori()).isEqualTo("GB222333444000");
        assertThat(detail.transport()).isEqualTo(new ConsignmentDetailResponse.TransportSummary(
            "VESSEL", "NORDIC STAR", "9876543", List.of("MSCU1102101")));
        assertThat(detail.commodities()).isEqualTo(item.commodities());
        assertThat(detail.documents()).isEqualTo(item.documents());
    }

    private static void assertInspectionCertificate(CatchCertificateResponse certificate, ConsignmentDetailResponse detail) {
        assertThat(certificate.reference()).isEqualTo(detail.reference());
        assertThat(certificate.documentReference()).isEqualTo("ISL 2026 CC 004417");
        assertThat(certificate.countryOfExport()).isEqualTo(detail.countryOfExport());
        assertThat(certificate.arrival()).isEqualTo(
            new CatchCertificateResponse.ArrivalPortAndDate("Grimsby", "2026-11-30"));
        assertThat(certificate.transport()).isEqualTo(new CatchCertificateResponse.CertificateTransport(
            "VESSEL", "NORDIC STAR", "9876543", List.of("MSCU1102101"), "BL-ISL-2026-0318"));
        assertThat(certificate.exporter().name()).isEqualTo("Nordic Catch ehf");
        assertThat(certificate.exporter().address().townOrCity()).isEqualTo("Akureyri");
        assertThat(certificate.importer().name()).isEqualTo(detail.importer().name());
        assertThat(certificate.importer().eori()).isEqualTo(detail.importer().eori());
        assertThat(certificate.importer().email()).isEqualTo("imports@nesi.example");
        assertThat(certificate.importer().phone()).isEqualTo("+44 1472 000000");
        assertThat(certificate.importer().contactName()).isEqualTo("Jamie Example");
        assertThat(certificate.importer().address().postcode()).isEqualTo("DN37 9TU");
        assertThat(certificate.agent()).isEqualTo(new CatchCertificateResponse.PartyDetails(
            "Example Customs Agents Ltd", "Sam Agent", "GB555666777000", "agent@example.org", "+44 1394 000000",
            new CatchCertificateResponse.Address(null, null, "Felixstowe", null, null, null)));
        assertThat(certificate.commodities()).containsExactly(new CatchCertificateResponse.CertificateCommodity(
            "03024400", "Mackerel, fresh or chilled", 2000.0, 1900.0, List.of(
                new CatchCertificateResponse.CertificateSpecies(
                    "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0))));
    }

    @Test
    void patchesArrivalAndPreservesTransport() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);

        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(arrivalBody("FELIXSTOWE", "2027-06-15", "14:30")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("VESSEL"))
            .andExpect(jsonPath("$.notification.arrival.portOfEntry").value("FELIXSTOWE"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalDate").value("2027-06-15"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalTime").value("14:30"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalAt").value("2027-06-15T13:30:00Z"))
            .andExpect(jsonPath("$.notification.arrival.borderControlPost").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        assertAggregate(patched);

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(read)).isEqualTo(mapper.readTree(patched));

        var arrival = mongoTemplate.getCollection("notifications").find(new org.bson.Document("_id", id)).first()
            .get("notification", org.bson.Document.class).get("arrival", org.bson.Document.class);
        assertThat(arrival).containsEntry("expectedArrivalDate", "2027-06-15")
            .containsEntry("expectedArrivalTime", "14:30")
            .containsEntry("expectedArrivalAt", Date.from(Instant.parse("2027-06-15T13:30:00Z")));
    }

    @Test
    void patchesRestOfWorldCountryAndChedReference() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);

        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{
                      "countryOfExport":"NO","ched":{"reference":"CHEDP.GB.2026.1234567"},
                      "arrival":{"portOfEntry":"FELIXSTOWE","expectedArrivalDate":"2027-06-15",
                        "expectedArrivalTime":"14:30"}}}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("VESSEL"))
            .andExpect(jsonPath("$.notification.countryOfExport").value("NO"))
            .andExpect(jsonPath("$.notification.exportRegion").value("REST_OF_WORLD"))
            .andExpect(jsonPath("$.notification.ched.reference").value("CHEDP.GB.2026.1234567"))
            .andExpect(jsonPath("$.notification.arrival.portOfEntry").value("FELIXSTOWE"))
            .andReturn().getResponse().getContentAsString();
        assertAggregate(patched);

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(new ObjectMapper().readTree(read)).isEqualTo(new ObjectMapper().readTree(patched));

        var stored = mongoTemplate.getCollection("notifications").find(new org.bson.Document("_id", id)).first();
        var notification = stored.get("notification", org.bson.Document.class);
        assertThat(notification).containsEntry("countryOfExport", "NO")
            .containsEntry("exportRegion", "REST_OF_WORLD");
        assertThat(notification.get("ched", org.bson.Document.class))
            .containsEntry("reference", "CHEDP.GB.2026.1234567");
    }

    @Test
    void changingToAnEuCountryRemovesTheStoredChedReference() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{
                      "countryOfExport":"NO","ched":{"reference":"CHEDP.GB.2026.1234567"}}}
                    """))
            .andExpect(status().isOk());

        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{"countryOfExport":"FR"}}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.countryOfExport").value("FR"))
            .andExpect(jsonPath("$.notification.exportRegion").value("EU"))
            .andExpect(jsonPath("$.notification.ched").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        assertAggregate(patched);

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.ched").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        assertThat(new ObjectMapper().readTree(read)).isEqualTo(new ObjectMapper().readTree(patched));

        var stored = mongoTemplate.getCollection("notifications").find(new org.bson.Document("_id", id)).first();
        var notification = stored.get("notification", org.bson.Document.class);
        assertThat(notification).containsEntry("countryOfExport", "FR").containsEntry("exportRegion", "EU")
            .doesNotContainKey("ched");
    }

    @Test
    void patchesCommoditiesAndReadsBackReferenceNamesAndDeclaredWeights() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        String submitted = """
            [{
              "commodityCode":"03024400","description":"Client description",
              "species":[
                {"speciesCode":"MAC","commonName":"Client common name","scientificName":"Client scientific name",
                 "netWeightKg":12.5,"netFisheryProductWeightKg":10.25},
                {"speciesCode":"MAS","netWeightKg":2.25}
              ],
              "totalNetWeightKg":14.75,"totalNetFisheryProductWeightKg":10.25
            }]
            """;

        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(commoditiesPatch(submitted)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("VESSEL"))
            .andReturn().getResponse().getContentAsString();
        assertAggregate(patched);

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertAggregate(read);

        var mapper = new ObjectMapper();
        var persisted = mapper.readTree(read);
        assertThat(persisted.at("/notification/commodities")).isEqualTo(mapper.readTree("""
            [{
              "commodityCode":"03024400","description":"Mackerel",
              "species":[
                {"speciesCode":"MAC","commonName":"Atlantic mackerel","scientificName":"Scomber scombrus",
                 "netWeightKg":12.5,"netFisheryProductWeightKg":10.25},
                {"speciesCode":"MAS","commonName":"Chub mackerel","scientificName":"Scomber japonicus",
                 "netWeightKg":2.25}
              ],
              "totalNetWeightKg":14.75,"totalNetFisheryProductWeightKg":10.25
            }]
            """));
        assertThat(persisted).isEqualTo(mapper.readTree(patched));
    }

    @Test
    void savesSpeciesWhenReferenceDataHasNoScientificName() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        String submitted = """
            [{"commodityCode":"03025100",
              "species":[{"speciesCode":"COD","scientificName":"Client scientific name","netWeightKg":300.0}],
              "totalNetWeightKg":300.0}]
            """;
        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(commoditiesPatch(submitted)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        var saved = mapper.readTree(read);
        assertThat(saved.at("/notification/commodities")).isEqualTo(mapper.readTree("""
            [{"commodityCode":"03025100","description":"Fresh cod",
              "species":[{"speciesCode":"COD","commonName":"Atlantic cod","netWeightKg":300.0}],
              "totalNetWeightKg":300.0}]
            """));
        assertThat(saved).isEqualTo(mapper.readTree(patched));
        assertAggregate(read);

        var stored = mongoTemplate.getCollection("notifications").find(new Document("_id", id)).first();
        var species = stored.get("notification", Document.class).getList("commodities", Document.class)
            .getFirst().getList("species", Document.class).getFirst();
        assertThat(species).doesNotContainKey("scientificName");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidCommodityUpdates")
    void rejectsInvalidCommodityUpdateWithoutChangingNotification(
        String scenario, String commodities, String errorPath) throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        String original = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(commoditiesPatch("[" + salmonCommodity("03021400", salmonSpecies("SAL", 456), 456) + "]")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        var rejected = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{
                      "transport":{"mode":"AIR_FREIGHT"},"commodities":%s}}
                    """.formatted(commodities)))
            .andReturn().getResponse();
        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        var errors = mapper.readTree(rejected.getContentAsString()).path("errors");
        var actual = mapper.readTree(read);
        var expected = mapper.readTree(original);
        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(rejected.getStatus()).as("PATCH status").isEqualTo(400);
            softly.assertThat(errors.has(errorPath)).as("validation error at %s", errorPath).isTrue();
            softly.assertThat(actual).as("notification after rejected PATCH").isEqualTo(expected);
        });
    }

    private static Stream<Arguments> invalidCommodityUpdates() {
        String salmon = salmonCommodity("03021400", salmonSpecies("SAL", 456), 456);
        return Stream.of(
            Arguments.of("unknown commodity", "[" + salmonCommodity("00000000", salmonSpecies("SAL", 456), 456) + "]",
                "notification.commodities[0].commodityCode"),
            Arguments.of("unknown species", "[" + salmonCommodity("03021400", salmonSpecies("ZZQ", 456), 456) + "]",
                "notification.commodities[0].species[0].speciesCode"),
            Arguments.of("valid species followed by an invalid one",
                "[" + salmonCommodity("03021400", salmonSpecies("SAL", 100) + "," + salmonSpecies("ZZQ", 123), 223) + "]",
                "notification.commodities[0].species[1].speciesCode"),
            Arguments.of("species listed only for another commodity", "[" + salmonCommodity("03021400", """
                {"speciesCode":"YFM","commonName":"Corkwing wrasse","scientificName":"Symphodus melops",
                 "netWeightKg":456}
                """, 456) + "]", "notification.commodities[0].species[0].speciesCode"),
            Arguments.of("duplicate species",
                "[" + salmonCommodity("03021400", salmonSpecies("SAL", 456) + "," + salmonSpecies("SAL", 123), 579) + "]",
                "notification.commodities[0].species[1].speciesCode"),
            Arguments.of("duplicate species with mixed case and spaces",
                "[" + salmonCommodity("03021400", salmonSpecies("SAL", 456) + "," + salmonSpecies(" sal ", 123), 579) + "]",
                "notification.commodities[0].species[1].speciesCode"),
            Arguments.of("duplicate commodity in separate rows", "[" + salmon + ","
                + salmonCommodity(" 03021400 ", salmonSpecies("SAL", 123), 123) + "]",
                "notification.commodities[1].commodityCode"),
            Arguments.of("valid commodity followed by an invalid one", "[" + salmon + ","
                + salmonCommodity("00000000", salmonSpecies("SAL", 123), 123) + "]",
                "notification.commodities[1].commodityCode"));
    }

    private static String salmonSpecies(String code, int weight) {
        return """
            {"speciesCode":"%s","commonName":"Atlantic salmon","scientificName":"Salmo salar","netWeightKg":%d}
            """.formatted(code, weight);
    }

    private static String salmonCommodity(String commodityCode, String species, int totalWeight) {
        return """
            {"commodityCode":"%s","description":"Atlantic salmon","species":[%s],"totalNetWeightKg":%d}
            """.formatted(commodityCode, species, totalWeight);
    }

    private static String commoditiesPatch(String commodities) {
        return """
            {"organisationId":"represented-importer","notification":{"commodities":%s}}
            """.formatted(commodities);
    }

    @Test
    void canonicalCreationRetainsOriginalRequestAndBsonMappingOnReload() throws Exception {
        String id = UUID.randomUUID().toString();
        String originalRequest = body("AIR_FREIGHT");
        mockMvc.perform(ownedRead(id)).andExpect(status().isNotFound());
        String created = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(originalRequest))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.notification.transport.mode").value("AIR_FREIGHT"))
            .andReturn().getResponse().getContentAsString();
        assertAggregate(created);

        var stored = mongoTemplate.getCollection("notifications").find(new org.bson.Document("_id", id)).first();
        assertThat(stored).isNotNull();
        assertThat(stored.get("createdAt")).isInstanceOf(Date.class);
        assertThat(stored).containsEntry("updatedAt", stored.get("createdAt"));
        assertThat(stored.get("notification", org.bson.Document.class)
            .get("transport", org.bson.Document.class)).containsEntry("mode", "AIR_FREIGHT");
        assertThat(stored.get("creationRequest", org.bson.Document.class))
            .isEqualTo(org.bson.Document.parse(originalRequest));
        assertThat(stored).doesNotContainKeys("transportMethod", "creationTransportMethod", "creationTransportMode");

        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        String replay = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(originalRequest))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(read)).isEqualTo(mapper.readTree(created));
        assertThat(mapper.readTree(replay)).isEqualTo(mapper.readTree(created));
        assertAggregate(read);
        assertAggregate(replay);
    }

    @Test
    void combinedPatchOverwritesArrivalAndKeepsBorderControlPost() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(arrivalBody("FELIXSTOWE", "2027-06-15", "14:30")))
            .andExpect(status().isOk());
        mongoTemplate.getCollection("notifications").updateOne(new org.bson.Document("_id", id),
            new org.bson.Document("$set", new org.bson.Document("notification.arrival.borderControlPost",
                "FELIXSTOWE-BCP")));

        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"represented-importer","notification":{
                      "transport":{"mode":"AIR_FREIGHT"},
                      "arrival":{"portOfEntry":"HEATHROW","expectedArrivalDate":"2026-12-24","expectedArrivalTime":"23:15"}}}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("AIR_FREIGHT"))
            .andExpect(jsonPath("$.notification.arrival.portOfEntry").value("HEATHROW"))
            .andExpect(jsonPath("$.notification.arrival.borderControlPost").value("FELIXSTOWE-BCP"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalDate").value("2026-12-24"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalTime").value("23:15"))
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalAt").value("2026-12-24T23:15:00Z"))
            .andReturn().getResponse().getContentAsString();
        assertAggregate(patched);
        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(read)).isEqualTo(mapper.readTree(patched));
    }

    @Test
    void pastArrivalIsRejectedWithoutChangingTheDraft() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        String before = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(arrivalBody("FELIXSTOWE", "2026-10-31", "23:59")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.arrival.expectedArrivalTime']").exists());

        String after = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(after)).isEqualTo(mapper.readTree(before));

        // Exactly the fixed clock's instant is not in the past, which also shows the validator uses that clock.
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(arrivalBody("FELIXSTOWE", "2026-11-01", "00:00")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalAt").value("2026-11-01T00:00:00Z"));
    }

    @Test
    void arrivalTimeRepeatedByUkClocksGoingBackUsesTheEarlierInstant() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(create(id)).isEqualTo(201);
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(arrivalBody("FELIXSTOWE", "2027-10-31", "01:30")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.arrival.expectedArrivalAt").value("2027-10-31T00:30:00Z"));
    }

    @Test
    void patchesOnlyModeAndPreservesFullNotificationContent() throws Exception {
        String id = UUID.randomUUID().toString();
        String created = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("VESSEL")))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var additions = org.bson.Document.parse("""
            {
              "importerOrganisationId":"represented-importer",
              "createdBy":{"userId":"test-user","actingAs":"IMPORTER"},
              "concurrencyToken":0,
              "notification":{
                "transport":{
                  "mode":"VESSEL","vesselName":"TEST VESSEL","imoNumber":"9876543",
                  "flightNumber":"TEST123","vehicleRegistration":"TEST REG",
                  "containerNumbers":["MSCU1102101"],"transportDocumentReference":"BL-TEST"
                },
                "arrival":{
                  "portOfEntry":"FELIXSTOWE","borderControlPost":"FELIXSTOWE-BCP",
                  "expectedArrivalDate":"2026-11-30","expectedArrivalTime":"06:00",
                  "expectedArrivalAt":"2026-11-30T06:00:00Z"
                },
                "landingType":"CONTAINERISED","countryOfExport":"IS","exportRegion":"REST_OF_WORLD",
                "ched":{"reference":"CHEDP.GB.2026.1234567"},
                "commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","netWeightKg":12.5}],
                  "totalNetWeightKg":12.5
                }],
                "importer":{"name":"Test importer","address":{"countryCode":"GB","townOrCity":"Test town"}},
                "agent":{"name":"Test agent"},"responsibleParty":"IMPORTER",
                "exporter":{"name":"Test exporter"},
                "documents":[{"documentId":"doc-1","documentType":"ADDITIONAL","reviewStatus":"NEEDS_REVIEW"}],
                "declaration":{"optionVersion":"test-v1","statements":[{"code":"TEST","accepted":false}]}
              },
              "fieldProvenance":[{
                "path":"transport.vesselName","source":"EXTRACTED","documentId":"doc-1",
                "confidence":0.5,"originalValue":null,"changedAt":"2026-11-23T20:00:00Z"
              }]
            }
            """);
        var mapper = new ObjectMapper();
        ObjectNode expected = mapper.readValue(created, ObjectNode.class);
        expected.setAll(mapper.readValue(additions.toJson(), ObjectNode.class));
        ((ObjectNode) expected.path("notification").path("transport")).put("mode", "AIR_FREIGHT");
        additions.get("notification", org.bson.Document.class).get("arrival", org.bson.Document.class)
            .put("expectedArrivalAt", Date.from(Instant.parse("2026-11-30T06:00:00Z")));
        mongoTemplate.getCollection("notifications").updateOne(new org.bson.Document("_id", id),
            new org.bson.Document("$set", additions));
        Instant previousSaveTime = Instant.parse(expected.path("updatedAt").asText());

        for (int save = 0; save < 2; save++) {
            String patched = mockMvc.perform(patch("/notifications/{id}", id)
                    .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            var actual = mapper.readTree(patched);
            Instant saveTime = Instant.parse(actual.path("updatedAt").asText());
            assertThat(saveTime).isAfterOrEqualTo(previousSaveTime);
            expected.set("updatedAt", actual.path("updatedAt"));
            expected.put("concurrencyToken", save + 1);
            assertThat(actual).isEqualTo(expected);
            assertAggregate(patched);
            String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            assertThat(mapper.readTree(read)).isEqualTo(expected);
            previousSaveTime = saveTime;
        }
    }

    @Test
    void patchRejectsNonDraftWithoutDeserializingItsStatus() throws Exception {
        String id = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
            .andExpect(status().isCreated());
        var collection = mongoTemplate.getCollection("notifications");
        var identity = new org.bson.Document("_id", id);
        collection.updateOne(identity, new org.bson.Document("$set", new org.bson.Document("status", "SUBMITTED")));
        var stored = collection.find(identity).first();

        mockMvc.perform(patch("/notifications/{id}", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("ROAD_VEHICLE")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Resource Conflict"));
        assertThat(collection.find(identity).first()).isEqualTo(stored);
    }

    @Test
    void firstSaveReplayAndUpdatesPreserveReferenceAndOrganisation(CapturedOutput output) throws Exception {
        double createdBefore = meterRegistry.counter("notification_created").count();
        double updatedBefore = meterRegistry.counter("notification_updated").count();
        String id = UUID.randomUUID().toString();
        String traceId = UUID.randomUUID().toString();
        String response = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .header("x-cdp-request-id", traceId).contentType(MediaType.APPLICATION_JSON)
                .content(body("VESSEL")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.status").value("DRAFT"))
            .andExpect(jsonPath("$.organisationId").value("represented-importer"))
            .andExpect(jsonPath("$.createdAt").isString())
            .andExpect(jsonPath("$.updatedAt").isString())
            .andExpect(jsonPath("$.createdBy").doesNotExist())
            .andExpect(jsonPath("$.updatedBy").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String reference = JsonPath.read(response, "$.reference");
        String createdAt = JsonPath.read(response, "$.createdAt");
        assertThat(Instant.parse(JsonPath.read(response, "$.updatedAt"))).isEqualTo(Instant.parse(createdAt));
        assertThat(reference).matches("GBN-FIS-\\d{2}-[0-9A-Z]{5}");
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("VESSEL")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.reference").value(reference))
            .andExpect(jsonPath("$.createdAt").value(createdAt))
            .andExpect(jsonPath("$.updatedAt").value(createdAt));
        Instant previousUpdatedAt = Instant.parse(createdAt);
        mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value(reference))
            .andExpect(jsonPath("$.notification.transport.mode").value("VESSEL"));
        for (String mode : new String[]{"AIR_FREIGHT", "ROAD_VEHICLE"}) {
            String updatedResponse = mockMvc.perform(patch("/notifications/{id}", id)
                    .contentType(MediaType.APPLICATION_JSON).content(body(mode)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reference").value(reference))
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.notification.transport.mode").value(mode))
                .andExpect(jsonPath("$.createdAt").value(createdAt))
                .andReturn().getResponse().getContentAsString();
            Instant updatedAt = Instant.parse(JsonPath.read(updatedResponse, "$.updatedAt"));
            assertThat(updatedAt).isAfterOrEqualTo(previousUpdatedAt);
            assertThat(repository.findById(id).orElseThrow().getUpdatedAt()).isEqualTo(updatedAt);
            assertAggregate(updatedResponse);
            previousUpdatedAt = updatedAt;
        }
        assertThat(counterValue("notification_created")).isEqualTo(createdBefore + 1);
        assertThat(counterValue("notification_updated")).isEqualTo(updatedBefore + 2);
        mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("ROAD_VEHICLE"));
        var stored = mongoTemplate.getCollection("notifications").find(new org.bson.Document("_id", id)).first();
        assertThat(stored).isNotNull();
        assertThat(stored.keySet()).contains("_id", "reference", "status", "organisationId",
            "createdAt", "updatedAt", "notification", "creationRequest")
            .doesNotContain("transportMethod", "creationTransportMethod", "createdBy", "updatedBy", "created", "name", "value");
        assertThat(stored).containsEntry("createdAt", Date.from(Instant.parse(createdAt)));
        assertThat(stored.get("updatedAt")).isInstanceOf(Date.class);
        assertThat(output.toString()).contains(traceId).contains("Created draft notification");

        NotificationAggregate duplicate = repository.findById(id).orElseThrow();
        duplicate.setId(UUID.randomUUID().toString());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> repository.insert(duplicate))
            .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void concurrentIdenticalFirstSavesCreateOneDraft() {
        String id = UUID.randomUUID().toString();
        var first = CompletableFuture.supplyAsync(() -> create(id));
        var second = CompletableFuture.supplyAsync(() -> create(id));
        assertThat(new int[]{first.join(), second.join()}).containsExactlyInAnyOrder(201, 200);
        assertThat(repository.findById(id)).isPresent();
        assertThat(mongoTemplate.getCollection("notifications").countDocuments(new org.bson.Document("_id", id)))
            .isEqualTo(1);
    }

    @Test
    void rejectsInvalidInputConflictingReplayAndOrganisationReassignment() throws Exception {
        String id = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":\"\",\"notification\":{\"transport\":{}}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.transport.mode']").exists());
        assertThat(repository.findById(id)).isEmpty();
        assertThat(create(id)).isEqualTo(201);
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("ROAD_VEHICLE")))
            .andExpect(status().isConflict());
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":\"another\",\"notification\":{\"transport\":{\"mode\":\"ROAD_VEHICLE\"}}}"))
            .andExpect(status().isConflict());
        UUID missing = UUID.randomUUID();
        mockMvc.perform(patch("/notifications/{id}", missing).contentType(MediaType.APPLICATION_JSON)
                .content(body("ROAD_VEHICLE"))).andExpect(status().isNotFound());
        mockMvc.perform(ownedRead(missing.toString())).andExpect(status().isNotFound());
        mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.organisationId").value("represented-importer"))
            .andExpect(jsonPath("$.notification.transport.mode").value("VESSEL"));
    }

    @Test
    void replayAfterUpdateMatchesOriginalCreationRequest() throws Exception {
        String id = UUID.randomUUID().toString();
        String created = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String patched = mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(body("ROAD_VEHICLE")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        String replay = mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("AIR_FREIGHT"))
            .andExpect(jsonPath("$.updatedAt").value((String) JsonPath.read(created, "$.createdAt")))
            .andExpect(jsonPath("$.creationRequest").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(replay)).isEqualTo(mapper.readTree(created));
        assertAggregate(replay);
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("ROAD_VEHICLE")))
            .andExpect(status().isConflict());
        String read = mockMvc.perform(ownedRead(id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.notification.transport.mode").value("ROAD_VEHICLE"))
            .andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(read)).isEqualTo(mapper.readTree(patched));
        assertAggregate(read);
    }

    @Test
    void rejectsNonStringOrganisationIdOnCreateAndUpdate() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String organisationId : new String[]{"123", "true"}) {
            String invalid = "{\"organisationId\":" + organisationId
                + ",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}";
            mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid))
                .andExpect(status().isBadRequest());
            mockMvc.perform(patch("/notifications/{id}", id)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid))
                .andExpect(status().isBadRequest());
        }
        assertThat(repository.findById(id)).isEmpty();
    }

    @Test
    void rejectsNonCanonicalUuidsAndTrailingJsonBeforePersistence() throws Exception {
        String shortForm = "1-1-1-1-1";
        mockMvc.perform(post("/notifications").header("Idempotency-Key", shortForm)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
            .andExpect(status().isBadRequest());
        mockMvc.perform(ownedRead(shortForm)).andExpect(status().isBadRequest());
        mockMvc.perform(patch("/notifications/{id}", shortForm)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT")))
            .andExpect(status().isBadRequest());
        assertThat(repository.findById("00000001-0001-0001-0001-000000000001")).isEmpty();

        String id = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("AIR_FREIGHT") + " trailing"))
            .andExpect(status().isBadRequest());
        assertThat(repository.findById(id)).isEmpty();
    }

    private int create(String id) {
        try {
            return mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body("VESSEL")))
                .andReturn().getResponse().getStatus();
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to perform test request", exception);
        }
    }

    private String createCompleteDraft() throws Exception {
        return createCompleteDraft("IS");
    }

    private String createCompleteDraft(String country) throws Exception {
        return createCompleteDraft(country, "represented-importer", body("AIR_FREIGHT"));
    }

    private String createCompleteDraft(String country, String owner, String creationBody) throws Exception {
        String id = UUID.randomUUID().toString();
        mockMvc.perform(post("/notifications").header("Idempotency-Key", id)
            .contentType(MediaType.APPLICATION_JSON).content(creationBody)).andExpect(status().isCreated());
        String ched = country.equals("IS") ? """
            , "ched": {"reference": "CHEDP.GB.2026.1234567"}
            """ : "";
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
            {
              "organisationId": "%s",
              "notification": {
                "arrival": {"portOfEntry": "FELIXSTOWE", "expectedArrivalDate": "2026-11-30",
                  "expectedArrivalTime": "06:00"},
                "countryOfExport": "%s"%s
              }
            }
            """.formatted(owner, country, ched))).andExpect(status().isOk())
            .andExpect(jsonPath("$.concurrencyToken").value(1));
        mockMvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
            {
              "organisationId": "%s",
              "notification": {
                "commodities": [{
                  "commodityCode": "03024400", "description": "Mackerel", "totalNetWeightKg": 12.5,
                  "species": [{"speciesCode": "MAC", "commonName": "Atlantic mackerel",
                    "scientificName": "Scomber scombrus", "netWeightKg": 12.5}]
                }]
              }
            }
            """.formatted(owner))).andExpect(status().isOk()).andExpect(jsonPath("$.concurrencyToken").value(2));
        return id;
    }

    private MockHttpServletRequestBuilder ownedRead(String id) {
        return get("/notifications/{id}", id).header("X-Organisation-Id", "represented-importer");
    }

    private JsonNode readNotification(String id) throws Exception {
        return readNotification(id, "represented-importer");
    }

    private JsonNode readNotification(String id, String organisation) throws Exception {
        String json = mockMvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", organisation))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(json);
    }

    private MockHttpServletRequestBuilder submit(String id, int version) {
        return post("/notifications/{id}/submit", id).contentType(MediaType.APPLICATION_JSON)
            .content(submissionBody(version));
    }

    private String submissionBody(int version) {
        return """
                {
                  "organisationId":"represented-importer",
                  "acceptedByUserId":"test-signer",
                  "importer":{"name":"North Quay Seafood Ltd","email":"north-quay-seafood@example.com"},
                  "concurrencyToken":%d,
                  "declaration":{
                    "optionVersion":"v1",
                    "statements":[{"code":"IMPORT_NOTIFICATION_DECLARATION","accepted":true}]
                  }
                }
                """.formatted(version);
    }

    private ObjectNode agentSubmissionBody(int version) throws Exception {
        var body = (ObjectNode) new ObjectMapper().readTree(submissionBody(version));
        body.remove("importer");
        return body.put("agentName", "Harbourgate Customs Services Ltd")
            .put("agentEmail", "harbourgate-customs-services@example.com");
    }

    private String body(String mode) {
        return "{\"organisationId\":\"represented-importer\",\"notification\":{\"transport\":{\"mode\":\"" + mode + "\"}}}";
    }

    private String arrivalBody(String port, String date, String time) {
        return "{\"organisationId\":\"represented-importer\",\"notification\":{\"arrival\":{\"portOfEntry\":\""
            + port + "\",\"expectedArrivalDate\":\"" + date + "\",\"expectedArrivalTime\":\"" + time + "\"}}}";
    }

    private double counterValue(String name) {
        var counter = meterRegistry.find(name).counter();
        assertThat(counter).as("%s must be enabled by the metrics allowlist", name).isNotNull();
        return counter.count();
    }
}
