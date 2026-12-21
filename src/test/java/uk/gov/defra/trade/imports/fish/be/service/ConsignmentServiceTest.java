package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListResponse;
import uk.gov.defra.trade.imports.fish.be.domain.Arrival;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.InspectionStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@ExtendWith(MockitoExtension.class)
class ConsignmentServiceTest {
    private static final String REFERENCE = "GBN-FIS-26-AXN04";
    private static final Set<String> GRIMSBY_PORTS = Set.of("GBGSY", "GRIMSBY");

    @Mock private NotificationRepository repository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private DocumentContentService documentContent;
    private ConsignmentService service;

    @BeforeEach
    void setUp() {
        service = new ConsignmentService(repository, mongoTemplate, documentContent);
    }

    @Test
    void findsSubmittedConsignmentsUsingPaginationAndStableOrdering() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(List.of(listedConsignment()));
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(31L);

        var response = service.findAll(GRIMSBY_PORTS, 10, 20);

        assertThat(response.limit()).isEqualTo(10);
        assertThat(response.offset()).isEqualTo(20);
        assertThat(response.total()).isEqualTo(31);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(query.capture(), eq(NotificationAggregate.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("status", NotificationStatus.SUBMITTED);
        Pattern portPattern = (Pattern) query.getValue().getQueryObject()
            .get("notification.arrival.portOfEntry");
        assertThat(portPattern.matcher("\tGbGsY\u00a0").matches()).isTrue();
        assertThat(portPattern.matcher("\u2003Grimsby\u202f").matches()).isTrue();
        assertThat(portPattern.matcher("Port of Grimsby").matches()).isFalse();
        assertThat(portPattern.matcher("GBGSY2").matches()).isFalse();
        assertThat(portPattern.matcher("GB GSY").matches()).isFalse();
        assertThat(portPattern.flags()).isEqualTo(Pattern.CASE_INSENSITIVE);
        assertThat(query.getValue().getSkip()).isEqualTo(20);
        assertThat(query.getValue().getLimit()).isEqualTo(10);
        assertThat(query.getValue().getSortObject())
            .containsEntry("submittedAt", -1)
            .containsEntry("id", -1);
        assertThat(query.getValue().getFieldsObject().keySet()).containsExactlyInAnyOrder(
            "reference", "status", "inspectionStatus", "notification.arrival.portOfEntry",
            "notification.arrival.expectedArrivalAt", "notification.importer.name",
            "notification.countryOfExport", "notification.commodities.commodityCode",
            "notification.commodities.description", "notification.commodities.totalNetWeightKg",
            "notification.commodities.species.speciesCode", "notification.commodities.species.commonName",
            "notification.commodities.species.scientificName", "notification.commodities.species.netWeightKg",
            "notification.documents");
    }

    @Test
    void totalCountsEveryConsignmentAtThePortIgnoringPagination() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class))).thenReturn(List.of());
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(4L);

        service.findAll(GRIMSBY_PORTS, 2, 2);

        ArgumentCaptor<Query> page = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Query> count = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(page.capture(), eq(NotificationAggregate.class));
        verify(mongoTemplate).count(count.capture(), eq(NotificationAggregate.class));
        assertThat(count.getValue().getQueryObject()).isEqualTo(page.getValue().getQueryObject());
        assertThat(page.getValue().getSkip()).isEqualTo(2);
        assertThat(page.getValue().getLimit()).isEqualTo(2);
        assertThat(count.getValue().getSkip()).isZero();
        assertThat(count.getValue().getLimit()).isZero();
    }

    @Test
    void mapsListItemsWithoutFisheryProductWeightsOrUnrequestedFields() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(List.of(listedConsignment()));
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(1L);

        var item = service.findAll(GRIMSBY_PORTS, 10, 0).items().getFirst();

        assertThat(item.reference()).isEqualTo(REFERENCE);
        assertThat(item.status()).isEqualTo("IN_PROGRESS");
        assertThat(item.arrival().portOfEntry()).isEqualTo("Grimsby");
        assertThat(item.arrival().expectedArrivalAt()).isEqualTo(Instant.parse("2026-11-30T06:00:00Z"));
        assertThat(item.importer().name()).isEqualTo("New England Seafood International Ltd");
        assertThat(item.countryOfExport()).isEqualTo("Iceland");
        assertThat(item.commodities()).containsExactly(new ConsignmentListItem.CommodityLine(
            "03024400", "Mackerel, fresh or chilled", 2000.0, List.of(new ConsignmentListItem.SpeciesLine(
                "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0))));
        assertThat(item.documents()).containsExactly(new ConsignmentListItem.DocumentSummary(
            "CC-IS-2026-11021-01", "CATCH_CERTIFICATE", "ISL 2026 CC 004417", "COMPLETE"));
    }

    @ParameterizedTest
    @CsvSource({"GBDVR, UK, United Kingdom", "Dover, NO, Norway", "doVER, Norway, Norway", "gbdvr, ZZ, ZZ"})
    void displaysKnownPortsAndCountriesAndPreservesUnrecognisedCountries(String port, String country, String expected) {
        var stored = new NotificationAggregate();
        stored.setNotification(new Notification(null, new Arrival(port, null, null, null, null), null, country,
            null, null, null, null, null, null, null, null, null));
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(stored));

        var detail = service.findByReference(Set.of("GBDVR", "DOVER"), REFERENCE);

        assertThat(detail.arrival().portOfEntry()).isEqualTo("Dover");
        assertThat(detail.countryOfExport()).isEqualTo(expected);
    }

    @Test
    void sparseRecordsMapToItemsWithAbsentFieldsAsNull() {
        var sparse = new NotificationAggregate();
        sparse.setReference(REFERENCE);
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(List.of(sparse));
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(1L);

        assertThat(service.findAll(GRIMSBY_PORTS, 10, 0).items()).containsExactly(
            new ConsignmentListItem(REFERENCE, null, null, null, null, null, null));
    }

    @Test
    void emptyPageIsAnEmptyListWithTotal() {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class))).thenReturn(List.of());
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(0L);

        assertThat(service.findAll(GRIMSBY_PORTS, 10, 0))
            .isEqualTo(new ConsignmentListResponse(List.of(), 10, 0, 0));
    }

    @Test
    void invalidPaginationIsBadRequest() {
        assertThatThrownBy(() -> service.findAll(GRIMSBY_PORTS, 0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.findAll(GRIMSBY_PORTS, -1, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.findAll(GRIMSBY_PORTS, 10, -1)).isInstanceOf(BadRequestException.class);
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "5, 5", "10, 10", "11, 10", "2147483647, 10"})
    void capsQueryAndResponseAtTenWithoutChangingOffsetOrTotal(int requested, int expected) {
        when(mongoTemplate.find(any(Query.class), eq(NotificationAggregate.class)))
            .thenReturn(List.of(listedConsignment()));
        when(mongoTemplate.count(any(Query.class), eq(NotificationAggregate.class))).thenReturn(46L);

        var response = service.findAll(GRIMSBY_PORTS, requested, 10);

        assertThat(response.limit()).isEqualTo(expected);
        assertThat(response.offset()).isEqualTo(10);
        assertThat(response.total()).isEqualTo(46);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(query.capture(), eq(NotificationAggregate.class));
        assertThat(query.getValue().getLimit()).isEqualTo(expected);
        assertThat(query.getValue().getSkip()).isEqualTo(10);
    }

    @Test
    void onlyTheSubmittedConsignmentsAssignedPortCanReadIt() {
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt(" gbgsy ", null)));

        assertThat(service.findByReference(GRIMSBY_PORTS, REFERENCE).reference()).isNull();
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt(" grimsby ", null)));
        assertThat(service.findByReference(GRIMSBY_PORTS, REFERENCE).documents()).isNull();
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt("GBBRX", null)));
        assertThatThrownBy(() -> service.findByReference(GRIMSBY_PORTS, REFERENCE))
            .isInstanceOf(InspectionForbiddenException.class);
    }

    @Test
    void mapsTheDetailForTheConsignmentPage() {
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(detailedConsignment()));

        var detail = service.findByReference(GRIMSBY_PORTS, REFERENCE);

        assertThat(detail).isEqualTo(new ConsignmentDetailResponse(REFERENCE, "IN_PROGRESS",
            Instant.parse("2026-06-30T23:55:04.236Z"),
            new ConsignmentListItem.ArrivalTiming("Grimsby", Instant.parse("2026-11-30T06:00:00Z")),
            new ConsignmentDetailResponse.PartyIdentity("New England Seafood International Ltd", "GB123456789012"),
            new ConsignmentDetailResponse.TransportSummary("VESSEL", "NORDIC STAR", "9876543",
                List.of("MSCU1102101", "MSCU1102102")),
            "Iceland",
            List.of(new ConsignmentListItem.CommodityLine("03024400", "Mackerel, fresh or chilled", 2000.0,
                List.of(new ConsignmentListItem.SpeciesLine("MAC", "Atlantic mackerel", "Scomber scombrus",
                    1200.0)))),
            List.of(new ConsignmentListItem.DocumentSummary("CC-IS-2026-11021-01", "CATCH_CERTIFICATE",
                "ISL 2026 CC 004417", "COMPLETE"))));
    }

    @Test
    void detailOmitsPartiesAndTransportThatAreNotStored() {
        var stored = consignmentAt("GBGSY", null);
        stored.setReference(REFERENCE);
        stored.setStatus(NotificationStatus.SUBMITTED);
        stored.setInspectionStatus(InspectionStatus.IN_PROGRESS);
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(stored));

        assertThat(service.findByReference(GRIMSBY_PORTS, REFERENCE)).isEqualTo(new ConsignmentDetailResponse(
            REFERENCE, "IN_PROGRESS", null, new ConsignmentListItem.ArrivalTiming("Grimsby", null),
            null, null, null, null, null));
    }

    @Test
    void missingOrUnsubmittedReferenceIsNotFound() {
        when(repository.findDetailByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findByReference(GRIMSBY_PORTS, REFERENCE))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("Consignment not found with reference: " + REFERENCE);
    }

    @Test
    void mapsTheCatchCertificateWithPartyAddressesAndContacts() {
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(certifiedConsignment(" GrImSbY ")));

        var certificate = service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "CC-IS-2026-11021-01");

        assertThat(certificate.reference()).isEqualTo(REFERENCE);
        assertThat(certificate.documentId()).isEqualTo("CC-IS-2026-11021-01");
        assertThat(certificate.documentType()).isEqualTo("CATCH_CERTIFICATE");
        assertThat(certificate.documentReference()).isEqualTo("ISL 2026 CC 004417");
        assertThat(certificate.reviewStatus()).isEqualTo("COMPLETE");
        assertThat(certificate.arrival()).isEqualTo(
            new CatchCertificateResponse.ArrivalPortAndDate("Grimsby", "2026-11-30"));
        assertThat(certificate.transport()).isEqualTo(new CatchCertificateResponse.CertificateTransport(
            "VESSEL", "NORDIC STAR", "9876543", List.of("MSCU1102101"), "BL-ISL-2026-0318"));
        assertThat(certificate.countryOfExport()).isEqualTo("Iceland");
        assertThat(certificate.exporter()).isEqualTo(new CatchCertificateResponse.PartyWithAddress(
            "Nordic Catch ehf", new CatchCertificateResponse.Address(
                "Hafnarbakki 2", null, "Akureyri", null, "600", "Iceland")));
        assertThat(certificate.importer()).isEqualTo(new CatchCertificateResponse.PartyDetails(
            "New England Seafood International Ltd", "Jamie Example", "GB123456789012",
            "imports@nesi.example", "+44 1472 000000", new CatchCertificateResponse.Address(
                "Genesis Way", null, "Healing, Grimsby", null, "DN37 9TU", "United Kingdom")));
        assertThat(certificate.agent()).isEqualTo(new CatchCertificateResponse.PartyDetails(
            "Example Customs Agents Ltd", null, null, null, null, null));
        assertThat(certificate.commodities()).containsExactly(new CatchCertificateResponse.CertificateCommodity(
            "03024400", "Mackerel, fresh or chilled", 2000.0, 1900.0, List.of(
                new CatchCertificateResponse.CertificateSpecies(
                    "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0))));
    }

    @Test
    void certificateOmitsPartiesAndSectionsThatAreNotStored() {
        var stored = consignmentAt("GBGSY", List.of(
            Map.of("documentId", "doc-1", "documentType", "CATCH_CERTIFICATE")));
        stored.setReference(REFERENCE);
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(stored));

        assertThat(service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .isEqualTo(new CatchCertificateResponse(REFERENCE, "doc-1", "CATCH_CERTIFICATE", null, null,
                new CatchCertificateResponse.ArrivalPortAndDate("Grimsby", null), null, null, null, null, null, null));
    }

    @Test
    void onlyACatchCertificateIsReturnedFromTheDocumentRoute() {
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(certifiedConsignment("GBGSY")));

        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "PS-IS-2026-11021-01"))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("Document not found with id: PS-IS-2026-11021-01");
        assertThatThrownBy(() -> service.openCatchCertificate(GRIMSBY_PORTS, REFERENCE, "PS-IS-2026-11021-01"))
            .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(documentContent);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void selectsTheCertificateWhenAnotherDocumentSharesItsId(boolean statementFirst) {
        var statement = Map.<String, Object>of("documentId", "shared", "documentType", "PROCESSING_STATEMENT");
        var certificate = Map.<String, Object>of("documentId", "shared", "documentType", "CATCH_CERTIFICATE",
            "documentReference", "CC-123");
        var documents = statementFirst ? List.of(statement, certificate) : List.of(certificate, statement);
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt("GBGSY", documents)));

        var result = service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "shared");

        assertThat(result.documentType()).isEqualTo("CATCH_CERTIFICATE");
        assertThat(result.documentReference()).isEqualTo("CC-123");
    }

    @Test
    void absentDocumentIsNotFound() {
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt("GBGSY", List.of(Map.of("documentId", "doc-1")))),
                Optional.of(consignmentAt("GBGSY", null)));

        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-9"))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("Document not found with id: doc-9");
        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .isInstanceOf(NotFoundException.class);
    }

    @Test
    void missingOrUnsubmittedConsignmentHidesItsDocuments() {
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .isInstanceOf(NotFoundException.class)
            .hasMessage("Consignment not found with reference: " + REFERENCE);
        assertThatThrownBy(() -> service.openCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(documentContent);
    }

    @Test
    void documentAtAnotherPortIsForbiddenWhetherOrNotItExists() {
        when(repository.findCertificateByReferenceAndStatus(REFERENCE, NotificationStatus.SUBMITTED))
            .thenReturn(Optional.of(consignmentAt(" GBBRX ", List.of(Map.of("documentId", "doc-1")))));

        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .isInstanceOf(InspectionForbiddenException.class);
        assertThatThrownBy(() -> service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-9"))
            .isInstanceOf(InspectionForbiddenException.class);
        assertThatThrownBy(() -> service.openCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-9"))
            .isInstanceOf(InspectionForbiddenException.class);
        verifyNoInteractions(documentContent);
    }

    private static NotificationAggregate certifiedConsignment(String port) {
        var stored = new NotificationAggregate();
        stored.setReference(REFERENCE);
        stored.setStatus(NotificationStatus.SUBMITTED);
        stored.setInspectionStatus(InspectionStatus.IN_PROGRESS);
        stored.setNotification(new Notification(
            new Notification.Transport(TransportMode.VESSEL, "NORDIC STAR", "9876543", null, null,
                List.of("MSCU1102101"), "BL-ISL-2026-0318"),
            new Arrival(port, null, "2026-11-30", null, null),
            null, "IS", null, null,
            List.of(new Commodity("03024400", "Mackerel, fresh or chilled",
                List.of(new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0)),
                2000.0, 1900.0)),
            Map.of("name", "New England Seafood International Ltd", "contactName", "Jamie Example",
                "eori", "GB123456789012", "email", "imports@nesi.example", "phone", "+44 1472 000000",
                "address", Map.of("addressLine1", "Genesis Way", "townOrCity", "Healing, Grimsby",
                    "postcode", "DN37 9TU", "countryCode", "GB"), "organisationId", "internal"),
            Map.of("name", "Example Customs Agents Ltd"), null,
            Map.of("name", "Nordic Catch ehf", "address", Map.of("addressLine1", "Hafnarbakki 2",
                "townOrCity", "Akureyri", "postcode", "600", "countryCode", "IS")),
            List.of(
                Map.of("documentId", "CC-IS-2026-11021-01", "documentType", "CATCH_CERTIFICATE",
                    "documentReference", "ISL 2026 CC 004417", "reviewStatus", "COMPLETE"),
                Map.of("documentId", "PS-IS-2026-11021-01", "documentType", "PROCESSING_STATEMENT")),
            null));
        return stored;
    }

    private static NotificationAggregate listedConsignment() {
        var stored = new NotificationAggregate();
        stored.setReference(REFERENCE);
        stored.setStatus(NotificationStatus.SUBMITTED);
        stored.setInspectionStatus(InspectionStatus.IN_PROGRESS);
        stored.setNotification(new Notification(null,
            new Arrival("GBGSY", null, null, null, Instant.parse("2026-11-30T06:00:00Z")),
            null, "IS", null, null,
            List.of(new Commodity("03024400", "Mackerel, fresh or chilled",
                List.of(new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0)),
                2000.0, 1900.0)),
            Map.of("name", "New England Seafood International Ltd"), null, null, null,
            List.of(Map.of("documentId", "CC-IS-2026-11021-01", "documentType", "CATCH_CERTIFICATE",
                "documentReference", "ISL 2026 CC 004417", "reviewStatus", "COMPLETE")),
            null));
        return stored;
    }

    private static NotificationAggregate detailedConsignment() {
        var stored = listedConsignment();
        stored.setSubmittedAt(Instant.parse("2026-06-30T23:55:04.236Z"));
        var listed = stored.getNotification();
        stored.setNotification(new Notification(
            new Notification.Transport(TransportMode.VESSEL, "NORDIC STAR", "9876543", null, null,
                List.of("MSCU1102101", "MSCU1102102"), null),
            new Arrival("GBGSY", null, null, null, Instant.parse("2026-11-30T06:00:00Z")),
            null, listed.countryOfExport(), null, null, listed.commodities(),
            Map.of("name", "New England Seafood International Ltd", "eori", "GB123456789012",
                "email", "importer@example.test"),
            Map.of("name", "Example Customs Agents Ltd"), null, Map.of("name", "Nordic Catch ehf"),
            listed.documents(), null));
        return stored;
    }

    private static NotificationAggregate consignmentAt(String port, List<Map<String, Object>> documents) {
        var stored = new NotificationAggregate();
        stored.setNotification(new Notification(null, new Arrival(port, null, null, null, null), null, null, null,
            null, null, null, null, null, null, documents, null));
        return stored;
    }
}
