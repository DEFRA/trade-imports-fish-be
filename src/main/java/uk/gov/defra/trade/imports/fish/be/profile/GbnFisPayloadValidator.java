package uk.gov.defra.trade.imports.fish.be.profile;

import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.SCHEMA_LOCATION;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.PathType;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/** Validates payloads against the GBN-FIS profile schemas, with format checks on (they are off by default in 2020-12). */
@Component
public class GbnFisPayloadValidator {
    private final JsonSchema draft;
    private final JsonSchema submitted;

    public GbnFisPayloadValidator() {
        var factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        var config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true)
            .pathType(PathType.JSON_POINTER).build();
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

    /**
     * Submission failures keyed by the JSON pointer of the missing or invalid value, for the caller to show. The
     * messages name the rule that failed, never the submitted value.
     */
    public Map<String, String> submittedErrors(JsonNode payload) {
        Map<String, String> errors = new TreeMap<>();
        for (ValidationMessage failure : submitted.validate(payload)) {
            errors.putIfAbsent(errorPath(failure), "Does not meet the submission requirement: " + failure.getType());
        }
        return errors;
    }

    public void requireValidDraft(JsonNode payload) {
        List<String> violations = draftViolations(payload);
        if (!violations.isEmpty()) {
            throw new InvalidProfilePayloadException(violations);
        }
    }

    /** The pointer of the failing value; for a missing property, the pointer of the property itself. */
    public static String errorPath(ValidationMessage failure) {
        String path = failure.getInstanceLocation().toString();
        String property = failure.getProperty();
        if ("not".equals(failure.getType())) {
            var forbidden = failure.getSchemaNode();
            var required = forbidden.path("required");
            if (forbidden.size() == 1 && required.isArray() && required.size() == 1) {
                property = required.get(0).textValue();
            }
        }
        return property == null ? path : path + "/" + property.replace("~", "~0").replace("/", "~1");
    }

    private static List<String> messages(JsonSchema schema, JsonNode payload) {
        return schema.validate(payload).stream().map(ValidationMessage::getMessage).sorted().toList();
    }
}
