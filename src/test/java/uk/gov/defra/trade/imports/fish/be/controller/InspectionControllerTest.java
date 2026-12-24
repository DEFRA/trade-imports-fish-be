package uk.gov.defra.trade.imports.fish.be.controller;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListResponse;
import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;
import uk.gov.defra.trade.imports.fish.be.service.DocumentContentService.PdfContent;
import uk.gov.defra.trade.imports.fish.be.service.InspectionPortResolver;

@WebMvcTest(InspectionController.class)
@Import(InspectionPortResolver.class)
class InspectionControllerTest {
    private static final String REFERENCE = "GBN-FIS-26-AXN04";
    private static final String CONTENT_PATH = "/consignments/{ref}/documents/{id}/content";
    private static final String GRIMSBY_ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String DOVER_ID = "b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05";
    private static final String GRIMSBY = "Grimsby";

    @Autowired private MockMvc mvc;
    @MockitoBean private ConsignmentService service;

    private static ConsignmentListResponse listResponse() {
        return new ConsignmentListResponse(List.of(new ConsignmentListItem(REFERENCE, "IN_PROGRESS",
            new ConsignmentListItem.ArrivalTiming("Grimsby", Instant.parse("2026-11-30T06:00:00Z")),
            new ConsignmentListItem.PartyName("New England Seafood International Ltd"), "Iceland",
            List.of(new ConsignmentListItem.CommodityLine("03024400", "Mackerel, fresh or chilled", 2000.0,
                List.of(new ConsignmentListItem.SpeciesLine("MAC", "Atlantic mackerel", "Scomber scombrus",
                    1200.0)))),
            List.of(new ConsignmentListItem.DocumentSummary("CC-IS-2026-11021-01", null, "CATCH_CERTIFICATE",
                "ISL 2026 CC 004417", "COMPLETE")))), 10, 0, 31);
    }

    private static ConsignmentDetailResponse detailResponse() {
        return new ConsignmentDetailResponse(REFERENCE, "IN_PROGRESS", Instant.parse("2026-12-08T13:34:04.236Z"),
            new ConsignmentListItem.ArrivalTiming("Grimsby", Instant.parse("2026-11-30T06:00:00Z")),
            new ConsignmentDetailResponse.PartyIdentity("New England Seafood International Ltd", "GB123456789012"),
            new ConsignmentDetailResponse.TransportSummary("VESSEL", "NORDIC STAR", "9876543",
                List.of("MSCU1102101", "MSCU1102102")),
            "Iceland",
            List.of(new ConsignmentListItem.CommodityLine("03024400", "Mackerel, fresh or chilled", 2000.0,
                List.of(new ConsignmentListItem.SpeciesLine("MAC", "Atlantic mackerel", "Scomber scombrus",
                    1200.0)))),
            List.of(new ConsignmentListItem.DocumentSummary("CC-IS-2026-11021-01", "catch.pdf", "CATCH_CERTIFICATE",
                "ISL 2026 CC 004417", "COMPLETE")));
    }

