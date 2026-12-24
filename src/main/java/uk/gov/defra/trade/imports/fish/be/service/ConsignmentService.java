package uk.gov.defra.trade.imports.fish.be.service;

import com.mongodb.ReadPreference;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentType;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@Service
@RequiredArgsConstructor
public class ConsignmentService {
    private static final int MAX_PAGE_SIZE = 10;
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

    public ConsignmentListResponse findAll(String port, int limit, int offset) {
        int effectiveLimit = Math.min(limit, MAX_PAGE_SIZE);
        Criteria atPort = Criteria.where("status").is(NotificationStatus.SUBMITTED)
            .and(PORT_OF_ENTRY_PATH).regex(InspectionPortResolver.portPattern(port));
        Query query = Query.query(atPort)
            .with(Sort.by(Sort.Order.desc("submittedAt"), Sort.Order.desc("id")))
            .skip(offset)
            .limit(effectiveLimit)
            .withReadPreference(ReadPreference.primary());
        query.fields().include(LIST_FIELDS);

        List<ConsignmentListItem> items = mongoTemplate.find(query, NotificationAggregate.class).stream()
            .map(consignment -> ConsignmentMapper.toListItem(consignment, port))
            .toList();
        long total = mongoTemplate.count(
            Query.query(atPort).withReadPreference(ReadPreference.primary()), NotificationAggregate.class);
        return new ConsignmentListResponse(items, effectiveLimit, offset, total);
    }

    public ConsignmentDetailResponse findByReference(String port, String reference) {
        var consignment = repository.findDetailByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
        requireAtPort(port, consignment);
        var documents = consignment.getNotification().documents();
        Set<String> ids = documents == null ? Set.of() : documents.stream()
            .filter(Objects::nonNull)
            .map(DocumentRef::documentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        return ConsignmentMapper.toDetail(consignment, port, documentContent.documentNames(reference, ids));
    }

    public CatchCertificateResponse findCatchCertificate(String port, String reference, String documentId) {
        var match = requireCatchCertificate(port, reference, documentId);
        var name = documentContent.documentNames(reference, Set.of(documentId)).get(documentId);
        return ConsignmentMapper.toCatchCertificate(match.consignment(), match.document(), port, name);
    }

    public DocumentContentService.PdfContent openCatchCertificate(String port, String reference, String documentId) {
        requireCatchCertificate(port, reference, documentId);
        return documentContent.openPdf(reference, documentId);
    }

    private record CertificateMatch(NotificationAggregate consignment, DocumentRef document) {}

    private CertificateMatch requireCatchCertificate(String port, String reference, String documentId) {
        var consignment = repository.findCertificateByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
        requireAtPort(port, consignment);

        List<DocumentRef> documents = consignment.getNotification().documents();
        DocumentRef certificate = documents == null ? null : documents.stream()
            .filter(document -> document != null && document.documentType() == DocumentType.CATCH_CERTIFICATE)
            .filter(document -> documentId.equals(document.documentId()))
            .findFirst()
            .orElse(null);
        if (certificate == null) {
            throw new NotFoundException("Document not found with id: " + documentId);
        }
        return new CertificateMatch(consignment, certificate);
    }

    private static void requireAtPort(String port, NotificationAggregate consignment) {
        var notification = consignment.getNotification();
        String portOfEntry = notification == null || notification.arrival() == null
            ? null : notification.arrival().portOfEntry();
        if (portOfEntry == null || !InspectionPortResolver.portPattern(port).matcher(portOfEntry).matches()) {
            throw new InspectionForbiddenException();
        }
    }
}
