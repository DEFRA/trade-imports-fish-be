package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.IOException;
import java.util.List;

public record SubmitNotificationRequest(
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String organisationId,
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String acceptedByUserId,
    @NotNull @PositiveOrZero @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer concurrencyToken,
    @Valid @NotNull Declaration declaration
) {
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
            return (Integer) context.handleUnexpectedToken(Integer.class, parser);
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
            return (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
        }
    }
}
