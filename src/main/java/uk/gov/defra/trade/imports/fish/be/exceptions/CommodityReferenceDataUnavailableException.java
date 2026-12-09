package uk.gov.defra.trade.imports.fish.be.exceptions;

public class CommodityReferenceDataUnavailableException extends RuntimeException {

    public CommodityReferenceDataUnavailableException(String message) {
        super(message);
    }

    public CommodityReferenceDataUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
