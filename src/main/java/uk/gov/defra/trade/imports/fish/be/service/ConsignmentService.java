package uk.gov.defra.trade.imports.fish.be.service;

import com.mongodb.ReadPreference;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final String[] LIST_FIELDS = {
        "reference", "status", "inspectionStatus", PORT_OF_ENTRY_PATH, "notification.arrival.expectedArrivalAt",
        "notification.importer.name", "notification.countryOfExport",
        "notification.commodities.commodityCode", "notification.commodities.description",
        "notification.commodities.totalNetWeightKg",
        "notification.commodities.species.speciesCode", "notification.commodities.species.commonName",
        "notification.commodities.species.scientificName", "notification.commodities.species.netWeightKg",
        "notification.documents"};

    private final NotificationRepository repository;
    private final MongoTemplate mongoTemplate;
    private final DocumentContentService documentContent;

    public ConsignmentListResponse findAll(Set<String> ports, int limit, int offset) {
        if (limit < 1) {
            throw new BadRequestException("limit must be 1 or greater");
        }
        if (offset < 0) {
            throw new BadRequestException("offset must be zero or greater");
        }

        int effectiveLimit = Math.min(limit, MAX_PAGE_SIZE);
        Criteria atPort = Criteria.where("status").is(NotificationStatus.SUBMITTED)
            .and(PORT_OF_ENTRY_PATH).regex(InspectionPortResolver.portPattern(ports));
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
        var match = requireCatchCertificate(ports, reference, documentId);
        return ConsignmentMapper.toCatchCertificate(match.consignment(), match.document());
    }

    public DocumentContentService.PdfContent openCatchCertificate(Set<String> ports, String reference, String documentId) {
        requireCatchCertificate(ports, reference, documentId);
        return documentContent.openPdf(reference, documentId);
    }

    private record CertificateMatch(NotificationAggregate consignment, Map<String, Object> document) {}

    private CertificateMatch requireCatchCertificate(Set<String> ports, String reference, String documentId) {
        var consignment = repository.findCertificateByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
        requireAtPort(ports, consignment);

        List<Map<String, Object>> documents = consignment.getNotification().documents();
        Map<String, Object> certificate = documents == null ? null : documents.stream()
            .filter(document -> document != null && CATCH_CERTIFICATE.equals(document.get("documentType")))
            .filter(document -> documentId.equals(document.get("documentId")))
            .findFirst()
            .orElse(null);
        if (certificate == null) {
            throw new NotFoundException("Document not found with id: " + documentId);
        }
        return new CertificateMatch(consignment, certificate);
    }

    private static void requireAtPort(Set<String> ports, NotificationAggregate consignment) {
        var notification = consignment.getNotification();
        String port = notification == null || notification.arrival() == null
            ? null : notification.arrival().portOfEntry();
        if (port == null || !InspectionPortResolver.portPattern(ports).matcher(port).matches()) {
            throw new InspectionForbiddenException();
        }
    }
}
