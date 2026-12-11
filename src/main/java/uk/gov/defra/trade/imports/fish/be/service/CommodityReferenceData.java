package uk.gov.defra.trade.imports.fish.be.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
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
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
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
    private final AtomicReference<FutureTask<Map<String, CommodityReference>>> cache = new AtomicReference<>();

    private record CommodityReference(String description, Map<String, SpeciesReference> speciesByCode) {}

    private record SpeciesReference(String commonName, String scientificName) {}

    public CommodityReferenceData(@Qualifier("commodityReferenceRestClient") RestClient client, ObjectMapper mapper,
        @Value("${reference-data.api-url}") String apiUrl, @Value("${reference-data.commodities-path}") String commoditiesPath,
        @Value("${ENVIRONMENT:}") String environment) {
        this.client = client;
        this.reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.apiUrl = apiUrl;
        this.commoditiesPath = commoditiesPath;
        this.allowSeed = SEEDED_ENVIRONMENTS.contains(environment);
    }

    public List<Commodity> resolveSelections(List<CommodityFields> commodities) {
        validateUniqueCodes(commodities);
        var referenceData = getCommodities();
        List<Commodity> resolved = new ArrayList<>(commodities.size());
        for (int i = 0; i < commodities.size(); i++) {
            var commodity = commodities.get(i);
            var reference = referenceData.get(normalizeCode(commodity.commodityCode()));
            if (reference == null) {
                throw new InvalidCommoditySelectionException(commodityCodeField(i), "Unknown commodity code");
            }
            resolved.add(new Commodity(commodity.commodityCode(), reference.description(),
                resolveSpecies(commodity, reference.speciesByCode(), i),
                commodity.totalNetWeightKg(), commodity.totalNetFisheryProductWeightKg()));
        }
        return List.copyOf(resolved);
    }

    private static List<Species> resolveSpecies(CommodityFields commodity, Map<String, SpeciesReference> speciesByCode,
        int commodityIndex) {
        List<Species> resolved = new ArrayList<>(commodity.species().size());
        for (int i = 0; i < commodity.species().size(); i++) {
            var species = commodity.species().get(i);
            var reference = speciesByCode.get(normalizeCode(species.speciesCode()));
            if (reference == null) {
                throw new InvalidCommoditySelectionException(speciesCodeField(commodityIndex, i),
                    "Species is not listed for commodity");
            }
            resolved.add(new Species(species.speciesCode(), reference.commonName(), reference.scientificName(),
                species.netWeightKg(), species.netFisheryProductWeightKg()));
        }
        return List.copyOf(resolved);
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

    private Map<String, CommodityReference> getCommodities() {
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
                default -> new CommodityReferenceDataUnavailableException(
                    "Could not read seeded commodity reference data", error.getCause());
            };
        }
    }

    private Map<String, CommodityReference> loadCommodities() throws IOException {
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

    private Map<String, CommodityReference> readCommodities(InputStream input) throws IOException {
        JsonNode data = reader.readTree(input);
        if (!data.isArray() || data.isEmpty()) {
            throw new CommodityReferenceDataUnavailableException("Invalid commodity reference data");
        }
        Map<String, CommodityReference> commodities = new HashMap<>();
        for (JsonNode commodity : data) {
            JsonNode code = commodity.path("code");
            JsonNode name = commodity.path("name");
            JsonNode species = commodity.path("species");
            if (!nonBlankText(code) || !nonBlankText(name) || !species.isArray()) {
                throw new CommodityReferenceDataUnavailableException("Invalid commodity reference data");
            }
            var reference = new CommodityReference(name.textValue(), readSpecies(species));
            if (commodities.putIfAbsent(normalizeCode(code.textValue()), reference) != null) {
                throw new CommodityReferenceDataUnavailableException("Duplicate commodity code in reference data");
            }
        }
        return Map.copyOf(commodities);
    }

    private static Map<String, SpeciesReference> readSpecies(JsonNode data) {
        Map<String, SpeciesReference> speciesByCode = new HashMap<>();
        Set<String> names = new HashSet<>();
        for (JsonNode species : data) {
            JsonNode code = species.path("faoCode");
            JsonNode name = species.path("commonName");
            JsonNode scientificName = species.path("scientificName");
            if (!nonBlankText(code) || !nonBlankText(name)
                || !(scientificName.isMissingNode() || scientificName.isNull() || scientificName.isTextual())) {
                throw new CommodityReferenceDataUnavailableException("Invalid species reference data");
            }
            var reference = new SpeciesReference(name.textValue(),
                nonBlankText(scientificName) ? scientificName.textValue() : null);
            if (speciesByCode.putIfAbsent(normalizeCode(code.textValue()), reference) != null
                || !names.add(normalizeCode(WHITESPACE_RUN.matcher(name.textValue()).replaceAll(" ")))) {
                throw new CommodityReferenceDataUnavailableException("Ambiguous species reference data");
            }
        }
        return Map.copyOf(speciesByCode);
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
