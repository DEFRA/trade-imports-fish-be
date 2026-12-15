package uk.gov.defra.trade.imports.fish.be.profile;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import uk.gov.defra.trade.imports.fish.be.domain.Arrival;
import uk.gov.defra.trade.imports.fish.be.domain.Ched;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentType;
import uk.gov.defra.trade.imports.fish.be.domain.ExportRegion;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;

class GbnFisMapperTest {
    private static final GbnFisPayloadValidator VALIDATOR = new GbnFisPayloadValidator();
    private final GbnFisMapper mapper = new GbnFisMapper();

    @Test
    void mapsAFullNotificationToEveryProfileSlot() {
        ObjectNode payload = mapper.toPayload(aggregate(fullNotification()));

        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
        assertThat(payload.path("$model").asText()).isEqualTo("defra/certificate-internal/1");
        assertThat(payload.path("$type").asText()).isEqualTo("gbn-fis");

        JsonNode document = payload.path("exchangedDocument");
        assertThat(document.path("identifier").asText()).isEqualTo("GBN-FIS-26-M4X9BR");
        assertThat(document.path("notificationStatusCode").asText()).isEqualTo("DRAFT");
        assertThat(document.path("declarationOptionVersion").asText()).isEqualTo("1");
        assertThat(document.at("/firstSignatoryAuthentication/actualDateTime").asText()).isEqualTo("2026-12-08T10:29:00Z");
        assertThat(document.at("/firstSignatoryAuthentication/includedClause/0")).isEqualTo(json("""
            {"identifier":"DECLARATION","content":"ACCEPTED",
             "urlId":"https://refdata.tbc.defra.gov.uk/gbn-fis-declaration-statements"}"""));
        assertThat(document.path("referenceDocument")).isEqualTo(json("""
            [{"typeCode":"CATCH_CERTIFICATE","urlId":"https://refdata.tbc.defra.gov.uk/gbn-fis-document-types",
              "identifier":"ISL 2026 CC 004417","documentId":"CC-1","reviewStatus":"COMPLETE"},
             {"typeCode":"CHED","urlId":"https://refdata.tbc.defra.gov.uk/gbn-fis-document-types",
              "identifier":"CHEDP.GB.2026.1234567"}]"""));

        JsonNode consignment = payload.path("specifiedConsignment");
        assertThat(consignment.path("importer")).isEqualTo(json("""
            {"name":"Importer Ltd","identifier":"GB222333444000",
             "urlId":"https://traces-codelists.ec.europa.eu/eori_number",
             "postalAddress":{"lineOne":"Genesis Way","cityName":"Grimsby","postcodeCode":"DN37 9TU","countryId":"GB"},
             "definedContact":[{"personName":"Jamie Example","emailURIUniversalCommunication":"imports@example.com",
                                "telephoneUniversalCommunication":"+44 1472 000000"}]}"""));
        assertThat(consignment.path("consignorParty")).isEqualTo(json("""
            {"name":"Nordic Catch ehf","postalAddress":{"countryId":"IS"}}"""));
        assertThat(consignment.path("landingType").asText()).isEqualTo("CONTAINERISED");
        assertThat(consignment.path("exportCountry")).isEqualTo(json("{\"code\":{\"value\":\"IS\"}}"));
        assertThat(consignment.path("exportRegion").asText()).isEqualTo("REST_OF_WORLD");
        assertThat(consignment.path("unloadingBaseportLocation")).isEqualTo(json("{\"identifier\":\"FELIXSTOWE\"}"));
        assertThat(consignment.path("borderControlPostLocation")).isEqualTo(json("""
            {"identifier":"FELIXSTOWE-BCP","urlId":"https://refdata.tbc.defra.gov.uk/bcp_reference"}"""));
        assertThat(consignment.path("mainCarriageLogisticsTransportMovement")).isEqualTo(json("""
            [{"modeCode":1,"identifier":"9876543","urlId":"https://traces-codelists.ec.europa.eu/ship_imo_number",
              "vesselName":"NORDIC STAR","transportContractRelatedReferencedDocument":[{"identifier":"BL-ISL-2026-0318"}],
              "arrivalEvent":[{"scheduledOccurrenceDateTime":"2026-12-20T06:00:00Z",
                               "occurrenceLogisticsLocation":{"identifier":"FELIXSTOWE"}}]}]"""));
        assertThat(consignment.path("utilizedLogisticsTransportEquipment"))
            .isEqualTo(json("[{\"identifier\":\"MSCU1102101\"}]"));
        assertThat(consignment.at("/includedConsignmentItem/0/includedTradeLineItem")).isEqualTo(json("""
            [{"sequenceNumeric":1,"description":["Mackerel, fresh or chilled"],"scientificName":"Scomber scombrus",
              "typeCode":"MAC","urlId":"https://refdata.tbc.defra.gov.uk/gbn-fis-species","commonName":"Atlantic mackerel",
              "netWeight":{"value":"1200","unitCode":"KGM"},"netFisheryProductWeight":{"value":"1150.5","unitCode":"KGM"},
              "applicableClassification":[{"systemId":"CN",
                "classCode":{"value":"03024400","urlId":"https://traces-codelists.ec.europa.eu/cn"}}]},
             {"sequenceNumeric":2,"description":["Mackerel, fresh or chilled"],"scientificName":"Scomber japonicus",
              "typeCode":"MPJ","urlId":"https://refdata.tbc.defra.gov.uk/gbn-fis-species",
              "commonName":"Pacific chub mackerel","netWeight":{"value":"800","unitCode":"KGM"},
              "applicableClassification":[{"systemId":"CN",
                "classCode":{"value":"03024400","urlId":"https://traces-codelists.ec.europa.eu/cn"}}]}]"""));
    }

