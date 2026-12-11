package uk.gov.defra.trade.imports.fish.be.service;

import com.mongodb.ReadPreference;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.repository.NotificationRepository;
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;

@Service
@RequiredArgsConstructor
public class ConsignmentService {
    private static final String PLACEHOLDER_MESSAGE = "Fish values";
    private static final int MAX_PAGE_SIZE = 100;

    private final NotificationRepository repository;
    private final MongoTemplate mongoTemplate;

    public String findAll(int limit, int offset) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new BadRequestException("limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (offset < 0) {
            throw new BadRequestException("offset must be zero or greater");
        }

        Query query = Query.query(Criteria.where("status").is(NotificationStatus.SUBMITTED))
            .with(Sort.by(Sort.Order.desc("submittedAt"), Sort.Order.desc("id")))
            .skip(offset)
            .limit(limit)
            .withReadPreference(ReadPreference.primary());
        query.fields().include("id");

        List<NotificationAggregate> consignments = mongoTemplate.find(query, NotificationAggregate.class);
        if (consignments.isEmpty()) {
            throw new NotFoundException("No consignments found");
        }
        return PLACEHOLDER_MESSAGE;
    }

    public String findByReference(String reference) {
        return repository.findByReferenceAndStatus(reference, NotificationStatus.SUBMITTED)
            .map(ignored -> PLACEHOLDER_MESSAGE)
            .orElseThrow(() -> new NotFoundException("Consignment not found with reference: " + reference));
    }
}
