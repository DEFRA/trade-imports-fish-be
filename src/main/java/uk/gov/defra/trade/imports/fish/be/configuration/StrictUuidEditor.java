package uk.gov.defra.trade.imports.fish.be.configuration;

import java.beans.PropertyEditorSupport;
import java.util.Locale;
import java.util.UUID;
import uk.gov.defra.trade.imports.fish.be.controller.dto.UuidText;

/**
 * Accepts only canonical 8-4-4-4-12 hexadecimal UUIDs. {@link UUID#fromString} accepts shortened
 * forms such as {@code 1-1-1-1-1}, which must be rejected as invalid identifiers.
 */
public class StrictUuidEditor extends PropertyEditorSupport {
    @Override
    public void setAsText(String text) {
        if (!UuidText.isValid(text)) {
            throw new IllegalArgumentException("Invalid UUID format");
        }
        setValue(UUID.fromString(text.toLowerCase(Locale.ROOT)));
    }
}
