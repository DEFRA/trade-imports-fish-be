package uk.gov.defra.trade.imports.fish.be.controller;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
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
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;
import uk.gov.defra.trade.imports.fish.be.service.InspectionPortResolver;

@RestController
@RequestMapping("/consignments")
@Tag(name = "Inspections", description = "Read consignments for port health inspections")
@SecurityScheme(name = "inspectionPort", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER,
    paramName = HttpHeaders.AUTHORIZATION, description = "Raw inspection organisation UUID without a prefix")
@SecurityRequirement(name = "inspectionPort")
@ApiResponse(responseCode = "401", description = "Authorization header is required")
@ApiResponse(responseCode = "403", description = "Unknown organisation UUID or consignment at a different port")
@RequiredArgsConstructor
public class InspectionController {
    private final ConsignmentService consignmentService;
    private final InspectionPortResolver portResolver;

    @ModelAttribute(name = "port", binding = false)
    String resolvePort(@RequestHeader(HttpHeaders.AUTHORIZATION) String organisationId) {
        return portResolver.portFor(organisationId);
    }

    @GetMapping
    @Operation(summary = "Get consignments")
    @ApiResponse(responseCode = "200", description = "Up to 10 consignments for the caller's port, possibly an empty page")
    @ApiResponse(responseCode = "400", description = "Invalid pagination parameters")
    @Timed("controller.getConsignments.time")
    public ConsignmentListResponse findAll(
        @Parameter(hidden = true) @ModelAttribute("port") String port,
        @RequestParam(defaultValue = "10") int limit,
        @RequestParam(defaultValue = "0") int offset
    ) {
        if (limit < 1) {
            throw new BadRequestException("limit must be 1 or greater");
        }
        if (offset < 0) {
            throw new BadRequestException("offset must be zero or greater");
        }
        return consignmentService.findAll(port, limit, offset);
    }

    @GetMapping("/{reference}")
    @Operation(summary = "Get a consignment by reference")
    @ApiResponse(responseCode = "200", description = "Consignment found")
    @ApiResponse(responseCode = "404", description = "Consignment not found")
    @Timed("controller.getConsignment.time")
    public ConsignmentDetailResponse findByReference(
        @Parameter(hidden = true) @ModelAttribute("port") String port,
        @PathVariable String reference
    ) {
        return consignmentService.findByReference(port, reference);
    }

    @GetMapping("/{reference}/documents/{documentId}")
    @Operation(summary = "Get a catch certificate by document ID")
    @ApiResponse(responseCode = "200", description = "Catch certificate found")
    @ApiResponse(responseCode = "404", description = "Consignment missing, or document missing or not a catch certificate")
    @Timed("controller.getConsignmentDocument.time")
    public CatchCertificateResponse findDocument(
        @Parameter(hidden = true) @ModelAttribute("port") String port,
        @PathVariable String reference,
        @PathVariable String documentId
    ) {
        return consignmentService.findCatchCertificate(port, reference, documentId);
    }

    @GetMapping(value = "/{reference}/documents/{documentId}/content", produces = MediaType.APPLICATION_PDF_VALUE)
    @Operation(summary = "View the original catch certificate PDF")
    @ApiResponse(responseCode = "200", description = "Inline PDF stream",
        headers = @Header(name = HttpHeaders.CONTENT_DISPOSITION, description = "Inline with filename when available"),
        content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "404", description = "Consignment, catch certificate or PDF not found")
    @ApiResponse(responseCode = "500", description = "Document storage or retrieval failure")
    @Timed("controller.getConsignmentDocumentContent.time")
    public ResponseEntity<InputStreamResource> documentContent(
        @Parameter(hidden = true) @ModelAttribute("port") String port,
        @PathVariable String reference,
        @PathVariable String documentId
    ) {
        var pdf = consignmentService.openCatchCertificate(port, reference, documentId);
        var response = ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CONTENT_DISPOSITION, inlineDisposition(pdf.filename()));
        if (pdf.contentLength() != null) {
            response.contentLength(pdf.contentLength());
        }
        return response.body(new InputStreamResource(pdf.stream()));
    }

    private static String inlineDisposition(String filename) {
        var disposition = ContentDisposition.inline();
        if (!StringUtils.hasText(filename)) {
            return disposition.build().toString();
        }
        var extractedName = StringUtils.getFilename(filename.replace('\\', '/'));
        if (!StringUtils.hasText(extractedName)) {
            return disposition.build().toString();
        }
        var name = extractedName.replaceAll("\\p{Cntrl}", "");
        if (StringUtils.hasText(name) && !".".equals(name) && !"..".equals(name)) {
            var charset = StandardCharsets.US_ASCII.newEncoder().canEncode(name)
                ? StandardCharsets.US_ASCII : StandardCharsets.UTF_8;
            disposition.filename(name, charset);
        }
        return disposition.build().toString();
    }
}
