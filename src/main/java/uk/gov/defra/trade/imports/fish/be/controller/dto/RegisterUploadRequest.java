package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record RegisterUploadRequest(
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String organisationId,
    @NotBlank @Pattern(regexp = UuidText.REGEXP, message = "must be a UUID")
    @JsonDeserialize(using = StrictStringDeserializer.class) String uploadId
) {}
