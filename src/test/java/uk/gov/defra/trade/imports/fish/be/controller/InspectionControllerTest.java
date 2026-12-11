package uk.gov.defra.trade.imports.fish.be.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.GlobalExceptionHandler;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;

@ExtendWith(MockitoExtension.class)
class InspectionControllerTest {
    private static final String REFERENCE = "GBN-FIS-26-AXN04";

    @Mock private ConsignmentService consignmentService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var mapper = JsonMapper.builder()
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
            .build();
        mvc = MockMvcBuilders.standaloneSetup(new InspectionController(consignmentService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
            .build();
    }

    @Test
    void getsConsignmentPageWithDefaultPagination() throws Exception {
        when(consignmentService.findAll(10, 0)).thenReturn("Fish values");

        mvc.perform(get("/consignments"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.message").value("Fish values"));

        verify(consignmentService).findAll(10, 0);
    }

    @Test
    void getsConsignmentByReference() throws Exception {
        when(consignmentService.findByReference(REFERENCE)).thenReturn("Fish values");

        mvc.perform(get("/consignments/{reference}", REFERENCE))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.message").value("Fish values"));

        verify(consignmentService).findByReference(REFERENCE);
    }

    @Test
    void returnsNotFoundWhenConsignmentPageIsEmpty() throws Exception {
        when(consignmentService.findAll(10, 0)).thenThrow(new NotFoundException("No consignments found"));

        mvc.perform(get("/consignments"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.title").value("Resource Not Found"));
    }

    @Test
    void returnsNotFoundWhenReferenceDoesNotExist() throws Exception {
        when(consignmentService.findByReference(REFERENCE))
            .thenThrow(new NotFoundException("Consignment not found with reference: " + REFERENCE));

        mvc.perform(get("/consignments/{reference}", REFERENCE))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.title").value("Resource Not Found"));
    }

    @Test
    void returnsBadRequestForInvalidPagination() throws Exception {
        when(consignmentService.findAll(0, 0))
            .thenThrow(new BadRequestException("limit must be between 1 and 100"));

        mvc.perform(get("/consignments").param("limit", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Validation Error"));
    }
}
