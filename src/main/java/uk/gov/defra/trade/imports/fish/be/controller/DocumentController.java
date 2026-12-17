package uk.gov.defra.trade.imports.fish.be.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CreateDocumentSetRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationDocumentsResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.RegisterUploadRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.UuidText;
import uk.gov.defra.trade.imports.fish.be.service.DocumentService;

@RestController
@RequiredArgsConstructor
public class DocumentController {
    private final DocumentService service;

    @GetMapping("/notifications/{notificationId}/documents")
    @Operation(summary = "Get the attached supporting documents for an owned notification")
    @ApiResponse(responseCode = "200", description = "Attached supporting documents")
    @ApiResponse(responseCode = "400", description = "Invalid notification ID or organisation assertion")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation conflict")
    public NotificationDocumentsResponse getDocuments(@PathVariable UUID notificationId,
        @RequestParam @NotBlank String organisationId) {
        return service.getDocuments(notificationId, organisationId);
    }

    @PostMapping(value = "/notifications/{id}/document-uploads", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Register a cdp-uploader session for a notification")
    @ApiResponse(responseCode = "201", description = "Upload session registered")
    @ApiResponse(responseCode = "400", description = "Invalid input")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation or upload identifier conflict")
    public ResponseEntity<Void> register(@PathVariable UUID id,
        @Valid @RequestBody RegisterUploadRequest request) {
        service.register(id, request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping(value = "/document-uploads/{uploadId}/document-sets", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Record the final results for a registered cdp-uploader session")
    @ApiResponse(responseCode = "201", description = "Document set created")
    @ApiResponse(responseCode = "200", description = "Identical creation replay")
    @ApiResponse(responseCode = "400", description = "Invalid input")
    @ApiResponse(responseCode = "404", description = "Upload session or notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation or payload conflict")
    public ResponseEntity<Void> createDocumentSet(@PathVariable UuidText uploadId,
        @Valid @RequestBody CreateDocumentSetRequest request) {
        boolean created = service.createDocumentSet(uploadId.value(), request);
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK).build();
    }

    @DeleteMapping("/document-uploads/{uploadId}/document-sets/files/{fileId}")
    @Operation(summary = "Remove a file from a document set",
        description = "Marks the file as deleted in the document set (the record is kept for audit) and, if it was "
            + "complete, removes it from the draft notification's documents in one transaction. Repeating the "
            + "request for a deleted file succeeds without changes. Only drafts can be changed.")
    @ApiResponse(responseCode = "204", description = "File removed")
    @ApiResponse(responseCode = "400", description = "Invalid input")
    @ApiResponse(responseCode = "404", description = "Document set, file or notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation or status conflict")
    public ResponseEntity<Void> removeFile(@PathVariable UuidText uploadId, @PathVariable String fileId,
        @RequestParam @NotBlank String organisationId) {
        service.removeFile(uploadId.value(), fileId, organisationId);
        return ResponseEntity.noContent().build();
    }
}
