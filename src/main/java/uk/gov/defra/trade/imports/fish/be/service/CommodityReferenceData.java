package uk.gov.defra.trade.imports.fish.be.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import uk.gov.defra.trade.imports.fish.be.controller.dto.CommodityFields;
import uk.gov.defra.trade.imports.fish.be.exceptions.CommodityReferenceDataUnavailableException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InvalidCommoditySelectionException;

@Service
@Slf4j
public class CommodityReferenceData {
    private static final Set<String> SEEDED_ENVIRONMENTS = Set.of("local", "dev", "test", "perf-test", "ext-test");
    private static final ClassPathResource SEED = new ClassPathResource("reference-data/commodities.json");
    private static final String WHITESPACE = "[\\p{Z}\\t\\n\\x0B\\f\\r\\uFEFF]";
    private static final Pattern EDGE_WHITESPACE = Pattern.compile("(\\A" + WHITESPACE + "+)|(" + WHITESPACE + "+\\z)");
    private static final Pattern WHITESPACE_RUN = Pattern.compile(WHITESPACE + "+");

    private final RestClient client;
    private final ObjectReader reader;
    private final String apiUrl;
    private final String commoditiesPath;
    private final boolean allowSeed;
    private final AtomicReference<FutureTask<Map<String, Set<String>>>> cache = new AtomicReference<>();

    public CommodityReferenceData(@Qualifier("commodityReferenceRestClient") RestClient client, ObjectMapper mapper,
        @Value("${reference-data.api-url}") String apiUrl, @Value("${reference-data.commodities-path}") String commoditiesPath,
        @Value("${ENVIRONMENT:}") String environment) {
        this.client = client;
        this.reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.apiUrl = apiUrl;
        this.commoditiesPath = commoditiesPath;
        this.allowSeed = SEEDED_ENVIRONMENTS.contains(environment);
    }

    public void validateSelections(List<CommodityFields> commodities) {
        validateUniqueCodes(commodities);
        var reference = getCommodities();
        for (int i = 0; i < commodities.size(); i++) {
            var commodity = commodities.get(i);
            var speciesCodes = reference.get(normalizeCode(commodity.commodityCode()));
            if (speciesCodes == null) {
                throw new InvalidCommoditySelectionException(commodityCodeField(i), "Unknown commodity code");
            }
            for (int j = 0; j < commodity.species().size(); j++) {
                if (!speciesCodes.contains(normalizeCode(commodity.species().get(j).speciesCode()))) {
                    throw new InvalidCommoditySelectionException(speciesCodeField(i, j),
                        "Species is not listed for commodity");
                }
            }
        }
    }

    private static void validateUniqueCodes(List<CommodityFields> commodities) {
        Set<String> commodityCodes = new HashSet<>();
        for (int i = 0; i < commodities.size(); i++) {
            var commodity = commodities.get(i);
            if (!commodityCodes.add(normalizeCode(commodity.commodityCode()))) {
                throw new InvalidCommoditySelectionException(commodityCodeField(i), "Duplicate commodity code");
            }
            Set<String> speciesCodes = new HashSet<>();
            for (int j = 0; j < commodity.species().size(); j++) {
                if (!speciesCodes.add(normalizeCode(commodity.species().get(j).speciesCode()))) {
                    throw new InvalidCommoditySelectionException(speciesCodeField(i, j),
                        "Duplicate species code for commodity");
                }
            }
        }
    }

    private Map<String, Set<String>> getCommodities() {
        // Concurrent requests share one load; only successful loads stay cached.
        var task = cache.updateAndGet(existing -> existing == null ? new FutureTask<>(this::loadCommodities) : existing);
        task.run();
        try {
            return task.get();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new CommodityReferenceDataUnavailableException("Interrupted waiting for commodity reference data", error);
        } catch (ExecutionException error) {
            cache.compareAndSet(task, null);
            throw switch (error.getCause()) {
                case RuntimeException cause -> cause;
                case Error cause -> throw cause;
                default -> new IllegalStateException("Unexpected error loading commodity reference data", error.getCause());
            };
        }
    }

