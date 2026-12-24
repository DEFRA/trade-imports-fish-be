package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SubmitNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.domain.Arrival;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.ExportRegion;
import uk.gov.defra.trade.imports.fish.be.domain.InspectionStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@ExtendWith(MockitoExtension.class)
class NotificationSubmissionServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-16T16:00:00Z");
    private static final String ORGANISATION = "represented-importer";
    private static final String SIGNER = "test-signer";
    private static final String STATEMENT = "IMPORT_NOTIFICATION_DECLARATION";

    @Mock private MongoTemplate mongoTemplate;
    private NotificationSubmissionService service;
    private final UUID id = UUID.randomUUID();
    private final SubmitNotificationRequest request = new SubmitNotificationRequest(ORGANISATION, SIGNER,
        new SubmitNotificationRequest.Importer("North Quay Seafood Ltd", "north-quay-seafood@example.com"), 2,
        new SubmitNotificationRequest.Declaration("v1", List.of(new SubmitNotificationRequest.Statement(STATEMENT, true))),
        null, null);

    @BeforeEach
    void setUp() {
        var mapper = JsonMapper.builder().addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
        service = new NotificationSubmissionService(mongoTemplate, mapper, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void returnsNotFoundForAMissingNotificationWithoutWriting() {
        assertThatThrownBy(() -> service.submit(id, request)).isInstanceOf(NotFoundException.class);

        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
            any(FindAndModifyOptions.class), eq(NotificationAggregate.class));
    }

    @Test
    void returnsTheStoredSubmissionWhenAnIdenticalRequestWinsTheRace() {
        var winner = submitted();
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(draft(2), winner);

        assertThat(service.submit(id, request)).isSameAs(winner);
    }

    @Test
    void initializesInspectionStatusWhenSubmissionSucceeds() {
        var draft = draft(2);
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class))).thenReturn(draft);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            eq(NotificationAggregate.class))).thenReturn(draft);
        var update = ArgumentCaptor.forClass(Update.class);

        service.submit(id, request);

        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            eq(NotificationAggregate.class));
        assertThat(draft.getInspectionStatus()).isEqualTo(InspectionStatus.IN_PROGRESS);
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsEntry("inspectionStatus", InspectionStatus.IN_PROGRESS);
    }

    @Test
    void rejectsSubmissionOfAnotherOrganisationsDraftWithoutWriting() {
        var otherDraft = draft(2);
        otherDraft.setOrganisationId("another-importer");
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class))).thenReturn(otherDraft);

        assertThatThrownBy(() -> service.submit(id, request)).isInstanceOf(ConflictException.class);
        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
            any(FindAndModifyOptions.class), eq(NotificationAggregate.class));
    }

    @ParameterizedTest
    @EnumSource(ReplayMismatch.class)
    void rejectsAReplayThatDoesNotMatchTheStoredSubmission(ReplayMismatch mismatch) {
        var saved = submitted();
        var declaration = new HashMap<>(saved.getNotification().declaration());
        switch (mismatch) {
            case MISSING_TIMESTAMP -> saved.setSubmittedAt(null);
            case DIFFERENT_ORGANISATION -> saved.setOrganisationId("another-importer");
            case DIFFERENT_VERSION -> saved.setConcurrencyToken(4);
            case MISSING_DECLARATION -> declaration = null;
            case DIFFERENT_SIGNER -> declaration.put("acceptedByUserId", "another-signer");
            case DIFFERENT_OPTION_VERSION -> declaration.put("optionVersion", "previous-version");
            case DIFFERENT_STATEMENTS -> declaration.put("statements", List.of(Map.of("code", STATEMENT, "accepted", false)));
        }
        saved.setNotification(saved.getNotification().withSubmission(saved.getNotification().importer(), declaration));
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class))).thenReturn(saved);

        assertThatThrownBy(() -> service.submit(id, request)).isInstanceOf(ConflictException.class);
        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
            any(FindAndModifyOptions.class), eq(NotificationAggregate.class));
    }

    @Test
    void rejectsSubmissionWhenAnEditWinsTheRace() {
        var edited = draft(3);
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(draft(2), edited);

        assertThatThrownBy(() -> service.submit(id, request))
            .isInstanceOf(ConflictException.class)
            .hasMessage("The draft changed before it could be submitted");
        assertThat(edited.getNotification().declaration()).isNull();
    }

    @Test
    void rejectsSubmissionWhenTheDraftDisappearsBeforeSaving() {
        when(mongoTemplate.findOne(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(draft(2)).thenReturn(null);

        assertThatThrownBy(() -> service.submit(id, request))
            .isInstanceOf(ConflictException.class)
            .hasMessage("The draft changed before it could be submitted");
    }

    @ParameterizedTest
    @CsvSource(value = {
        "{\"required\":[\"ched\"]} | /notification/ched",
        "{\"required\":[\"ched\"],\"minProperties\":1} | /notification",
        "{\"type\":\"object\"} | /notification",
        "{\"required\":[\"ched\",\"exportRegion\"]} | /notification"
    }, delimiter = '|')
    void usesAFieldPointerOnlyWhenTheSchemaUnambiguouslyForbidsOneField(String forbidden, String expectedPath) {
        var schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema("{\"properties\":{\"notification\":{\"not\":" + forbidden + "}}}",
                SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER).build());
        var failures = schema.validate(JsonMapper.builder().build().valueToTree(
            Map.of("notification", Map.of("ched", "reference", "exportRegion", "EU"))));

        assertThat(failures).singleElement()
            .extracting(NotificationSubmissionService::errorPath).isEqualTo(expectedPath);
    }

    private NotificationAggregate submitted() {
        var saved = draft(3);
        var acceptedAt = NOW.minusSeconds(1);
        saved.setStatus(NotificationStatus.SUBMITTED);
        saved.setInspectionStatus(InspectionStatus.IN_PROGRESS);
        saved.setSubmittedAt(acceptedAt);
        saved.setUpdatedAt(acceptedAt);
        saved.setNotification(saved.getNotification().withSubmission(
            Map.of("name", request.importer().name(), "email", request.importer().email()), Map.of(
            "optionVersion", "v1", "acceptedByUserId", SIGNER, "acceptedAt", acceptedAt.toString(),
            "statements", List.of(Map.of("code", STATEMENT, "accepted", true)))));
        return saved;
    }

    private enum ReplayMismatch {
        MISSING_TIMESTAMP, DIFFERENT_ORGANISATION, DIFFERENT_VERSION, MISSING_DECLARATION,
        DIFFERENT_SIGNER, DIFFERENT_OPTION_VERSION, DIFFERENT_STATEMENTS
    }

    private NotificationAggregate draft(int version) {
        var draft = new NotificationAggregate(id.toString(), "GBN-FIS-26-AXN04", NotificationStatus.DRAFT,
            ORGANISATION, NOW.minusSeconds(60), NOW.minusSeconds(10), TransportMode.ROAD_VEHICLE);
        draft.setConcurrencyToken(version);
        draft.setNotification(new Notification(draft.getNotification().transport(),
            Arrival.entered("FELIXSTOWE", "2026-11-30", "06:00"), null, "FR", ExportRegion.EU, null,
            List.of(new Commodity("03024400", "Mackerel",
                List.of(new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 12.5, null)), 12.5, null)),
            null, null, null, null, null, null));
        return draft;
    }
}