    @Test
    void mapsANewTransportOnlyDraftToAValidMinimalPayload() {
        var aggregate = new NotificationAggregate("id", "GBN-FIS-26-M4X9BR", NotificationStatus.DRAFT, "org",
            Instant.EPOCH, Instant.EPOCH, TransportMode.AIR_FREIGHT);

        ObjectNode payload = mapper.toPayload(aggregate);

        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
        assertThat(payload.path("specifiedConsignment")).isEqualTo(json("""
            {"mainCarriageLogisticsTransportMovement":[{"modeCode":4}]}"""));
        assertThat(payload.path("exchangedDocument").has("referenceDocument")).isFalse();
    }

    @Test
    void mapsEachTransportModeToItsCodeAndIdentifierRegister() {
        var road = new Notification.Transport(TransportMode.ROAD_VEHICLE, null, null, null, "AB12 CDE", null, null);
        var air = new Notification.Transport(TransportMode.AIR_FREIGHT, null, null, "BA0123", null, null, null);

        assertThat(movement(road)).isEqualTo(json("""
            {"modeCode":3,"identifier":"AB12 CDE","urlId":"https://refdata.tbc.defra.gov.uk/road_vehicle_registration"}"""));
        assertThat(movement(air)).isEqualTo(json("""
            {"modeCode":4,"identifier":"BA0123","urlId":"https://refdata.tbc.defra.gov.uk/airplane_flight_number"}"""));
    }

    @Test
    void europeanExportIsEuropeWithoutAChed() {
        var notification = new Notification(null, null, null, "FR", ExportRegion.EU, null, null, null, null, null, null);

        ObjectNode payload = mapper.toPayload(aggregate(notification));

        assertThat(payload.at("/specifiedConsignment/exportRegion").asText()).isEqualTo("EUROPE");
        assertThat(payload.path("exchangedDocument").has("referenceDocument")).isFalse();
        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
    }

    @Test
    void writesAStoredBsonDateAsAnIsoInstant() {
        Map<String, Object> declaration = Map.of("optionVersion", "1",
            "acceptedAt", java.util.Date.from(Instant.parse("2026-12-08T10:29:00Z")));
        var notification = new Notification(null, null, null, null, null, null, null, null, null, null, declaration);

        ObjectNode payload = mapper.toPayload(aggregate(notification));

        assertThat(payload.at("/exchangedDocument/firstSignatoryAuthentication/actualDateTime").asText())
            .isEqualTo("2026-12-08T10:29:00Z");
        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
    }