    private Map<String, Set<String>> loadCommodities() {
        try {
            return client.get().uri(endpoint()).exchange((request, response) -> {
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw new CommodityReferenceDataUnavailableException(
                        "Reference data API returned " + response.getStatusCode().value());
                }
                return readCommodities(response.getBody());
            });
        } catch (RestClientException | CommodityReferenceDataUnavailableException error) {
            if (!allowSeed) {
                throw new CommodityReferenceDataUnavailableException("Could not load commodity reference data", error);
            }
            log.warn("Using seeded commodity reference data", error);
            try (var input = SEED.getInputStream()) {
                return readCommodities(input);
            } catch (IOException errorReadingSeed) {
                throw new CommodityReferenceDataUnavailableException(
                    "Could not read seeded commodity reference data", errorReadingSeed);
            }
        }
    }

    private URI endpoint() {
        if (apiUrl.isBlank() || commoditiesPath.isBlank()) {
            throw new CommodityReferenceDataUnavailableException("Reference data API URL or commodities path is not set");
        }
        try {
            URI base = URI.create(apiUrl.strip());
            URI endpoint = base.resolve(commoditiesPath.strip());
            if (!isHttpUrl(base) || !isHttpUrl(endpoint)) {
                throw new IllegalArgumentException("Reference data requires an absolute HTTP(S) URL without credentials");
            }
            return endpoint;
        } catch (IllegalArgumentException error) {
            throw new CommodityReferenceDataUnavailableException("Invalid reference data API URL or commodities path", error);
        }
    }

    private static boolean isHttpUrl(URI uri) {
        return uri.getHost() != null && uri.getUserInfo() == null
            && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
    }

    private Map<String, Set<String>> readCommodities(InputStream input) throws IOException {
        JsonNode data = reader.readTree(input);
        if (data == null || !data.isArray() || data.isEmpty()) {
            throw new CommodityReferenceDataUnavailableException("Invalid commodity reference data");
        }
        Map<String, Set<String>> commodities = new HashMap<>();
        for (JsonNode commodity : data) {
            if (!nonBlankText(commodity.path("code")) || !nonBlankText(commodity.path("name"))
                || !commodity.path("species").isArray()) {
                throw new CommodityReferenceDataUnavailableException("Invalid commodity reference data");
            }
            String code = normalizeCode(commodity.path("code").textValue());
            if (commodities.putIfAbsent(code, readSpecies(commodity.path("species"))) != null) {
                throw new CommodityReferenceDataUnavailableException("Duplicate commodity code in reference data");
            }
        }
        return Map.copyOf(commodities);
    }

    private static Set<String> readSpecies(JsonNode data) {
        Set<String> codes = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (JsonNode species : data) {
            JsonNode code = species.path("faoCode");
            JsonNode name = species.path("commonName");
            JsonNode scientificName = species.path("scientificName");
            if (!nonBlankText(code) || !nonBlankText(name)
                || !(scientificName.isMissingNode() || scientificName.isNull() || scientificName.isTextual())) {
                throw new CommodityReferenceDataUnavailableException("Invalid species reference data");
            }
            if (!codes.add(normalizeCode(code.textValue()))
                || !names.add(normalizeCode(WHITESPACE_RUN.matcher(name.textValue()).replaceAll(" ")))) {
                throw new CommodityReferenceDataUnavailableException("Ambiguous species reference data");
            }
        }
        return Set.copyOf(codes);
    }

    private static boolean nonBlankText(JsonNode value) {
        return value.isTextual() && !strip(value.textValue()).isEmpty();
    }

    private static String normalizeCode(String code) {
        return strip(code).toLowerCase(Locale.ROOT);
    }

    private static String strip(String value) {
        return EDGE_WHITESPACE.matcher(value).replaceAll("");
    }

    private static String commodityCodeField(int index) {
        return "notification.commodities[" + index + "].commodityCode";
    }

    private static String speciesCodeField(int commodityIndex, int speciesIndex) {
        return "notification.commodities[" + commodityIndex + "].species[" + speciesIndex + "].speciesCode";
    }
}
