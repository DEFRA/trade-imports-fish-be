package uk.gov.defra.trade.imports.fish.be.exceptions;

public class InvalidCommoditySelectionException extends RuntimeException {
    private final String field;

    public InvalidCommoditySelectionException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
