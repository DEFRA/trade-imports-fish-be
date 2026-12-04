package uk.gov.defra.trade.imports.fish.be.controller;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SubmitNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.service.NotificationSubmissionService;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notification.submission.enabled", havingValue = "true")
public class NotificationSubmissionController {
    private final NotificationSubmissionService service;

    @PostMapping(value = "/notifications/{id}/submit", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Submit the reviewed version of a notification")
    @ApiResponse(responseCode = "200", description = "Notification submitted or identical submission replayed")
    @ApiResponse(responseCode = "400", description = "Invalid submission request")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation, state or version conflict")
    @ApiResponse(responseCode = "422", description = "Draft is not ready to submit")
    @Timed("controller.submitNotification.time")
    public NotificationResponse submit(@PathVariable UUID id, @Valid @RequestBody SubmitNotificationRequest request) {
        return NotificationResponse.from(service.submit(id, request));
    }
}
