package uk.gov.defra.trade.imports.fish.be.service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.Address;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.ArrivalPortAndDate;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.CertificateCommodity;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.CertificateSpecies;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.CertificateTransport;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.PartyDetails;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse.PartyWithAddress;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse.PartyIdentity;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse.TransportSummary;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.ArrivalTiming;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.CommodityLine;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.DocumentSummary;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.PartyName;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.SpeciesLine;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.Species;

final class ConsignmentMapper {
    private static final Set<String> COUNTRY_CODES = Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2);

    private ConsignmentMapper() {}

    static ConsignmentListItem toListItem(NotificationAggregate consignment, String port) {
        var notification = consignment.getNotification();
        if (notification == null) {
            return new ConsignmentListItem(consignment.getReference(), inspectionStatusName(consignment),
                null, null, null, null, null);
        }
        var arrival = toArrivalTiming(notification, port);
        return new ConsignmentListItem(
            consignment.getReference(),
            inspectionStatusName(consignment),
            arrival,
            toPartyName(notification.importer()),
            countryName(notification.countryOfExport()),
            toCommodityLines(notification.commodities()),
            toDocumentSummaries(notification.documents(), Map.of()));
    }

    static ConsignmentDetailResponse toDetail(NotificationAggregate consignment, String port,
                                               Map<String, String> documentNames) {
        var notification = consignment.getNotification();
        var submittedAt = consignment.getSubmittedAt();
        if (notification == null) {
            return new ConsignmentDetailResponse(consignment.getReference(), inspectionStatusName(consignment),
                submittedAt, null, null, null, null, null, null);
        }
        return new ConsignmentDetailResponse(
            consignment.getReference(),
            inspectionStatusName(consignment),
            submittedAt,
            toArrivalTiming(notification, port),
            toPartyIdentity(notification.importer()),
            toTransportSummary(notification.transport()),
            countryName(notification.countryOfExport()),
            toCommodityLines(notification.commodities()),
            toDocumentSummaries(notification.documents(), documentNames));
    }

    static CatchCertificateResponse toCatchCertificate(NotificationAggregate consignment, DocumentRef document,
                                                        String port, String documentName) {
        var notification = consignment.getNotification();
        var arrival = notification.arrival();
        var transport = notification.transport();
        return new CatchCertificateResponse(
            consignment.getReference(),
            document.documentId(),
            documentName,
            document.documentType().name(),
            document.documentReference(),
            document.reviewStatus(),
            arrival == null ? null : new ArrivalPortAndDate(port, arrival.expectedArrivalDate()),
            transport == null ? null : new CertificateTransport(
                transportModeName(transport), transport.vesselName(),
                transport.imoNumber(), transport.containerNumbers(), transport.transportDocumentReference()),
            countryName(notification.countryOfExport()),
            toPartyWithAddress(notification.exporter()),
            toPartyDetails(notification.importer()),
            toPartyDetails(notification.agent()),
            toCertificateCommodities(notification.commodities()));
    }

    private static PartyWithAddress toPartyWithAddress(Map<String, Object> party) {
        return party == null ? null : new PartyWithAddress(text(party, "name"), toAddress(party.get("address")));
    }

    private static PartyDetails toPartyDetails(Map<String, Object> party) {
        return party == null ? null : new PartyDetails(text(party, "name"), text(party, "contactName"),
            text(party, "eori"), text(party, "email"), text(party, "phone"), toAddress(party.get("address")));
    }

    private static Address toAddress(Object value) {
        if (!(value instanceof Map<?, ?> address)) {
            return null;
        }
        return new Address(text(address, "addressLine1"), text(address, "addressLine2"),
            text(address, "townOrCity"), text(address, "county"), text(address, "postcode"),
            countryName(text(address, "countryCode")));
    }

    private static String countryName(String value) {
        if (value == null) {
            return null;
        }
        String code = value.strip().toUpperCase(Locale.ROOT);
        if ("UK".equals(code)) {
            code = "GB";
        }
        return COUNTRY_CODES.contains(code) ? Locale.of("", code).getDisplayCountry(Locale.ENGLISH) : value;
    }

    private static List<CertificateCommodity> toCertificateCommodities(List<Commodity> commodities) {
        return commodities == null ? null : commodities.stream()
            .filter(Objects::nonNull)
            .map(commodity -> new CertificateCommodity(commodity.commodityCode(), commodity.description(),
                commodity.totalNetWeightKg(), commodity.totalNetFisheryProductWeightKg(),
                toCertificateSpecies(commodity.species())))
            .toList();
    }

    private static List<CertificateSpecies> toCertificateSpecies(List<Species> species) {
        return species == null ? null : species.stream()
            .filter(Objects::nonNull)
            .map(item -> new CertificateSpecies(item.speciesCode(), item.commonName(), item.scientificName(),
                item.netWeightKg(), item.netFisheryProductWeightKg()))
            .toList();
    }

    private static ArrivalTiming toArrivalTiming(Notification notification, String port) {
        var arrival = notification.arrival();
        if (arrival == null || (arrival.portOfEntry() == null && arrival.expectedArrivalAt() == null)) {
            return null;
        }
        return new ArrivalTiming(port, arrival.expectedArrivalAt());
    }

    private static PartyIdentity toPartyIdentity(Map<String, Object> party) {
        if (party == null) {
            return null;
        }
        String name = text(party, "name");
        String eori = text(party, "eori");
        return name == null && eori == null ? null : new PartyIdentity(name, eori);
    }

    private static TransportSummary toTransportSummary(Notification.Transport transport) {
        return transport == null ? null : new TransportSummary(
            transportModeName(transport),
            transport.vesselName(), transport.imoNumber(), transport.containerNumbers());
    }

    private static String transportModeName(Notification.Transport transport) {
        return transport.mode() == null ? null : transport.mode().name();
    }

    private static String inspectionStatusName(NotificationAggregate consignment) {
        return consignment.getInspectionStatus() == null ? null : consignment.getInspectionStatus().name();
    }

    private static PartyName toPartyName(Map<String, Object> party) {
        return party == null || !(party.get("name") instanceof String name) ? null : new PartyName(name);
    }

    private static List<CommodityLine> toCommodityLines(List<Commodity> commodities) {
        return commodities == null ? null : commodities.stream()
            .filter(Objects::nonNull)
            .map(commodity -> new CommodityLine(commodity.commodityCode(), commodity.description(),
                commodity.totalNetWeightKg(), toSpeciesLines(commodity.species())))
            .toList();
    }

    private static List<SpeciesLine> toSpeciesLines(List<Species> species) {
        return species == null ? null : species.stream()
            .filter(Objects::nonNull)
            .map(item -> new SpeciesLine(item.speciesCode(), item.commonName(), item.scientificName(),
                item.netWeightKg()))
            .toList();
    }

    private static List<DocumentSummary> toDocumentSummaries(List<DocumentRef> documents,
                                                              Map<String, String> documentNames) {
        return documents == null ? null : documents.stream()
            .filter(Objects::nonNull)
            .map(document -> new DocumentSummary(
                document.documentId(),
                documentName(document.documentId(), documentNames),
                documentTypeName(document),
                document.documentReference(),
                document.reviewStatus()))
            .toList();
    }

    private static String documentName(String documentId, Map<String, String> documentNames) {
        return documentId == null ? null : documentNames.get(documentId);
    }

    private static String documentTypeName(DocumentRef document) {
        return document.documentType() == null ? null : document.documentType().name();
    }

    private static String text(Map<?, ?> source, String key) {
        return source.get(key) instanceof String value ? value : null;
    }
}
