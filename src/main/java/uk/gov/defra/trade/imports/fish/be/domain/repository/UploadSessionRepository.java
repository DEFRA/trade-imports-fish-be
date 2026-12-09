package uk.gov.defra.trade.imports.fish.be.domain.repository;

import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.ReadPreference;
import uk.gov.defra.trade.imports.fish.be.domain.UploadSession;

@ReadPreference("primary")
public interface UploadSessionRepository extends MongoRepository<UploadSession, String> {
    Optional<UploadSession> findByUploadId(String uploadId);
}
