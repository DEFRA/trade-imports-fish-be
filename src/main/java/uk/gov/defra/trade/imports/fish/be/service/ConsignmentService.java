package uk.gov.defra.trade.imports.fish.be.service;

import com.mongodb.ReadPreference;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListResponse;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@Service
@RequiredArgsConstructor
public class ConsignmentService {
    private static final int MAX_PAGE_SIZE = 10;
    private static final String CATCH_CERTIFICATE = "CATCH_CERTIFICATE";
    private static final String PORT_OF_ENTRY_PATH = "notification.arrival.portOfEntry";
    // Java whitespace controls and Unicode separators, including non-breaking spaces, in both regex engines.
    private static final Pattern PORT_WHITESPACE = Pattern.compile("[\\x09-\\x0D\\x1C-\\x1F\\p{Z}]");
    private static final String PORT_GAP = PORT_WHITESPACE.pattern() + "*";
    private static final String[] LIST_FIELDS = {
        "reference", "status", "notification.arrival.expectedArrivalAt", "notification.importer.name",
        "notification.countryOfExport",
        "notification.commodities.commodityCode", "notification.commodities.description",
        "notification.commodities.totalNetWeightKg",
        "notification.commodities.species.speciesCode", "notification.commodities.species.commonName",
        "notification.commodities.species.scientificName", "notification.commodities.species.netWeightKg",
        "notification.documents"};

    private final NotificationRepository repository;
    private final MongoTemplate mongoTemplate;

    public ConsignmentListResponse findAll(Set<String> ports, int limit, int offset) {
        if (limit < 1) {
            throw new BadRequestException("limit must be 1 or greater");
        }
        if (offset < 0) {
            throw new BadRequestException("offset must be zero or greater");
        }

        int effectiveLimit = Math.min(limit, MAX_PAGE_SIZE);
        Criteria atPort = Criteria.where("status").is(NotificationStatus.SUBMITTED)
            .and(PORT_OF_ENTRY_PATH).regex(portValuesRegex(ports), "i");
        Query query = Query.query(atPort)
            .with(Sort.by(Sort.Order.desc("submittedAt"), Sort.Order.desc("id")))
            .skip(offset)
            .limit(effectiveLimit)
            .withReadPreference(ReadPreference.primary());
        query.fields().include(LIST_FIELDS);

        List<ConsignmentListItem> items = mongoTemplate.find(query, NotificationAggregate.class).stream()
            .map(ConsignmentMapper::toListItem)
            .toList();
        long total = mongoTemplate.count(
            Query.query(atPort).withReadPreference(ReadPreference.primary()), NotificationAggregate.class);
        return new ConsignmentListResponse(items, effectiveLimit, offset, total);
    }

    public ConsignmentDetailResponse findByReference(Set<String> ports, String reference) {
        var consignment = repository.findDetailByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
        requireAtPort(ports, consignment);
        return ConsignmentMapper.toDetail(consignment);
    }

    public CatchCertificateResponse findCatchCertificate(Set<String> ports, String reference, String documentId) {
        var consignment = repository.findCertificateByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
        requireAtPort(ports, consignment);

        List<Map<String, Object>> documents = consignment.getNotification().documents();
        Map<String, Object> certificate = documents == null ? null : documents.stream()
            .filter(document -> document != null && documentId.equals(document.get("documentId")))
            .findFirst()
            .filter(document -> CATCH_CERTIFICATE.equals(document.get("documentType")))
            .orElse(null);
        if (certificate == null) {
            throw new NotFoundException("Document not found with id: " + documentId);
        }
        return ConsignmentMapper.toCatchCertificate(consignment, certificate);
    }

    private static void requireAtPort(Set<String> ports, NotificationAggregate consignment) {
        var notification = consignment.getNotification();
        if (notification == null || notification.arrival() == null
            || !ports.contains(normalizePort(notification.arrival().portOfEntry()))) {
            throw new InspectionForbiddenException();
        }
    }

    private static String portValuesRegex(Set<String> ports) {
        String alternatives = ports.stream()
            .map(ConsignmentService::normalizePort)
            .map(port -> port.chars()
                .mapToObj(character -> String.valueOf((char) character))
                .collect(Collectors.joining(PORT_GAP)))
            .collect(Collectors.joining("|"));
        return "^" + PORT_GAP + "(?:" + alternatives + ")" + PORT_GAP + "$";
    }

    private static String normalizePort(String port) {
        if (port == null) {
            return "";
        }
        return PORT_WHITESPACE.matcher(port).replaceAll("").toUpperCase(Locale.ROOT);
    }
}
