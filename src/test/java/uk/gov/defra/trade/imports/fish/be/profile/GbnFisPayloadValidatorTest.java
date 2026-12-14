package uk.gov.defra.trade.imports.fish.be.profile;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class GbnFisPayloadValidatorTest {
    private static final GbnFisPayloadValidator VALIDATOR = new GbnFisPayloadValidator();
    private static final String SUBMITTED = "gbn-fis-v1.submitted.sample.json";

    static Stream<String> drafts() {
        return Stream.of("gbn-fis-v1.draft.sample.json", "gbn-fis-v1.draft.fr-cc-018452.sample.json",
            "gbn-fis-v1.draft.es-cc-0412206.sample.json");
    }

    static Stream<String> submissions() {
        return Stream.of(SUBMITTED, "gbn-fis-v1.submitted-europe.sample.json",
            "gbn-fis-v1.submitted.fr-cc-018452.sample.json", "gbn-fis-v1.submitted.es-cc-0412206.sample.json");
    }

    @ParameterizedTest
    @MethodSource("drafts")
    void draftSamplesMeetTheProfileButNotSubmission(String sample) throws IOException {
        JsonNode payload = sample(sample);
        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
        assertThat(VALIDATOR.submittedViolations(payload)).isNotEmpty();
    }

    @ParameterizedTest
    @MethodSource("submissions")
    void submittedSamplesMeetTheProfileAndSubmission(String sample) throws IOException {
        JsonNode payload = sample(sample);
        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
        assertThat(VALIDATOR.submittedViolations(payload)).isEmpty();
    }

    @Test
    void rejectsTheFiveCharacterReference() throws IOException {
        ObjectNode payload = sample(SUBMITTED);
        ((ObjectNode) payload.path("exchangedDocument")).put("identifier", "GBN-FIS-26-AXN04");
        assertThat(VALIDATOR.draftViolations(payload)).singleElement().asString().contains("identifier");
    }

    @Test
    void checksFormatsSuchAsAnAbsoluteUrlId() throws IOException {
        ObjectNode payload = sample(SUBMITTED);
        ((ObjectNode) payload.at("/specifiedConsignment/importer")).put("urlId", "eori");
        assertThat(VALIDATOR.draftViolations(payload)).singleElement().asString().contains("urlId");
    }

    @Test
    void submissionNeedsTheImporterEoriAndTheVesselNameForSeaTransport() throws IOException {
        ObjectNode payload = sample(SUBMITTED);
        ((ObjectNode) payload.at("/specifiedConsignment/importer")).remove("identifier");
        ((ObjectNode) payload.at("/specifiedConsignment/mainCarriageLogisticsTransportMovement/0")).remove("vesselName");
        assertThat(VALIDATOR.draftViolations(payload)).isEmpty();
        assertThat(VALIDATOR.submittedViolations(payload)).hasSize(2)
            .anyMatch(message -> message.contains("identifier")).anyMatch(message -> message.contains("vesselName"));
    }

    private static ObjectNode sample(String name) throws IOException {
        try (InputStream in = GbnFisPayloadValidatorTest.class.getResourceAsStream("/gbn-fis-v1/samples/" + name)) {
            return (ObjectNode) new ObjectMapper().readTree(in);
        }
    }
}
