package uk.gov.defra.trade.imports.fish.be.domain;

import java.time.Instant;
import java.util.List;
import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "document_sets")
public record DocumentSet(
    @Id ObjectId id,
    @Indexed(unique = true) String uploadId,
    @Indexed String notificationReferenceNumber,
    Instant createdAt,
    UploadStatus uploadStatus,
    List<UploadedFile> files
) {}
