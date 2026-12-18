package uk.gov.defra.trade.imports.fish.be.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.regex.Pattern;

@Schema(type = "string", pattern = UuidText.REGEXP, description = "UUID text, matched case-insensitively")
public record UuidText(String value) {
    public static final String REGEXP = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final Pattern PATTERN = Pattern.compile(REGEXP);

    public UuidText {
        if (!isValid(value)) {
            throw new IllegalArgumentException("Invalid UUID format");
        }
    }

    public static boolean isValid(String value) {
        return value != null && PATTERN.matcher(value).matches();
    }
}
