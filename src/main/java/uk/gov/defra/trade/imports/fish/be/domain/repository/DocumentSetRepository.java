package uk.gov.defra.trade.imports.fish.be.domain.repository;

import java.util.List;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.ReadPreference;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentSet;

@ReadPreference("primary")
public interface DocumentSetRepository extends MongoRepository<DocumentSet, ObjectId> {
    boolean existsByUploadId(String uploadId);

    Optional<DocumentSet> findByUploadId(String uploadId);

    List<DocumentSet> findAllByNotificationReferenceNumber(String notificationReferenceNumber);
}
