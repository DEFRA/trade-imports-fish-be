package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.IOException;
import java.util.List;

public record SubmitNotificationRequest(
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String organisationId,
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String acceptedByUserId,
    @Valid Importer importer,
    @NotNull @PositiveOrZero @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer concurrencyToken,
    @Valid @NotNull Declaration declaration,
    @Pattern(regexp = "(?s).*\\S.*") @JsonDeserialize(using = StrictStringDeserializer.class) String agentName,
    @Email @Pattern(regexp = "(?s).*\\S.*") @JsonDeserialize(using = StrictStringDeserializer.class) String agentEmail
) {
    @AssertTrue(message = "Supply importer contact or both agentName and agentEmail, not both")
    public boolean isSubmittingContactValid() {
        return agentName == null
            ? importer != null && agentEmail == null
            : importer == null && agentEmail != null;
    }

    public record Importer(
        @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String name,
        @NotBlank @Email @JsonDeserialize(using = StrictStringDeserializer.class) String email
    ) {}

    public record Declaration(
        @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String optionVersion,
        @NotEmpty List<@NotNull @Valid Statement> statements
    ) {}

    public record Statement(
        @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String code,
        @NotNull @JsonDeserialize(using = StrictBooleanDeserializer.class) Boolean accepted
    ) {}

    static final class StrictIntegerDeserializer extends StdScalarDeserializer<Integer> {
        StrictIntegerDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return parser.getIntValue();
            }
            throw MismatchedInputException.from(parser, Integer.class, "Expected a JSON integer");
        }
    }

    static final class StrictBooleanDeserializer extends StdScalarDeserializer<Boolean> {
        StrictBooleanDeserializer() {
            super(Boolean.class);
        }

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_TRUE) || parser.hasToken(JsonToken.VALUE_FALSE)) {
                return parser.getBooleanValue();
            }
            throw MismatchedInputException.from(parser, Boolean.class, "Expected a JSON boolean");
        }
    }
}
