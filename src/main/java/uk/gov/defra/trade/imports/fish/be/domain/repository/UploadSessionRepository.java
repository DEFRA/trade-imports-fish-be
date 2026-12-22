package uk.gov.defra.trade.imports.fish.be.domain.repository;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.ReadPreference;
import uk.gov.defra.trade.imports.fish.be.domain.UploadSession;

@ReadPreference("primary")
public interface UploadSessionRepository extends MongoRepository<UploadSession, String> {
}
