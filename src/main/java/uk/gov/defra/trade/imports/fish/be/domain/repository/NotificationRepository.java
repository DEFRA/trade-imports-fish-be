package uk.gov.defra.trade.imports.fish.be.domain.repository;

import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.ReadPreference;
import org.springframework.stereotype.Repository;

import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;

@Repository
@ReadPreference("primary")
public interface NotificationRepository extends MongoRepository<NotificationAggregate, String> {
    boolean existsByReference(String reference);

    Optional<NotificationAggregate> findByReferenceAndStatus(String reference, NotificationStatus status);
}
