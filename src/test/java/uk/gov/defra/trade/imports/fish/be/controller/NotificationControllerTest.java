package uk.gov.defra.trade.imports.fish.be.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import uk.gov.defra.trade.imports.fish.be.configuration.StrictUuidBindingAdvice;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CommodityFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.PatchNotificationRequest;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SpeciesFields;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationStatus;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;
import uk.gov.defra.trade.imports.fish.be.exceptions.CommodityReferenceDataUnavailableException;
import uk.gov.defra.trade.imports.fish.be.exceptions.ConflictException;
import uk.gov.defra.trade.imports.fish.be.exceptions.GlobalExceptionHandler;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.service.NotificationService;
import uk.gov.defra.trade.imports.fish.be.service.DocumentService;

@ExtendWith(MockitoExtension.class)
class NotificationControllerTest {
    @Mock
    private NotificationService service;
    @Mock
    private DocumentService uploadSessionService;
    private MockMvc mvc;
    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        mvc = MockMvcBuilders.standaloneSetup(new NotificationController(service),
                new DocumentController(uploadSessionService))
            .setControllerAdvice(new GlobalExceptionHandler(), new StrictUuidBindingAdvice())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper)).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"VESSEL", "AIR_FREIGHT", "ROAD_VEHICLE"})
    void createsEachTransportMode(String mode) throws Exception {
        NotificationAggregate notification = notification();
        when(service.create(any(), any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(1,
                uk.gov.defra.trade.imports.fish.be.controller.dto.SaveNotificationRequest.class);
            notification.setNotification(new Notification(
                new Notification.Transport(request.notification().transport().mode())));
            return new NotificationService.CreationResult(notification, true);
        });
        mvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"" + mode + "\"}}}"))
            .andExpect(status().isCreated())
            .andExpect(header().string("Location", "/notifications/" + id))
            .andExpect(jsonPath("$.id").value(id.toString()))
            .andExpect(jsonPath("$.notification.transport.mode").value(mode))
            .andExpect(jsonPath("$.status").value("DRAFT"))
            .andExpect(jsonPath("$.createdAt").value("2026-11-16T16:00:00.123Z"))
            .andExpect(jsonPath("$.updatedAt").value("2026-11-16T16:00:00.123Z"))
            .andExpect(jsonPath("$.createdBy").doesNotExist())
            .andExpect(jsonPath("$.updatedBy").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"organisationId\":\"importer\"}",
        "{\"organisationId\":\" \",\"uploadId\":\"upload\"}",
        "{\"organisationId\":\"importer\",\"uploadId\":\"../file\"}",
        "{\"organisationId\":\"importer\",\"uploadId\":123}",
        "{\"organisationId\":123,\"uploadId\":\"upload\"}",
        "{\"organisationId\":\"importer\",\"uploadId\":\"upload\",\"correlationId\":\"corr\"}",
        "{\"organisationId\":\"importer\",\"uploadId\":\"upload\",\"unexpected\":true}"
    })
    void registrationRejectsInvalidBodies(String body) throws Exception {
        mvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(uploadSessionService);
    }

    @Test
    void registrationRejectsUploadIdsOver100Characters() throws Exception {
        String body = "{\"organisationId\":\"importer\",\"uploadId\":\"" + "a".repeat(101) + "\"}";
        mvc.perform(post("/notifications/{id}/document-uploads", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(uploadSessionService);
    }

    @Test
    void createsCanonicalTransportDraft() throws Exception {
        when(service.create(any(), any())).thenReturn(new NotificationService.CreationResult(notification(), true));
        mvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"organisationId":"importer","notification":{"transport":{"mode":"AIR_FREIGHT"}}}
                    """))
            .andExpect(status().isCreated())
            .andExpect(header().string("Location", "/notifications/" + id))
            .andExpect(jsonPath("$.notification.transport.mode").value("AIR_FREIGHT"))
            .andExpect(jsonPath("$.transportMethod").doesNotExist());
    }

    @Test
    void rejectsWhitespacePaddedTransportMode() throws Exception {
        String body = """
            {"organisationId":"importer","notification":{"transport":{"mode":" AIR_FREIGHT "}}}
            """;
        mvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest());
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void identicalReplayReturnsOk() throws Exception {
        when(service.create(any(), any())).thenReturn(new NotificationService.CreationResult(notification(), false));
        mvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isOk())
            .andExpect(header().string("Location", "/notifications/" + id));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}", "{\"organisationId\":\" \",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}",
        "{\"organisationId\":\"importer\"}",
        "{\"organisationId\":\"importer\",\"notification\":null}",
        "{\"organisationId\":\"importer\",\"notification\":{}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":null}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":null}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"air-freight\"}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":1}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"1\"}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":[\"AIR_FREIGHT\"]}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\",\"vesselName\":\"TEST\"}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"},\"arrival\":{}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}},\"status\":\"DRAFT\"}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}},\"id\":\"owned\"}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}},\"createdAt\":\"2026-01-01T00:00:00Z\"}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}},\"updatedAt\":\"2026-01-01T00:00:00Z\"}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}},\"creationRequest\":{}}",
        "{\"organisationId\":\"importer\",\"transportMethod\":\"air-freight\"}",
        "{\"organisationId\":123,\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}",
        "{\"organisationId\":1.5,\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}",
        "{\"organisationId\":true,\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}",
        "{\"organisationId\":{\"id\":\"importer\"},\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}{\"organisationId\":\"other\"}",
        "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}} garbage",
        "{broken"
    })
    void invalidBodiesReturnProblemDetailWithoutPersistence(String body) throws Exception {
        mvc.perform(post("/notifications").header("Idempotency-Key", id)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Validation Error"));
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Validation Error"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"notification\":null}",
        "{\"notification\":{\"transport\":null}}",
        "{\"notification\":{\"arrival\":null}}",
        "{\"notification\":{\"arrival\":{}}}",
        "{\"notification\":{\"arrival\":{\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":null,\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"felixstowe\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\" FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":123,\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-6-15\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"15/06/2099\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-02-30\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15T14:30\",\"expectedArrivalTime\":\"14:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"9:30\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"09:30:00\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"24:00\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:60\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\",\"borderControlPost\":\"FELIXSTOWE-BCP\"}}}",
        "{\"notification\":{\"arrival\":{\"portOfEntry\":\"FELIXSTOWE\",\"expectedArrivalDate\":\"2099-06-15\",\"expectedArrivalTime\":\"14:30\",\"expectedArrivalAt\":\"2099-06-15T13:30:00Z\"}}}"
    })
    void invalidArrivalPatchesAreRejectedWithoutPersistence(String notification) throws Exception {
        String body = "{\"organisationId\":\"importer\"," + notification.substring(1);
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Validation Error"));
        verifyNoInteractions(service);
    }

    @Test
    void impossibleArrivalDateReportsItsNestedValidationPath() throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"arrival":{
                  "portOfEntry":"FELIXSTOWE","expectedArrivalDate":"2099-02-30","expectedArrivalTime":"14:30"}}}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.arrival.expectedArrivalDate']").exists());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"countryOfExport\":\"no\",\"ched\":{\"reference\":\"CHEDP.GB.2026.1234567\"}}",
        "{\"countryOfExport\":null}",
        "{\"countryOfExport\":\"NO\",\"ched\":null}",
        "{\"countryOfExport\":\"NO\",\"ched\":{\"reference\":\"CHEDP.XI.2026.1234567\"}}",
        "{\"ched\":{\"reference\":\"CHEDP.GB.2026.1234567\"}}",
        "{\"countryOfExport\":\"NO\"}",
        "{\"countryOfExport\":\"FR\",\"ched\":{\"reference\":\"CHEDP.GB.2026.1234567\"}}",
        "{\"countryOfExport\":\"NO\",\"ched\":{\"reference\":\"CHEDP.GB.2026.1234567\"},\"exportRegion\":\"REST_OF_WORLD\"}",
        "{\"countryOfExport\":\"NO\",\"ched\":{}}",
        "{\"countryOfExport\":\"NO\",\"ched\":{\"reference\":null}}",
        "{\"countryOfExport\":\"NO\",\"ched\":{\"reference\":\"   \"}}"
    })
    void invalidCountryAndChedPatchesAreRejectedWithoutPersistence(String notification) throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":\"importer\",\"notification\":" + notification + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(service);
    }

    @Test
    void arrivalTimeSkippedByUkClocksGoingForwardIsRejected() throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"arrival":{
                  "portOfEntry":"FELIXSTOWE","expectedArrivalDate":"2099-03-29","expectedArrivalTime":"01:30"}}}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.arrival.expectedArrivalTime']").exists());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"123", "1.5", "true", "false"})
    void nonStringOrganisationIdIsRejectedOnUpdate(String organisationId) throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":" + organisationId
                    + ",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Validation Error"));
        verifyNoInteractions(service);
    }

    @Test
    void missingModeReportsItsNestedValidationPath() throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"organisationId\":\"importer\",\"notification\":{\"transport\":{}}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.transport.mode']").value("Transport mode is required"));
        verifyNoInteractions(service);
    }

    @Test
    void returnsTheNotificationAsAGbnFisProfilePayload() throws Exception {
        var payload = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
            .put("$model", "defra/certificate-internal/1").put("$type", "gbn-fis");
        payload.putObject("exchangedDocument").put("identifier", "GBN-FIS-26-AXN04J");
        when(service.findPayloadById(id, "importer")).thenReturn(payload);
        mvc.perform(get("/notifications/{id}/payload", id).header("X-Organisation-Id", "importer"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.$type").value("gbn-fis"))
            .andExpect(jsonPath("$.exchangedDocument.identifier").value("GBN-FIS-26-AXN04J"));
    }

    @Test
    void payloadOfAnUnknownNotificationIsNotFound() throws Exception {
        when(service.findPayloadById(id, "importer"))
            .thenThrow(new NotFoundException("Notification not found with id: " + id));
        mvc.perform(get("/notifications/{id}/payload", id).header("X-Organisation-Id", "importer"))
            .andExpect(status().isNotFound());
        mvc.perform(get("/notifications/{id}/payload", id)).andExpect(status().isBadRequest());
    }

    @Test
    void readsIncompleteCanonicalDraftWithoutRequiringTransport() throws Exception {
        NotificationAggregate draft = notification();
        draft.setNotification(new Notification(null));
        when(service.findById(id, "importer", null)).thenReturn(draft);
        mvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", "importer"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notification").isMap())
            .andExpect(jsonPath("$.notification.transport").doesNotExist());
    }

    @Test
    void patchDoesNotAcceptJsonMergePatchMediaType() throws Exception {
        mvc.perform(patch("/notifications/{id}", id)
                .contentType("application/merge-patch+json").content(validBody()))
            .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @MethodSource
    void invalidUpdatePayloadsAreRejected(String payload) throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Validation Error"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptsCommoditiesAsTheOnlySectionOfAPatch(boolean includeSubmittedNames) throws Exception {
        when(service.update(eq(id), any())).thenReturn(notification());
        String descriptionField = includeSubmittedNames ? "\"description\":\"Client description\"," : "";
        String nameFields = includeSubmittedNames ? "\"commonName\":\"\",\"scientificName\":\"   \"," : "";

        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400",%s
                  "species":[{"speciesCode":"MAC",%s"netWeightKg":12.5}],
                  "totalNetWeightKg":12.5
                }]}}
                """.formatted(descriptionField, nameFields)))
            .andExpect(status().isOk());

        var request = ArgumentCaptor.forClass(PatchNotificationRequest.class);
        verify(service).update(eq(id), request.capture());
        assertThat(request.getValue().notification().commodities()).containsExactly(
            new CommodityFields("03024400", java.util.List.of(new SpeciesFields("MAC", 12.5, null)), 12.5, null));
    }

    @ParameterizedTest
    @MethodSource
    void acceptsMatchingCommodityTotals(String fisheryTotal) throws Exception {
        when(service.update(eq(id), any())).thenReturn(notification());

        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[
                    {"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                     "netWeightKg":0.1,"netFisheryProductWeightKg":0.1},
                    {"speciesCode":"COD","commonName":"Cod","scientificName":"Gadus",
                     "netWeightKg":0.2,"netFisheryProductWeightKg":0.2},
                    {"speciesCode":"HAD","commonName":"Haddock","scientificName":"Melanogrammus",
                     "netWeightKg":1}
                  ],
                  "totalNetWeightKg":1.3%s
                }]}}
                """.formatted(fisheryTotal)))
            .andExpect(status().isOk());
        verify(service).update(eq(id), any());
    }

    static Stream<String> acceptsMatchingCommodityTotals() {
        return Stream.of("", ",\"totalNetFisheryProductWeightKg\":0.3");
    }

    @Test
    void acceptsZeroFisheryTotalWhenNoSpeciesHasAFisheryWeight() throws Exception {
        when(service.update(eq(id), any())).thenReturn(notification());
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5}],"totalNetWeightKg":12.5,"totalNetFisheryProductWeightKg":0
                }]}}
                """))
            .andExpect(status().isOk());
        verify(service).update(eq(id), any());
    }

    @Test
    void reportsBothMismatchedCommodityTotals() throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5,"netFisheryProductWeightKg":10}],
                  "totalNetWeightKg":999,"totalNetFisheryProductWeightKg":11
                }]}}
                """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.commodities[0].totalNetWeightKg']")
                .value("Total net weight must equal the sum of species weights"))
            .andExpect(jsonPath("$.errors['notification.commodities[0].totalNetFisheryProductWeightKg']")
                .value("Total net fishery product weight must equal the sum of species weights"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest(name = "{4}")
    @CsvSource({
        "1e309, 10, 12.5, 10, species[0].netWeightKg",
        "12.5, 1e309, 12.5, 10, species[0].netFisheryProductWeightKg",
        "12.5, 10, 1e309, 10, totalNetWeightKg",
        "12.5, 10, 12.5, 1e309, totalNetFisheryProductWeightKg"
    })
    void rejectsNonFiniteCommodityWeights(
        String netWeight, String fisheryWeight, String totalNetWeight, String totalFisheryWeight, String field
    ) throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":%s,"netFisheryProductWeightKg":%s}],
                  "totalNetWeightKg":%s,"totalNetFisheryProductWeightKg":%s
                }]}}
                """.formatted(netWeight, fisheryWeight, totalNetWeight, totalFisheryWeight)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['notification.commodities[0].%s']".formatted(field))
                .value("Weight must be finite"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "netWeightKg", "netFisheryProductWeightKg", "totalNetWeightKg", "totalNetFisheryProductWeightKg"
    })
    void rejectsQuotedCommodityWeights(String quotedField) throws Exception {
        String netWeight = quotedField.equals("netWeightKg") ? "\"12.5\"" : "12.5";
        String fisheryWeight = quotedField.equals("netFisheryProductWeightKg") ? "\"10\"" : "10";
        String totalNetWeight = quotedField.equals("totalNetWeightKg") ? "\"12.5\"" : "12.5";
        String totalFisheryWeight = quotedField.equals("totalNetFisheryProductWeightKg") ? "\"10\"" : "10";

        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":%s,"netFisheryProductWeightKg":%s}],
                  "totalNetWeightKg":%s,"totalNetFisheryProductWeightKg":%s
                }]}}
                """.formatted(netWeight, fisheryWeight, totalNetWeight, totalFisheryWeight)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Validation Error"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @MethodSource
    void invalidCommodityPatchesReportTheNestedField(String commodities, String path, String message)
        throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":%s}}
                """.formatted(commodities)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors['%s']".formatted(path)).value(message));
        verifyNoInteractions(service);
    }

    static Stream<Arguments> invalidCommodityPatchesReportTheNestedField() {
        return Stream.of(
            Arguments.of("[]", "notification.commodities", "Commodities list must not be empty"),
            Arguments.of("[null]", "notification.commodities[0]", "Commodity is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel","species":[null],"totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species[0]", "Species is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel","totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species", "At least one species is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel","species":[],"totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species", "At least one species is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Atlantic mackerel",
                    "scientificName":"Scomber scombrus","netWeightKg":12.5}]}]
                """, "notification.commodities[0].totalNetWeightKg", "Total net weight is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Atlantic mackerel",
                    "scientificName":"Scomber scombrus","netWeightKg":0}],
                  "totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species[0].netWeightKg", "Net weight must be greater than 0"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5,"netFisheryProductWeightKg":0}],"totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species[0].netFisheryProductWeightKg",
                "Net fishery product weight must be greater than 0"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber"}],
                  "totalNetWeightKg":12.5}]
                """, "notification.commodities[0].species[0].netWeightKg", "Net weight is required"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5}],"totalNetWeightKg":999}]
                """, "notification.commodities[0].totalNetWeightKg",
                "Total net weight must equal the sum of species weights"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5,"netFisheryProductWeightKg":10},
                    {"speciesCode":"COD","commonName":"Cod","scientificName":"Gadus","netWeightKg":1}],
                  "totalNetWeightKg":13.5,"totalNetFisheryProductWeightKg":11}]
                """, "notification.commodities[0].totalNetFisheryProductWeightKg",
                "Total net fishery product weight must equal the sum of species weights"),
            Arguments.of("""
                [{"commodityCode":"03024400","description":"Mackerel",
                  "species":[{"speciesCode":"MAC","commonName":"Mackerel","scientificName":"Scomber",
                    "netWeightKg":12.5}],"totalNetWeightKg":12.5,"totalNetFisheryProductWeightKg":1}]
                """, "notification.commodities[0].totalNetFisheryProductWeightKg",
                "Total net fishery product weight must equal the sum of species weights")
        );
    }

    @Test
    void oldPutRouteIsNotRetained() throws Exception {
        mvc.perform(put("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(service);
    }

    @Test
    void missingOrInvalidIdentifiersReturnBadRequest() throws Exception {
        mvc.perform(post("/notifications").contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/notifications").header("Idempotency-Key", "invalid")
                .contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/notifications/invalid").header("X-Organisation-Id", "importer")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void trailingContentIsRejectedOnUpdate() throws Exception {
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .content(validBody() + "{\"organisationId\":\"other\"}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1-1-1-1-1", "00000001-0001-0001-0001-1", "{12345678-1234-1234-1234-123456789012}",
        "12345678123412341234123456789012", "1234567g-1234-1234-1234-123456789012"})
    void nonCanonicalUuidsAreRejectedWithoutServiceInteraction(String uuid) throws Exception {
        mvc.perform(post("/notifications").header("Idempotency-Key", uuid)
                .contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.title").value("Validation Error"));
        mvc.perform(get("/notifications/{id}", uuid).header("X-Organisation-Id", "importer")).andExpect(status().isBadRequest());
        mvc.perform(patch("/notifications/{id}", uuid).contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void upperCaseCanonicalUuidIsAccepted() throws Exception {
        when(service.findById(id, "importer", null)).thenReturn(notification());
        mvc.perform(get("/notifications/{id}", id.toString().toUpperCase()).header("X-Organisation-Id", "importer"))
            .andExpect(status().isOk());
    }

    @Test
    void readsAndUpdatesExistingDraft() throws Exception {
        when(service.findById(id, "importer", null)).thenReturn(notification());
        when(service.update(any(), any())).thenReturn(notification());
        mvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", "importer")).andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value("GBN-FIS-26-AXN04J"));
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id.toString()));
    }

    @Test
    void missingDraftAndConflictsUseExistingProblemDetails() throws Exception {
        when(service.findById(id, "importer", null)).thenThrow(new NotFoundException("Missing draft"));
        mvc.perform(get("/notifications/{id}", id).header("X-Organisation-Id", "importer")).andExpect(status().isNotFound());
        when(service.update(any(), any())).thenThrow(new ConflictException("Different organisation"));
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content(validBody()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value("Resource Conflict"));
    }

    @Test
    void unavailableCommodityReferenceDataReturnsAServiceUnavailableProblem() throws Exception {
        when(service.update(any(), any()))
            .thenThrow(new CommodityReferenceDataUnavailableException("Reference endpoint failed"));
        mvc.perform(patch("/notifications/{id}", id).contentType(MediaType.APPLICATION_JSON).content("""
                {"organisationId":"importer","notification":{"commodities":[{
                  "commodityCode":"03021400","description":"Atlantic salmon",
                  "species":[{"speciesCode":"SAL","commonName":"Atlantic salmon","scientificName":"Salmo salar",
                    "netWeightKg":456}],"totalNetWeightKg":456}]}}
                """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.detail").value("Commodity reference data is unavailable. Please try again later."));
    }

    private NotificationAggregate notification() {
        return new NotificationAggregate(id.toString(), "GBN-FIS-26-AXN04J", NotificationStatus.DRAFT,
            "importer", Instant.parse("2026-11-16T16:00:00.123Z"),
            Instant.parse("2026-11-16T16:00:00.123Z"), TransportMode.AIR_FREIGHT);
    }

    private String validBody() {
        return "{\"organisationId\":\"importer\",\"notification\":{\"transport\":{\"mode\":\"AIR_FREIGHT\"}}}";
    }

    static Stream<String> invalidUpdatePayloadsAreRejected() {
        return Stream.of(
            """
            {"organisationId":"","notification":{"transport":{"mode":"AIR_FREIGHT"}}}
            """,
            """
            {"organisationId":" ","notification":{"transport":{"mode":"AIR_FREIGHT"}}}
            """,
            """
            {"organisationId":"importer","notification":null}
            """,
            """
            {"organisationId":"importer","notification":{}}
            """
        );
    }
}