    @Test
    void grimsbyRoutesPassTheAssignedPortNameToTheService() throws Exception {
        when(service.findAll(GRIMSBY, 10, 0)).thenReturn(listResponse());
        when(service.findByReference(GRIMSBY, REFERENCE)).thenReturn(detailResponse());

        mvc.perform(get("/consignments").header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.limit").value(10))
            .andExpect(jsonPath("$.offset").value(0))
            .andExpect(jsonPath("$.total").value(31))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].reference").value(REFERENCE))
            .andExpect(jsonPath("$.items[0].status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.items[0].submittedAtDate").doesNotExist())
            .andExpect(jsonPath("$.items[0].arrival.portOfEntry").value("Grimsby"))
            .andExpect(jsonPath("$.items[0].arrival.expectedArrivalAt").value("2026-11-30T06:00:00Z"))
            .andExpect(jsonPath("$.items[0].importer.name").value("New England Seafood International Ltd"))
            .andExpect(jsonPath("$.items[0].countryOfExport").value("Iceland"))
            .andExpect(jsonPath("$.items[0].commodities[0].commodityCode").value("03024400"))
            .andExpect(jsonPath("$.items[0].commodities[0].totalNetWeightKg").value(2000.0))
            .andExpect(jsonPath("$.items[0].commodities[0].totalNetFisheryProductWeightKg").doesNotExist())
            .andExpect(jsonPath("$.items[0].commodities[0].species[0].netWeightKg").value(1200.0))
            .andExpect(jsonPath("$.items[0].documents[0].documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.items[0].documents[0].reviewStatus").value("COMPLETE"))
            .andExpect(jsonPath("$.items[0].id").doesNotExist())
            .andExpect(jsonPath("$.items[0].importer.eori").doesNotExist());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value(REFERENCE))
            .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.submittedAtDate").value("2026-12-08T13:34:04.236Z"))
            .andExpect(jsonPath("$.subbmitedAtDate").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.arrival.portOfEntry").value("Grimsby"))
            .andExpect(jsonPath("$.arrival.expectedArrivalAt").value("2026-11-30T06:00:00Z"))
            .andExpect(jsonPath("$.importer.name").value("New England Seafood International Ltd"))
            .andExpect(jsonPath("$.importer.eori").value("GB123456789012"))
            .andExpect(jsonPath("$.importer.email").doesNotExist())
            .andExpect(jsonPath("$.transport.mode").value("VESSEL"))
            .andExpect(jsonPath("$.transport.vesselName").value("NORDIC STAR"))
            .andExpect(jsonPath("$.transport.imoNumber").value("9876543"))
            .andExpect(jsonPath("$.transport.containerNumbers[1]").value("MSCU1102102"))
            .andExpect(jsonPath("$.transport.transportDocumentReference").doesNotExist())
            .andExpect(jsonPath("$.countryOfExport").value("Iceland"))
            .andExpect(jsonPath("$.commodities[0].totalNetWeightKg").value(2000.0))
            .andExpect(jsonPath("$.commodities[0].species[0].speciesCode").value("MAC"))
            .andExpect(jsonPath("$.commodities[0].species[0].netWeightKg").value(1200.0))
            .andExpect(jsonPath("$.commodities[0].totalNetFisheryProductWeightKg").doesNotExist())
            .andExpect(jsonPath("$.documents[0].documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.documents[0].reviewStatus").value("COMPLETE"))
            .andExpect(jsonPath("$.documents[0].documentName").value("catch.pdf"))
            .andExpect(jsonPath("$.agent").doesNotExist())
            .andExpect(jsonPath("$.exporter").doesNotExist())
            .andExpect(jsonPath("$.submittedAt").doesNotExist())
            .andExpect(jsonPath("$.id").doesNotExist())
            .andExpect(jsonPath("$.message").doesNotExist());
        verify(service).findByReference(GRIMSBY, REFERENCE);
    }

