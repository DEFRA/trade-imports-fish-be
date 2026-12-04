package uk.gov.defra.trade.imports.fish.be.exceptions;

import java.util.Map;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class SubmissionValidationException extends RuntimeException {
    private final HttpStatus status;
    private final Map<String, String> errors;

    public SubmissionValidationException(HttpStatus status, Map<String, String> errors) {
        super("Notification submission validation failed");
        this.status = status;
        this.errors = Map.copyOf(errors);
    }
}
