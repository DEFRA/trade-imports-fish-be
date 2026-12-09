package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

public enum UploadStatus {
    @JsonProperty("initiated") INITIATED,
    @JsonProperty("pending") PENDING,
    @JsonProperty("ready") READY;

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static UploadStatus fromValue(String value) {
        return switch (value) {
            case "initiated" -> INITIATED;
            case "pending" -> PENDING;
            case "ready" -> READY;
            case null -> null;
            default -> throw new IllegalArgumentException("Unknown upload status");
        };
    }
}