    @Test
    void emptyPageIsOkWithEmptyItemsAndTotal() throws Exception {
        when(service.findAll(GRIMSBY, 10, 0)).thenReturn(new ConsignmentListResponse(List.of(), 10, 0, 0));

        mvc.perform(get("/consignments").header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void queryParametersCannotOverrideTheOrganisationsPort() throws Exception {
        when(service.findAll("Dover", 10, 0)).thenReturn(new ConsignmentListResponse(List.of(), 10, 0, 0));

        mvc.perform(get("/consignments").header(AUTHORIZATION, DOVER_ID)
                .param("port", GRIMSBY).param("ports", GRIMSBY))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

        verify(service).findAll("Dover", 10, 0);
    }

    @Test
    void documentRouteReturnsTheCertificatePayloadWithoutInternalFields() throws Exception {
        when(service.findCatchCertificate(GRIMSBY, REFERENCE, "doc-1")).thenReturn(certificateResponse());

        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1")
                .header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value(REFERENCE))
            .andExpect(jsonPath("$.documentId").value("doc-1"))
            .andExpect(jsonPath("$.documentName").value("catch.pdf"))
            .andExpect(jsonPath("$.documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.arrival.portOfEntry").value("Grimsby"))
            .andExpect(jsonPath("$.countryOfExport").value("Iceland"))
            .andExpect(jsonPath("$.importer.address.countryCode").value("United Kingdom"))
            .andExpect(jsonPath("$.submittedAtDate").doesNotExist())
            .andExpect(jsonPath("$.arrival.expectedArrivalDate").value("2026-11-30"))
            .andExpect(jsonPath("$.transport.transportDocumentReference").value("BL-ISL-2026-0318"))
            .andExpect(jsonPath("$.exporter.address.townOrCity").value("Akureyri"))
            .andExpect(jsonPath("$.importer.email").value("imports@nesi.example"))
            .andExpect(jsonPath("$.importer.address.postcode").value("DN37 9TU"))
            .andExpect(jsonPath("$.importer.address.addressLine2").doesNotExist())
            .andExpect(jsonPath("$.commodities[0].totalNetFisheryProductWeightKg").value(1900.0))
            .andExpect(jsonPath("$.commodities[0].species[0].netFisheryProductWeightKg").value(1150.0))
            .andExpect(jsonPath("$.message").doesNotExist())
            .andExpect(jsonPath("$.id").doesNotExist())
            .andExpect(jsonPath("$.creationRequest").doesNotExist())
            .andExpect(jsonPath("$.declaration").doesNotExist())
            .andExpect(jsonPath("$.catchArea").doesNotExist())
            .andExpect(jsonPath("$.flagState").doesNotExist());
        verify(service).findCatchCertificate(GRIMSBY, REFERENCE, "doc-1");
    }

    private static CatchCertificateResponse certificateResponse() {
        var address = new CatchCertificateResponse.Address("Genesis Way", null, "Healing, Grimsby", null,
            "DN37 9TU", "United Kingdom");
        return new CatchCertificateResponse(REFERENCE, "doc-1", "catch.pdf", "CATCH_CERTIFICATE", "ISL 2026 CC 004417",
            "COMPLETE", new CatchCertificateResponse.ArrivalPortAndDate("Grimsby", "2026-11-30"),
            new CatchCertificateResponse.CertificateTransport("VESSEL", "NORDIC STAR", "9876543",
                List.of("MSCU1102101"), "BL-ISL-2026-0318"),
            "Iceland",
            new CatchCertificateResponse.PartyWithAddress("Nordic Catch ehf",
                new CatchCertificateResponse.Address("Hafnarbakki 2", null, "Akureyri", null, "600", "Iceland")),
            new CatchCertificateResponse.PartyDetails("New England Seafood International Ltd", "Jamie Example",
                "GB123456789012", "imports@nesi.example", "+44 1472 000000", address),
            null,
            List.of(new CatchCertificateResponse.CertificateCommodity("03024400", "Mackerel, fresh or chilled",
                2000.0, 1900.0, List.of(new CatchCertificateResponse.CertificateSpecies(
                    "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0)))));
    }

    @Test
    void contentResponseEncodesTheOriginalFilenameWithoutPathOrHeaderCharacters() throws Exception {
        var bytes = "%PDF-1.7\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        when(service.openCatchCertificate(GRIMSBY, REFERENCE, "doc-1")).thenReturn(
            new PdfContent("C:\\uploads\\caf\u00e9\r\n.pdf", null, new ByteArrayInputStream(bytes)));

        mvc.perform(get(CONTENT_PATH, REFERENCE, "doc-1").header(AUTHORIZATION, GRIMSBY_ID)
                .accept(MediaType.APPLICATION_PDF))
            .andExpect(status().isOk())
            .andExpect(content().bytes(bytes))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                containsString("filename*=UTF-8''caf%C3%A9.pdf")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "uploads/", "uploads/.", "uploads/..", "uploads/\u0001"})
    void servesPdfInlineWithoutAnUnusableFilename(String filename) throws Exception {
        var bytes = "%PDF-1.7\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        when(service.openCatchCertificate(GRIMSBY, REFERENCE, "doc-1")).thenReturn(
            new PdfContent(filename, null, new ByteArrayInputStream(bytes)));

        mvc.perform(get(CONTENT_PATH, REFERENCE, "doc-1").header(AUTHORIZATION, GRIMSBY_ID)
                .accept(MediaType.APPLICATION_PDF))
            .andExpect(status().isOk())
            .andExpect(content().bytes(bytes))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"));
    }

    @Test
    void contentErrorsAreNotReturnedAsPdfs() throws Exception {
        when(service.openCatchCertificate(GRIMSBY, REFERENCE, "doc-1"))
            .thenThrow(new NotFoundException("Document not found"))
            .thenThrow(new InspectionForbiddenException())
            .thenThrow(new IllegalStateException("Storage error"));

        for (int code : List.of(404, 403, 500)) {
            mvc.perform(get(CONTENT_PATH, REFERENCE, "doc-1").header(AUTHORIZATION, GRIMSBY_ID)
                    .accept(MediaType.APPLICATION_PDF))
                .andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(code))
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/consignments", "/consignments/GBN-FIS-26-AXN04",
        "/consignments/GBN-FIS-26-AXN04/documents/doc-1", "/consignments/GBN-FIS-26-AXN04/documents/doc-1/content"})
    void requiresAuthorizationHeaderBeforeLookup(String path) throws Exception {
        mvc.perform(get(path))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/unauthorized"))
            .andExpect(jsonPath("$.detail").value("Authorization header is required"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "GRIMSBY", "GBDVR", "not-a-uuid", "Bearer " + GRIMSBY_ID,
        "00000000-0000-0000-0000-000000000000"})
    void rejectsUnmappedAuthorizationBeforeLookup(String value) throws Exception {
        mvc.perform(get("/consignments").header(AUTHORIZATION, value))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.type").value("https://api.cdp.defra.cloud/problems/forbidden"));
        mvc.perform(get("/consignments/{ref}", REFERENCE).header(AUTHORIZATION, value))
            .andExpect(status().isForbidden());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header(AUTHORIZATION, value))
            .andExpect(status().isForbidden());
        mvc.perform(get(CONTENT_PATH, REFERENCE, "doc-1").header(AUTHORIZATION, value))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void requiresOneMappedHeaderBeforeBindingPagination() throws Exception {
        mvc.perform(get("/consignments?limit=bad")).andExpect(status().isUnauthorized());
        mvc.perform(get("/consignments?limit=bad").header(AUTHORIZATION, GRIMSBY_ID, DOVER_ID))
            .andExpect(status().isForbidden());
        mvc.perform(get("/consignments?limit=bad").header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @CsvSource({"limit, 0, limit must be 1 or greater", "limit, -1, limit must be 1 or greater",
        "offset, -1, offset must be zero or greater"})
    void rejectsInvalidPaginationBeforeCallingTheService(String parameter, String value, String detail) throws Exception {
        mvc.perform(get("/consignments").header(AUTHORIZATION, GRIMSBY_ID).param(parameter, value))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(detail));
        verifyNoInteractions(service);
    }

    @Test
    void preservesResourceErrors() throws Exception {
        when(service.findByReference(GRIMSBY, REFERENCE))
            .thenThrow(new NotFoundException("Consignment not found"))
            .thenThrow(new InspectionForbiddenException());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isNotFound());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isForbidden());
    }

    @Test
    void preservesDocumentErrors() throws Exception {
        when(service.findCatchCertificate(GRIMSBY, REFERENCE, "doc-1"))
            .thenThrow(new NotFoundException("Document not found"))
            .thenThrow(new InspectionForbiddenException());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isNotFound());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header(AUTHORIZATION, GRIMSBY_ID))
            .andExpect(status().isForbidden());
    }
}
