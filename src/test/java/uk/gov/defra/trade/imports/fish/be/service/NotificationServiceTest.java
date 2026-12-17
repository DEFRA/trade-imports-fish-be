package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import uk.gov.defra.trade.imports.fish.be.controller.dto.ArrivalFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ChedFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CommodityFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.PatchNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SaveNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SpeciesFields;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.ExportRegion;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-16T16:00:00.123Z");
    @Mock private NotificationRepository repository;
    @Mock private ReferenceNumberGenerator generator;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private CommodityReferenceData commodityReferenceData;
    private NotificationService service;
    private SimpleMeterRegistry meterRegistry;
    private final UUID id = UUID.randomUUID();
    private final SaveNotificationRequest request = request("importer", TransportMode.AIR_FREIGHT);
    private final PatchNotificationRequest patchRequest = new PatchNotificationRequest("importer",
        new NotificationFields(
            new SaveNotificationRequest.TransportFields(TransportMode.AIR_FREIGHT), null));

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        service = new NotificationService(repository, generator, mongoTemplate, meterRegistry,
            Clock.fixed(NOW, ZoneOffset.UTC), commodityReferenceData);
    }

    @AfterEach
    void tearDown() {
        meterRegistry.close();
    }

    @Test
    void createsMinimalDraftWithServerOwnedFields() {
        when(generator.generate()).thenReturn("GBN-FIS-26-AXN04");
        when(repository.insert(any(NotificationAggregate.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var result = service.create(id, request);
        assertThat(result.created()).isTrue();
        assertThat(result.notification()).isEqualTo(notificationAggregate());
    }

    @Test
    void replayKeepsIdentityWithoutAnotherInsert() {
        Instant originalTime = NOW.minusSeconds(60);
        NotificationAggregate existing = notificationAggregate();
        existing.setCreatedAt(originalTime);
        existing.setUpdatedAt(originalTime);
        when(repository.findById(id.toString())).thenReturn(Optional.of(existing));
        var result = service.create(id, request);
        assertThat(result.created()).isFalse();
        assertThat(result.notification().getReference()).isEqualTo("GBN-FIS-26-AXN04");
        assertThat(result.notification().getCreatedAt()).isEqualTo(originalTime);
        assertThat(result.notification().getUpdatedAt()).isEqualTo(originalTime);
        verify(repository, never()).insert(any(NotificationAggregate.class));
    }

    @Test
    void rejectsReplayWithDifferentOrganisationOrTransport() {
        when(repository.findById(id.toString())).thenReturn(Optional.of(notificationAggregate()));
        var differentOrganisation = request("another", TransportMode.AIR_FREIGHT);
        var differentTransport = request("importer", TransportMode.ROAD_VEHICLE);
        assertThatThrownBy(() -> service.create(id, differentOrganisation))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.create(id, differentTransport))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void replayAfterUpdateIsValidatedAgainstAndReturnsOriginalCreation() {
        NotificationAggregate updated = notificationAggregate();
        updated.setNotification(new Notification(new Notification.Transport(TransportMode.ROAD_VEHICLE)));
        updated.setUpdatedAt(NOW.plusSeconds(60));
        when(repository.findById(id.toString())).thenReturn(Optional.of(updated));

        var result = service.create(id, request);
        assertThat(result.created()).isFalse();
        assertThat(result.notification()).isEqualTo(notificationAggregate());

        var updatedPayload = request("importer", TransportMode.ROAD_VEHICLE);
        assertThatThrownBy(() -> service.create(id, updatedPayload))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void concurrentCreationReturnsTheWinningDraft() {
        when(repository.findById(id.toString()))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(notificationAggregate()));
        when(generator.generate()).thenReturn("GBN-FIS-26-OTHER");
        when(repository.insert(any(NotificationAggregate.class))).thenThrow(new DuplicateKeyException("duplicate id"));
        var result = service.create(id, request);
        assertThat(result.created()).isFalse();
        assertThat(result.notification().getReference()).isEqualTo("GBN-FIS-26-AXN04");
    }

    @Test
    void referenceCollisionRetriesWithoutChangingIdentity() {
        when(generator.generate()).thenReturn("GBN-FIS-26-CLASH", "GBN-FIS-26-AXN04");
        when(repository.insert(any(NotificationAggregate.class)))
            .thenThrow(new DuplicateKeyException("duplicate reference"))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(repository.existsByReference("GBN-FIS-26-CLASH")).thenReturn(true);
        var result = service.create(id, request);
        assertThat(result.notification()).isEqualTo(notificationAggregate());
    }

    @Test
    void referenceCollisionRetriesAreBoundedAndOtherDuplicateFailuresPropagate() {
        when(generator.generate()).thenReturn("GBN-FIS-26-CLASH");
        when(repository.insert(any(NotificationAggregate.class))).thenThrow(new DuplicateKeyException("duplicate"));
        when(repository.existsByReference("GBN-FIS-26-CLASH")).thenReturn(true);
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(IllegalStateException.class);
        when(repository.existsByReference("GBN-FIS-26-CLASH")).thenReturn(false);
        assertThatThrownBy(() -> service.create(id, request)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void updateAtomicallyChangesOnlyTransportAndSaveMetadata() {
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());
        assertThat(service.update(id, patchRequest).getReference()).isEqualTo("GBN-FIS-26-AXN04");
        var query = ArgumentCaptor.forClass(Query.class);
        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("_id", id.toString())
            .containsEntry("organisationId", "importer").containsEntry("status", NotificationStatus.DRAFT);
        assertThat(update.getValue().getUpdateObject())
            .containsOnlyKeys("$set", "$currentDate", "$inc");
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsOnlyKeys("notification.transport.mode");
        assertThat(update.getValue().getUpdateObject().get("$currentDate", org.bson.Document.class))
            .containsOnlyKeys("updatedAt").containsEntry("updatedAt", true);
    }

    @Test
    void updateSetsOnlyArrivalWithUkLocalTimeConvertedToInstant() {
        var arrivalRequest = new PatchNotificationRequest("importer",
            new NotificationFields(null,
                new ArrivalFields("FELIXSTOWE", "2027-06-15", "09:05")));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());

        service.update(id, arrivalRequest);

        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsOnlyKeys("notification.arrival.portOfEntry", "notification.arrival.expectedArrivalDate",
                "notification.arrival.expectedArrivalTime", "notification.arrival.expectedArrivalAt")
            .containsEntry("notification.arrival.portOfEntry", "FELIXSTOWE")
            .containsEntry("notification.arrival.expectedArrivalDate", "2027-06-15")
            .containsEntry("notification.arrival.expectedArrivalTime", "09:05")
            .containsEntry("notification.arrival.expectedArrivalAt", Instant.parse("2027-06-15T08:05:00Z"));
    }

    @Test
    void updateSetsOnlyExportDetailsAndChedReferenceForRestOfWorldCountry() {
        var exportRequest = new PatchNotificationRequest("importer",
            new NotificationFields(null, null, "NO",
                new ChedFields("CHEDP.GB.2027.1234567")));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());

        service.update(id, exportRequest);

        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(update.getValue().getUpdateObject()).containsOnlyKeys("$set", "$inc", "$currentDate");
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsOnlyKeys("notification.countryOfExport", "notification.exportRegion", "notification.ched.reference")
            .containsEntry("notification.countryOfExport", "NO")
            .containsEntry("notification.exportRegion", ExportRegion.REST_OF_WORLD)
            .containsEntry("notification.ched.reference", "CHEDP.GB.2027.1234567");
    }

    @Test
    void updateSetsOnlyEuExportDetailsAndRemovesStoredChed() {
        var exportRequest = new PatchNotificationRequest("importer",
            new NotificationFields(null, null, "FR", null));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());

        service.update(id, exportRequest);

        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(update.getValue().getUpdateObject()).containsOnlyKeys("$set", "$unset", "$inc", "$currentDate");
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsOnlyKeys("notification.countryOfExport", "notification.exportRegion")
            .containsEntry("notification.countryOfExport", "FR")
            .containsEntry("notification.exportRegion", ExportRegion.EU);
        assertThat(update.getValue().getUpdateObject().get("$unset", org.bson.Document.class))
            .containsOnlyKeys("notification.ched");
    }

    @Test
    void replayFailsWhenTheStoredDraftHasNoOriginalCreationRequest() {
        NotificationAggregate legacy = new NotificationAggregate();
        legacy.setId(id.toString());
        legacy.setStatus(NotificationStatus.DRAFT);
        legacy.setOrganisationId("importer");
        when(repository.findById(id.toString())).thenReturn(Optional.of(legacy));

        assertThatThrownBy(() -> service.create(id, request))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Notification is missing its original creation request");
        verify(repository, never()).insert(any(NotificationAggregate.class));
    }

    @Test
    void creationTruncatesTimestampToMongoDbMillisecondPrecision() {
        Instant preciseTime = Instant.parse("2026-11-16T16:00:00.123456789Z");
        service = new NotificationService(repository, generator, mongoTemplate, meterRegistry,
            Clock.fixed(preciseTime, ZoneOffset.UTC), commodityReferenceData);
        when(generator.generate()).thenReturn("GBN-FIS-26-AXN04");
        when(repository.insert(any(NotificationAggregate.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var result = service.create(id, request);
        assertThat(result.notification().getCreatedAt()).isEqualTo(NOW);
        assertThat(result.notification().getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void missingUpdateIsNotAnUpsertAndOrganisationMismatchIsConflict() {
        assertThatThrownBy(() -> service.update(id, patchRequest)).isInstanceOf(NotFoundException.class);
        when(repository.existsById(id.toString())).thenReturn(true);
        assertThatThrownBy(() -> service.update(id, patchRequest)).isInstanceOf(ConflictException.class);
        verify(repository, never()).insert(any(NotificationAggregate.class));
    }

    @Test
    void updateAtomicallyChangesCommoditiesAndUpdatedAt() {
        var commodities = List.of(new CommodityFields("03024400",
            List.of(new SpeciesFields("MAC", 1200.0, 1150.0)), 1200.0, 1150.0));
        var resolved = List.of(new Commodity("03024400", "Mackerel, fresh or chilled",
            List.of(new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0)), 1200.0, 1150.0));
        when(commodityReferenceData.resolveSelections(commodities)).thenReturn(resolved);
        var patchRequestWithCommodities = new PatchNotificationRequest("importer",
            new NotificationFields(
                null, null, null, null, commodities));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());
        assertThat(service.update(id, patchRequestWithCommodities).getReference()).isEqualTo("GBN-FIS-26-AXN04");
        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(update.getValue().getUpdateObject())
            .containsOnlyKeys("$set", "$inc", "$currentDate");
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsOnlyKeys("notification.commodities").containsEntry("notification.commodities", resolved);
        assertThat(update.getValue().getUpdateObject().get("$currentDate", org.bson.Document.class))
            .containsOnlyKeys("updatedAt").containsEntry("updatedAt", true);
    }

    @Test
    void updateSavesArrivalExportDetailsAndCommoditiesTogetherWithoutChangingTransport() {
        var commodity = new CommodityFields("03024400", List.of(new SpeciesFields("MAC", 12.5, null)), 12.5, null);
        var resolved = new Commodity("03024400", "Mackerel",
            List.of(new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 12.5, null)), 12.5, null);
        when(commodityReferenceData.resolveSelections(List.of(commodity))).thenReturn(List.of(resolved));
        var patchNotificationRequest = new PatchNotificationRequest("importer", new NotificationFields(
            null, new ArrivalFields("FELIXSTOWE", "2027-07-14", "06:00"),
            "IS", new ChedFields("CHEDP.GB.2027.1234567"), List.of(commodity)));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class))).thenReturn(notificationAggregate());

        service.update(id, patchNotificationRequest);

        var update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class),
            org.mockito.ArgumentMatchers.eq(NotificationAggregate.class));
        assertThat(update.getValue().getUpdateObject()).containsOnlyKeys("$set", "$inc", "$currentDate");
        assertThat(update.getValue().getUpdateObject().get("$set", Document.class))
            .containsExactlyInAnyOrderEntriesOf(new Document()
                .append("notification.arrival.portOfEntry", "FELIXSTOWE")
                .append("notification.arrival.expectedArrivalDate", "2027-07-14")
                .append("notification.arrival.expectedArrivalTime", "06:00")
                .append("notification.arrival.expectedArrivalAt", Instant.parse("2027-07-14T05:00:00Z"))
                .append("notification.countryOfExport", "IS")
                .append("notification.exportRegion", ExportRegion.REST_OF_WORLD)
                .append("notification.ched.reference", "CHEDP.GB.2027.1234567")
                .append("notification.commodities", List.of(resolved)));
    }

    private NotificationAggregate notificationAggregate() {
        return new NotificationAggregate(id.toString(), "GBN-FIS-26-AXN04", NotificationStatus.DRAFT,
            "importer", NOW, NOW, TransportMode.AIR_FREIGHT);
    }

    private SaveNotificationRequest request(String organisationId, TransportMode mode) {
        return new SaveNotificationRequest(organisationId, null, new SaveNotificationRequest.NotificationFields(
            new SaveNotificationRequest.TransportFields(mode)));
    }
}
