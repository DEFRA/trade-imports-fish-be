package uk.gov.defra.trade.imports.fish.be.exceptions;

public class InspectionForbiddenException extends RuntimeException {
    public InspectionForbiddenException() {
        super("Not authorised for this inspection");
    }
}
