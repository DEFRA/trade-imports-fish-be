package uk.gov.defra.trade.imports.fish.be.controller.dto;

import uk.gov.defra.trade.imports.fish.be.domain.UploadSession;

public record UploadSessionResponse(String notificationReferenceNumber, String uploadId, String correlationId) {
    public static UploadSessionResponse from(UploadSession session) {
        return new UploadSessionResponse(session.notificationReferenceNumber(), session.uploadId(),
            session.correlationId());
    }
}
