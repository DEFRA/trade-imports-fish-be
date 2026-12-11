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
    Boolean removed,
    String uploadStartedAt,
    Instant deletedAt
) {
    public UploadedFile withDeletedAt(Instant deletedAt) {
        return new UploadedFile(fileId, filename, contentType, fileStatus, contentLength, checksumSha256,
            detectedContentType, s3Key, s3Bucket, errorCode, errorMessage, removed, uploadStartedAt, deletedAt);
    }
}
