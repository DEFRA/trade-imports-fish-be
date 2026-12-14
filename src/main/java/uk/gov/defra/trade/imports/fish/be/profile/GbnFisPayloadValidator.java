package uk.gov.defra.trade.imports.fish.be.profile;

import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.SCHEMA_LOCATION;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.util.List;
import org.springframework.stereotype.Component;

/** Validates payloads against the GBN-FIS profile schemas, with format checks on (they are off by default in 2020-12). */
@Component
public class GbnFisPayloadValidator {
    private final JsonSchema draft;
    private final JsonSchema submitted;

    public GbnFisPayloadValidator() {
        var factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        var config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        draft = factory.getSchema(SchemaLocation.of(SCHEMA_LOCATION + "gbn-fis-v1.schema.json"), config);
        submitted = factory.getSchema(SchemaLocation.of(SCHEMA_LOCATION + "gbn-fis-v1.submitted.schema.json"), config);
        // Resolve every $ref now, so a broken schema set stops the service at start-up rather than on first use.
        draft.initializeValidators();
        submitted.initializeValidators();
    }

    /** Violations of the profile, which applies in every state from draft to submitted. */
    public List<String> draftViolations(JsonNode payload) {
        return messages(draft, payload);
    }

    /** Violations of the extra rules a payload must meet to be submitted. */
    public List<String> submittedViolations(JsonNode payload) {
        return messages(submitted, payload);
    }

    public void requireValidDraft(JsonNode payload) {
        List<String> violations = draftViolations(payload);
        if (!violations.isEmpty()) {
            throw new InvalidProfilePayloadException(violations);
        }
    }

    private static List<String> messages(JsonSchema schema, JsonNode payload) {
        return schema.validate(payload).stream().map(ValidationMessage::getMessage).sorted().toList();
    }
}
