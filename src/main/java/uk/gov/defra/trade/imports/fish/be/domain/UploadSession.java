package uk.gov.defra.trade.imports.fish.be.domain;

import java.time.Duration;
import java.time.Instant;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.MongoId;

@Document(collection = "document_upload_sessions")
public record UploadSession(
    @MongoId String uploadId,
    String notificationId,
    @Indexed(expireAfter = UploadSession.TTL) Instant created
) {
    private static final String TTL = "PT24H";
    private static final Duration LIFETIME = Duration.parse(TTL);

    public boolean isActiveAt(Instant now) {
        return created.plus(LIFETIME).isAfter(now);
    }
}
