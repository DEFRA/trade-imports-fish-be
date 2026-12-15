package uk.gov.defra.trade.imports.fish.be.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import uk.gov.defra.trade.imports.fish.be.controller.dto.NotificationResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.PatchNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SaveNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.service.NotificationService;

@RestController
@RequestMapping("/notifications")
@Tag(name = "Notifications", description = "Create and update import notification drafts")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService service;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Create a draft", description =
        "Use a journey UUID as Idempotency-Key. Identical replays return 200; conflicting replays return 409.")
    @ApiResponse(responseCode = "201", description = "Draft created")
    @ApiResponse(responseCode = "200", description = "Identical creation replay")
    @ApiResponse(responseCode = "400", description = "Invalid input")
    @ApiResponse(responseCode = "409", description = "Idempotency key conflict")
    @Timed("controller.createNotification.time")
    public ResponseEntity<NotificationResponse> create(@RequestHeader("Idempotency-Key") UUID key,
        @Valid @RequestBody SaveNotificationRequest request) {
        var result = service.create(key, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .location(URI.create("/notifications/" + result.notification().getId()))
            .body(NotificationResponse.from(result.notification()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get the owning organisation's notification, optionally restricted to a status")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @Timed("controller.getNotification.time")
    public NotificationResponse findById(@PathVariable UUID id, @RequestHeader("X-Organisation-Id") String organisationId,
        @RequestParam(required = false) NotificationStatus status) {
        return NotificationResponse.from(service.findById(id, organisationId, status));
    }

    @GetMapping(value = "/{id}/payload", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get the owning organisation's notification as a GBN-FIS profile payload",
        description = "The notification in the GBN-FIS profile shape, version 1 (UN/CEFACT-based UNVTD profile). "
            + "Built from the stored notification on each call; the payload is valid against gbn-fis-v1.schema.json.")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @Timed("controller.getNotificationPayload.time")
    public ObjectNode findPayloadById(@PathVariable UUID id,
        @RequestHeader("X-Organisation-Id") String organisationId) {
        return service.findPayloadById(id, organisationId);
    }

    @PatchMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Patch a draft's transport mode, arrival and/or export details or commodity details",
        description = "Accepts an organisationId ownership assertion and at least one writable notification section. "
            + "Arrival must be complete (portOfEntry, expectedArrivalDate as YYYY-MM-DD and "
            + "expectedArrivalTime as HH:mm, both UK local time). The server derives arrival.expectedArrivalAt; "
            + "an arrival that does not exist in UK time or is in the past is rejected. "
            + "Country of export and CHED reference must be supplied together when a CHED is required; "
            + "exportRegion is derived by the server. Commodities list, if present, must contain at least one commodity; "
            + "Each commodity must have at least one species and all required fields completed. "
            + "Codes must match reference data, with one entry per commodity and one per species within it. "
            + "Only DRAFT notifications can be updated.")
    @ApiResponse(responseCode = "200", description = "Draft updated")
    @ApiResponse(responseCode = "400", description = "Invalid input")
    @ApiResponse(responseCode = "404", description = "Notification not found")
    @ApiResponse(responseCode = "409", description = "Organisation or status conflict")
    @ApiResponse(responseCode = "503", description = "Commodity reference data unavailable")
    @Timed("controller.updateNotification.time")
    public NotificationResponse update(@PathVariable UUID id, @Valid @RequestBody PatchNotificationRequest request) {
        return NotificationResponse.from(service.update(id, request));
    }
}
