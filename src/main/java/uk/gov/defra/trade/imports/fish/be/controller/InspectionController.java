package uk.gov.defra.trade.imports.fish.be.controller;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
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
@SecurityScheme(name = "inspectionPort", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER,
    paramName = HttpHeaders.AUTHORIZATION, description = "Raw port UUID without a prefix")
@SecurityRequirement(name = "inspectionPort")
@ApiResponse(responseCode = "401", description = "Authorization header is required")
@ApiResponse(responseCode = "403", description = "Unknown port UUID or consignment at a different port")
@RequiredArgsConstructor
public class InspectionController {
    private final ConsignmentService consignmentService;
    private final InspectionPortResolver portResolver;

    @ModelAttribute(name = "ports", binding = false)
    Set<String> resolvePorts(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        return portResolver.portValuesFor(authorization);
    }

    @GetMapping
    @Operation(summary = "Get consignments")
    @ApiResponse(responseCode = "200", description = "Up to 10 consignments for the caller's port, possibly an empty page")
    @ApiResponse(responseCode = "400", description = "Invalid pagination parameters")
    @Timed("controller.getConsignments.time")
    public ConsignmentListResponse findAll(
        @Parameter(hidden = true) @ModelAttribute("ports") Set<String> ports,
        @RequestParam(defaultValue = "10") int limit,
        @RequestParam(defaultValue = "0") int offset
    ) {
        return consignmentService.findAll(ports, limit, offset);
    }

    @GetMapping("/{reference}")
    @Operation(summary = "Get a consignment by reference")
    @ApiResponse(responseCode = "200", description = "Consignment found")
    @ApiResponse(responseCode = "404", description = "Consignment not found")
    @Timed("controller.getConsignment.time")
    public ConsignmentDetailResponse findByReference(
        @Parameter(hidden = true) @ModelAttribute("ports") Set<String> ports,
        @PathVariable String reference
    ) {
        return consignmentService.findByReference(ports, reference);
    }

    //TODO: This shouldn't be catch Certificate response only - change the name to be more generic
    @GetMapping("/{reference}/documents/{documentId}")
    @Operation(summary = "Get a catch certificate by document ID")
    @ApiResponse(responseCode = "200", description = "Catch certificate found")
    @ApiResponse(responseCode = "404", description = "Consignment missing, or document missing or not a catch certificate")
    @Timed("controller.getConsignmentDocument.time")
    public CatchCertificateResponse findDocument(
        @Parameter(hidden = true) @ModelAttribute("ports") Set<String> ports,
        @PathVariable String reference,
        @PathVariable String documentId
    ) {
        return consignmentService.findCatchCertificate(ports, reference, documentId);
    }
}
