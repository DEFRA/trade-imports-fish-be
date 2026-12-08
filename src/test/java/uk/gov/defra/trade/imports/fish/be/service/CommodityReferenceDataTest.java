package uk.gov.defra.trade.imports.fish.be.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CommodityFields;
import uk.gov.defra.trade.imports.fish.be.controller.dto.SpeciesFields;
import uk.gov.defra.trade.imports.fish.be.exceptions.CommodityReferenceDataUnavailableException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InvalidCommoditySelectionException;

class CommodityReferenceDataTest {
    private static final String BASE_URL = "https://reference.example/api/";
    private static final String PATH = "commodities";
    private static final String LIVE_COMMODITIES = """
        [{"code":"12345678","name":"Salmon","species":[{"faoCode":"SAL","commonName":"Atlantic salmon"}]}]
        """;
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @Test
    void prefersLiveDataOverSeedAndReusesItAcrossRequests() {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(LIVE_COMMODITIES, MediaType.APPLICATION_JSON));
        var data = referenceData("local");
        var unknownCommodity = salmon("03021400", "SAL");

        data.validateSelections(salmon("12345678", "\u00a0sal "));
        data.validateSelections(salmon("12345678", "SAL"));
        assertThatThrownBy(() -> data.validateSelections(unknownCommodity))
            .isInstanceOf(InvalidCommoditySelectionException.class).hasMessage("Unknown commodity code");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "dev", "test", "perf-test", "ext-test"})
    void fallsBackToTheFrontendSeedAndCachesItOnlyInAllowedEnvironments(String environment) {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var data = referenceData(environment);

        data.validateSelections(salmon("03021400", "SAL"));
        data.validateSelections(salmon("03021400", "SAL"));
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

        assertThatThrownBy(() -> data.validateSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage("Ambiguous species reference data");
        data.validateSelections(salmon("12345678", "SAL"));
        server.verify();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        '' | commodities | Reference data API URL or commodities path is not set
        https://reference.example/api/ | '' | Reference data API URL or commodities path is not set
        /api/ | commodities | Reference data requires an absolute HTTP(S) URL without credentials
        https://reference.example/api/ | https://user@reference.example/api/commodities | Reference data requires an absolute HTTP(S) URL without credentials
        """)
    void rejectsInvalidEndpointConfiguration(String apiUrl, String path, String reason) {
        var data = new CommodityReferenceData(builder.build(), new ObjectMapper(), apiUrl, path, "prod");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.validateSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage(reason);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {} | Invalid commodity reference data
        [] | Invalid commodity reference data
        [{"code":"  ","name":"Salmon","species":[]}] | Invalid commodity reference data
        [{"code":"12345678","name":"Salmon","species":{}}] | Invalid commodity reference data
        [{"code":"12345678","name":"Salmon","species":[{"faoCode":"SAL","commonName":"Salmon","scientificName":1}]}] | Invalid species reference data
        [{"code":"12345678","name":"Salmon","species":[]},{"code":" 12345678 ","name":"Trout","species":[]}] | Duplicate commodity code in reference data
        """)
    void rejectsInvalidReferenceDataInProduction(String response, String reason) {
        server.expect(requestTo(BASE_URL + PATH)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        var data = referenceData("prod");
        var selection = salmon("12345678", "SAL");

        assertThatThrownBy(() -> data.validateSelections(selection))
            .isInstanceOf(CommodityReferenceDataUnavailableException.class)
            .hasRootCauseMessage(reason);
        server.verify();
    }

    private CommodityReferenceData referenceData(String environment) {
        return new CommodityReferenceData(builder.build(), new ObjectMapper(), BASE_URL, PATH, environment);
    }

    private static List<CommodityFields> salmon(String commodityCode, String speciesCode) {
        return List.of(new CommodityFields(commodityCode, "Salmon",
            List.of(new SpeciesFields(speciesCode, "Atlantic salmon", "Salmo salar", 456.0, null)), 456.0, null));
    }
}
