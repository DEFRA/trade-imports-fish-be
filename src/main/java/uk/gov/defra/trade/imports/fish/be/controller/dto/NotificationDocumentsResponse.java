package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record NotificationDocumentsResponse(List<AttachedDocument> documents) {
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AttachedDocument(String fileId, String uploadId, String filename, String uploadStartedAt) {}
}
