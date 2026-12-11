package uk.gov.defra.trade.imports.fish.be.controller;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentResponse;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;

@RestController
@RequestMapping("/consignments")
@Tag(name = "Inspections", description = "Read consignments for port health inspections")
@RequiredArgsConstructor
public class InspectionController {
    private final ConsignmentService consignmentService;

    // TODO(FISB-28): Require a validated PHA identity and scope both reads to its assigned port.
    @GetMapping
    @Operation(summary = "Get consignments")
    @ApiResponse(responseCode = "200", description = "Consignments found")
    @ApiResponse(responseCode = "400", description = "Invalid pagination parameters")
    @ApiResponse(responseCode = "404", description = "No consignments found")
    @Timed("controller.getConsignments.time")
    public ConsignmentResponse findAll(
        @RequestParam(defaultValue = "10") int limit,
        @RequestParam(defaultValue = "0") int offset
    ) {
        return new ConsignmentResponse(consignmentService.findAll(limit, offset));
    }

    @GetMapping("/{reference}")
    @Operation(summary = "Get a consignment by reference")
    @ApiResponse(responseCode = "200", description = "Consignment found")
    @ApiResponse(responseCode = "404", description = "Consignment not found")
    @Timed("controller.getConsignment.time")
    public ConsignmentResponse findByReference(@PathVariable String reference) {
        return new ConsignmentResponse(consignmentService.findByReference(reference));
    }
}
