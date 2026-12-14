package uk.gov.defra.trade.imports.fish.be.profile;

import java.util.List;

/** A payload built from a stored notification does not meet the GBN-FIS profile. A server fault, not a user error. */
public class InvalidProfilePayloadException extends IllegalStateException {
    private final transient List<String> violations;

    public InvalidProfilePayloadException(List<String> violations) {
        super("Notification does not conform to the GBN-FIS profile: " + String.join("; ", violations));
        this.violations = List.copyOf(violations);
    }

    public List<String> violations() {
        return violations;
    }
}
