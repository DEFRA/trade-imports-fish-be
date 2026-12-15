package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

public enum FileStatus {
    @JsonProperty("pending") PENDING,
    @JsonProperty("complete") COMPLETE,
    @JsonProperty("rejected") REJECTED;

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static FileStatus fromValue(String value) {
        return switch (value) {
            case "pending" -> PENDING;
            case "complete" -> COMPLETE;
            case "rejected" -> REJECTED;
            case null -> null;
            default -> throw new IllegalArgumentException("Unknown file status");
        };
    }
}
