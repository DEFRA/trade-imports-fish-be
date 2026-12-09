package uk.gov.defra.trade.imports.fish.be.domain;

import java.time.Instant;

public record UploadedFile(
    String fileId,
    String filename,
    String contentType,
    FileStatus fileStatus,
    Long contentLength,
    String checksumSha256,
    String detectedContentType,
    String s3Key,
    String s3Bucket,
    String errorCode,
    String errorMessage,
    Instant deletedAt
) {
    public UploadedFile withoutDeletion() {
        return new UploadedFile(fileId, filename, contentType, fileStatus, contentLength, checksumSha256,
            detectedContentType, s3Key, s3Bucket, errorCode, errorMessage, null);
    }
}
