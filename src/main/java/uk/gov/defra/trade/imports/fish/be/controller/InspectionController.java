package uk.gov.defra.trade.imports.fish.be.controller;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListResponse;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;
import uk.gov.defra.trade.imports.fish.be.service.InspectionPortResolver;

@RestController
@RequestMapping("/consignments")
@Tag(name = "Inspections", description = "Read consignments for port health inspections")
@ApiResponse(responseCode = "401", description = "Valid bearer token required")
@ApiResponse(responseCode = "403", description = "Not authorised for this inspection")
@RequiredArgsConstructor
public class InspectionController {
    private final ConsignmentService consignmentService;
    private final InspectionPortResolver portResolver;

    @GetMapping
    @Operation(summary = "Get consignments")
    @ApiResponse(responseCode = "200", description = "Consignments for the caller's port, possibly an empty page")
    @ApiResponse(responseCode = "400", description = "Invalid pagination parameters")
    @Timed("controller.getConsignments.time")
    public ConsignmentListResponse findAll(
        @AuthenticationPrincipal Jwt jwt,
        @RequestParam(defaultValue = "10") int limit,
        @RequestParam(defaultValue = "0") int offset
    ) {
        return consignmentService.findAll(portResolver.portValuesFor(jwt), limit, offset);
    }

    @GetMapping("/{reference}")
    @Operation(summary = "Get a consignment by reference")
    @ApiResponse(responseCode = "200", description = "Consignment found")
    @ApiResponse(responseCode = "404", description = "Consignment not found")
    @Timed("controller.getConsignment.time")
    public ConsignmentDetailResponse findByReference(@AuthenticationPrincipal Jwt jwt, @PathVariable String reference) {
        return consignmentService.findByReference(portResolver.portValuesFor(jwt), reference);
    }

    @GetMapping("/{reference}/documents/{documentId}")
    @Operation(summary = "Get a catch certificate by document ID")
    @ApiResponse(responseCode = "200", description = "Catch certificate found")
    @ApiResponse(responseCode = "404", description = "Consignment missing, or document missing or not a catch certificate")
    @Timed("controller.getConsignmentDocument.time")
    public CatchCertificateResponse findDocument(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable String reference,
        @PathVariable String documentId
    ) {
        return consignmentService.findCatchCertificate(portResolver.portValuesFor(jwt), reference, documentId);
    }
}
