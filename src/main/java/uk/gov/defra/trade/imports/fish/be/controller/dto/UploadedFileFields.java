package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import uk.gov.defra.trade.imports.fish.be.domain.FileStatus;
import uk.gov.defra.trade.imports.fish.be.domain.UploadedFile;

public record UploadedFileFields(
    @NotNull
    @Pattern(regexp = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}", message = "must be a UUID")
    @JsonDeserialize(using = StrictStringDeserializer.class) String fileId,
    @JsonDeserialize(using = StrictStringDeserializer.class) String filename,
    @JsonDeserialize(using = StrictStringDeserializer.class) String contentType,
    @NotNull FileStatus fileStatus,
    @PositiveOrZero @JsonDeserialize(using = ContentLengthDeserializer.class) Long contentLength,
    @JsonDeserialize(using = StrictStringDeserializer.class) String checksumSha256,
    @JsonDeserialize(using = StrictStringDeserializer.class) String detectedContentType,
    @JsonDeserialize(using = StrictStringDeserializer.class) String s3Key,
    @JsonDeserialize(using = StrictStringDeserializer.class) String s3Bucket,
    @JsonDeserialize(using = StrictStringDeserializer.class) String errorCode,
    @JsonDeserialize(using = StrictStringDeserializer.class) String errorMessage,
    @JsonDeserialize(using = RemovedDeserializer.class) Boolean removed,
    @JsonDeserialize(using = UploadStartedAtDeserializer.class) String uploadStartedAt
) {
    String normalisedFileId() {
        return fileId.toLowerCase(Locale.ROOT);
    }

    public UploadedFile toDomain() {
        return new UploadedFile(normalisedFileId(), filename, contentType, fileStatus, contentLength,
            checksumSha256, detectedContentType, s3Key, s3Bucket, errorCode, errorMessage, removed,
            uploadStartedAt, null);
    }

    static class ContentLengthDeserializer extends StdScalarDeserializer<Long> {
        ContentLengthDeserializer() {
            super(Long.class);
        }

        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return parser.getLongValue();
            }
            return (Long) context.handleUnexpectedToken(Long.class, parser);
        }
    }

    static class RemovedDeserializer extends StdScalarDeserializer<Boolean> {
        RemovedDeserializer() {
            super(Boolean.class);
        }

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken().isBoolean()) {
                return parser.getBooleanValue();
            }
            return (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
        }
    }

    static class UploadStartedAtDeserializer extends StdScalarDeserializer<String> {
        UploadStartedAtDeserializer() {
            super(String.class);
        }

        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return (String) context.handleUnexpectedToken(String.class, parser);
            }
            String value = parser.getText();
            try {
                var timestamp = OffsetDateTime.parse(value);
                if (ZoneOffset.UTC.equals(timestamp.getOffset())) {
                    // Store the exact instant: BSON dates would truncate sub-millisecond precision.
                    return timestamp.toInstant().toString();
                }
            } catch (DateTimeParseException exception) {
                throw context.weirdStringException(value, String.class, "must be an ISO-8601 UTC timestamp");
            }
            throw context.weirdStringException(value, String.class, "must be an ISO-8601 UTC timestamp");
        }

        @Override
        public String getNullValue(DeserializationContext context) throws JsonMappingException {
            return context.reportInputMismatch(String.class, "uploadStartedAt must not be null when supplied");
        }

        @Override
        public String getAbsentValue(DeserializationContext context) {
            return null;
        }
    }
}