    @Test
    void everyCodeTheMapperWritesIsInItsCodelist() throws IOException {
        ObjectNode payload = mapper.toPayload(aggregate(fullNotification()));
        JsonNode consignment = payload.path("specifiedConsignment");

        assertThat(codelist("gbn-fis-notification-status"))
            .contains(payload.at("/exchangedDocument/notificationStatusCode").asText());
        assertThat(codelist("gbn-fis-export-regions")).contains("EUROPE", consignment.path("exportRegion").asText());
        assertThat(codelist("gbn-fis-landing-types")).contains(consignment.path("landingType").asText());
        Set<String> documentTypes = new HashSet<>();
        payload.at("/exchangedDocument/referenceDocument").forEach(d -> documentTypes.add(d.path("typeCode").asText()));
        assertThat(codelist("gbn-fis-document-types")).containsAll(documentTypes);
        Set<String> species = new HashSet<>();
        consignment.at("/includedConsignmentItem/0/includedTradeLineItem")
            .forEach(line -> species.add(line.path("typeCode").asText()));
        assertThat(codelist("gbn-fis-species")).containsAll(species);
        for (NotificationStatus status : NotificationStatus.values()) {
            assertThat(codelist("gbn-fis-notification-status")).contains(status.name());
        }
    }

    private JsonNode movement(Notification.Transport transport) {
        var notification = new Notification(transport);
        return mapper.toPayload(aggregate(notification)).at("/specifiedConsignment/mainCarriageLogisticsTransportMovement/0");
    }

    private static NotificationAggregate aggregate(Notification notification) {
        var aggregate = new NotificationAggregate();
        aggregate.setReference("GBN-FIS-26-M4X9BR");
        aggregate.setStatus(NotificationStatus.DRAFT);
        aggregate.setNotification(notification);
        return aggregate;
    }

    private static Notification fullNotification() {
        var transport = new Notification.Transport(TransportMode.VESSEL, "NORDIC STAR", "9876543", null, null,
            List.of("MSCU1102101"), "BL-ISL-2026-0318");
        var arrival = new Arrival("FELIXSTOWE", "FELIXSTOWE-BCP", "2026-12-20", "06:00",
            Instant.parse("2026-12-20T06:00:00Z"));
        var commodity = new Commodity("03024400", "Mackerel, fresh or chilled", List.of(
            new Species("MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.5),
            new Species("MPJ", "Pacific chub mackerel", "Scomber japonicus", 800.0, null)), 2000.0, null);
        Map<String, Object> importer = Map.of("name", "Importer Ltd", "eori", "GB222333444000",
            "contactName", "Jamie Example", "email", "imports@example.com", "phone", "+44 1472 000000",
            "address", Map.of("addressLine1", "Genesis Way", "townOrCity", "Grimsby", "postcode", "DN37 9TU",
                "countryCode", "GB"));
        Map<String, Object> exporter = Map.of("name", "Nordic Catch ehf", "address", Map.of("countryCode", "IS"));
        List<DocumentRef> documents = List.of(
            new DocumentRef("CC-1", DocumentType.CATCH_CERTIFICATE, "ISL 2026 CC 004417", "COMPLETE"));
        Map<String, Object> declaration = Map.of("optionVersion", "1", "acceptedAt", "2026-12-08T10:29:00Z",
            "statements", List.of(Map.of("code", "DECLARATION", "accepted", true)));
        return new Notification(transport, arrival, "CONTAINERISED", "IS", ExportRegion.REST_OF_WORLD,
            new Ched("CHEDP.GB.2026.1234567"), List.of(commodity), importer, exporter, documents, declaration);
    }

    private static Set<String> codelist(String name) throws IOException {
        try (InputStream in = GbnFisMapperTest.class.getResourceAsStream("/schemas/gbn-fis-v1/codelists/" + name + ".json")) {
            Set<String> codes = new HashSet<>();
            new ObjectMapper().readTree(in).path("values").forEach(value -> codes.add(value.path("code").asText()));
            return codes;
        }
    }

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (IOException exception) {
            throw new IllegalArgumentException(exception);
        }
    }
}
