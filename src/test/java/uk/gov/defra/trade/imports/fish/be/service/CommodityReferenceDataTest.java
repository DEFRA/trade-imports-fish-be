package uk.gov.defra.trade.imports.fish.be.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CommodityFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SpeciesFields;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.exceptions.CommodityReferenceDataUnavailableException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InvalidCommoditySelectionException;

class CommodityReferenceDataTest {
    private static final String BASE_URL = "https://reference.example/api/";
    private static final String PATH = "commodities";
    private static final String LIVE_COMMODITIES = """
        [{"code":"12345678","name":"Salmon","species":[
          {"faoCode":"SAL","commonName":"Atlantic salmon","scientificName":null}]}]
        """;
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @ParameterizedTest
    @ValueSource(strings = {BASE_URL, "http://reference.example/api/"})
    void prefersLiveDataOverSeedAndReusesItAcrossRequests(String baseUrl) {
        server.expect(requestTo(baseUrl + PATH)).andRespond(withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON));
        var data = new CommodityReferenceData(builder.build(), new ObjectMapper(), baseUrl, PATH, "local");
        var unknownCommodity = salmon("03021400", "SAL");
        var unknownSpecies = salmon("12345678", "COD");

        assertThat(data.resolveSelections(salmon(" 12345678 ", "\u00a0sal "))).containsExactly(
            new Commodity(" 12345678 ", "Salmon",
                List.of(new Species("\u00a0sal ", "Atlantic salmon", null, 456.0, null)), 456.0, null));
        data.resolveSelections(salmon("12345678", "SAL"));
        assertThatThrownBy(() -> data.resolveSelections(unknownCommodity))
            .isInstanceOf(InvalidCommoditySelectionException.class).hasMessage("Unknown commodity code");
        assertThatThrownBy(() -> data.resolveSelections(unknownSpecies))
            .isInstanceOfSatisfying(InvalidCommoditySelectionException.class, error -> {
                assertThat(error).hasMessage("Species is not listed for commodity");
                assertThat(error.field()).isEqualTo("notification.commodities[0].species[0].speciesCode");
            });
        server.verify();
    }

    @ParameterizedTest
    @MethodSource
    void rejectsDuplicateSelectionsBeforeLoadingReferenceData(
        List<CommodityFields> selections, String field, String reason) {
        var data = referenceData("prod");

        assertThatThrownBy(() -> data.resolveSelections(selections))
            .isInstanceOfSatisfying(InvalidCommoditySelectionException.class, error -> {
                assertThat(error).hasMessage(reason);
                assertThat(error.field()).isEqualTo(field);
            });
        server.verify();
    }

    static Stream<Arguments> rejectsDuplicateSelectionsBeforeLoadingReferenceData() {
        var commodity = salmon("12345678", "SAL").getFirst();
        var duplicateCommodity = salmon(" 12345678 ", "SAL").getFirst();
        var duplicateSpecies = salmon("12345678", " sal ").getFirst().species().getFirst();
        var commodityWithDuplicateSpecies = new CommodityFields("12345678",
            List.of(commodity.species().getFirst(), duplicateSpecies), 912.0, null);
        return Stream.of(
            Arguments.of(List.of(commodity, duplicateCommodity), "notification.commodities[1].commodityCode",
                "Duplicate commodity code"),
            Arguments.of(List.of(commodityWithDuplicateSpecies), "notification.commodities[0].species[1].speciesCode",
                "Duplicate species code for commodity")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "dev", "test", "perf-test", "ext-test"})
    void fallsBackToTheFrontendSeedAndCachesItOnlyInAllowedEnvironments(String environment) {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var data = referenceData(environment);

        var commodity = data.resolveSelections(salmon("03021400", "SAL")).getFirst();
        assertThat(commodity.description()).startsWith("Fresh or chilled Atlantic salmon");
        assertThat(commodity.species()).containsExactly(new Species("SAL", "Atlantic salmon", "Salmo salar", 456.0, null));
        data.resolveSelections(salmon("03021400", "SAL"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod", "infra-dev", "management"})
    void doesNotUseTheSeedAndRetriesAnInvalidResponse(String environment) {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess("""
            [{"code":"03021400","name":"Salmon","species":[
              {"faoCode":"SAL","commonName":"Atlantic Salmon"},
              {"faoCode":"TRT","commonName":" atlantic   salmon "}]}]
            """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON));
        var data = referenceData(environment);
        var selection = salmon("03021400", "SAL");

        assertThatThrownBy(() -> data.resolveSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage("Ambiguous species reference data");
        data.resolveSelections(salmon("12345678", "SAL"));
        server.verify();
    }

    @Test
    void reportsAnUnreadableSeedAndRetriesTheLiveApi() throws IOException {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON));
        var mapper = mock(ObjectMapper.class);
        var reader = mock(ObjectReader.class, RETURNS_SELF);
        var readError = new IOException("Seed cannot be read");
        when(mapper.reader()).thenReturn(reader);
        when(reader.readTree(any(InputStream.class))).thenThrow(readError)
            .thenAnswer(invocation -> new ObjectMapper().readTree(invocation.<InputStream>getArgument(0)));
        var data = new CommodityReferenceData(builder.build(), mapper, BASE_URL, PATH, "local");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.resolveSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasMessage("Could not read seeded commodity reference data").hasCause(readError);
        data.resolveSelections(selection);
        server.verify();
    }

    @Test
    void propagatesUnexpectedErrorsWithoutCachingTheFailure() {
        var failure = new AssertionError("Reference client failed");
        server.expect(requestTo(BASE_URL + PATH)).andRespond(request -> {
            throw failure;
        });
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON));
        var data = referenceData("local");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.resolveSelections(selection)).isSameAs(failure);
        data.resolveSelections(selection);
        server.verify();
    }

    @Test
    void preservesInterruptStatusWithoutDiscardingTheSharedLoad() throws Exception {
        var requestStarted = new CountDownLatch(1);
        var releaseResponse = new CompletableFuture<Void>();
        server.expect(requestTo(BASE_URL + PATH)).andRespond(request -> {
            requestStarted.countDown();
            releaseResponse.join();
            return withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON).createResponse(request);
        });
        var data = referenceData("prod");
        var selection = salmon("12345678", "SAL");

        try (var executor = Executors.newSingleThreadExecutor()) {
            var loading = executor.submit(() -> data.resolveSelections(selection));
            try {
                assertThat(requestStarted.await(5, SECONDS)).isTrue();
                Thread.currentThread().interrupt();
                assertThatThrownBy(() -> data.resolveSelections(selection))
                    .isInstanceOf(CommodityReferenceDataUnavailableException.class)
                    .hasMessage("Interrupted waiting for commodity reference data")
                    .hasCauseInstanceOf(InterruptedException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
                releaseResponse.complete(null);
            }
            loading.get(5, SECONDS);
        }
        data.resolveSelections(selection);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        '' | commodities | Reference data API URL or commodities path is not set
        https://reference.example/api/ | '' | Reference data API URL or commodities path is not set
        /api/ | commodities | Reference data requires an absolute HTTP(S) URL without credentials
        https://reference.example/api/ | https://user@reference.example/api/commodities | Reference data requires an absolute HTTP(S) URL without credentials
        ftp://reference.example/api/ | commodities | Reference data requires an absolute HTTP(S) URL without credentials
        """)
    void rejectsInvalidEndpointConfiguration(String apiUrl, String path, String reason) {
        var data = new CommodityReferenceData(builder.build(), new ObjectMapper(), apiUrl, path, "prod");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.resolveSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage(reason);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        '' | Invalid commodity reference data
        {} | Invalid commodity reference data
        [] | Invalid commodity reference data
        [{"code":"  ","name":"Salmon","species":[]}] | Invalid commodity reference data
        [{"code":"12345678","species":[]}] | Invalid commodity reference data
        [{"code":"12345678","name":"Salmon","species":{}}] | Invalid commodity reference data
        [{"code":"12345678","name":"Salmon","species":[{"commonName":"Salmon"}]}] | Invalid species reference data
        [{"code":"12345678","name":"Salmon","species":[{"faoCode":"SAL","commonName":"  "}]}] | Invalid species reference data
        [{"code":"12345678","name":"Salmon","species":[{"faoCode":"SAL","commonName":"Salmon","scientificName":1}]}] | Invalid species reference data
        [{"code":"12345678","name":"Salmon","species":[{"faoCode":"SAL","commonName":"Atlantic salmon"},{"faoCode":" sal ","commonName":"Other salmon"}]}] | Ambiguous species reference data
        [{"code":"12345678","name":"Salmon","species":[]},{"code":" 12345678 ","name":"Trout","species":[]}] | Duplicate commodity code in reference data
        """)
    void rejectsInvalidReferenceDataInProduction(String response, String reason) {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        var data = referenceData("prod");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.resolveSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage(reason);
        server.verify();
    }

    private CommodityReferenceData referenceData(String environment) {
        return new CommodityReferenceData(builder.build(), new ObjectMapper(), BASE_URL, PATH, environment);
    }

    private static List<CommodityFields> salmon(String commodityCode, String speciesCode) {
        return List.of(new CommodityFields(commodityCode,
            List.of(new SpeciesFields(speciesCode, 456.0, null)), 456.0, null));
    }
}
