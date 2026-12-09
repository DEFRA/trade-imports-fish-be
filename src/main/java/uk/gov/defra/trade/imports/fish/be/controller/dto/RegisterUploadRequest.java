package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterUploadRequest(
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String organisationId,
    @NotBlank @Size(max = 100) @Pattern(regexp = "^[A-Za-z0-9._-]+$")
    @JsonDeserialize(using = StrictStringDeserializer.class) String uploadId,
    @NotBlank @Size(max = 100) @Pattern(regexp = "^[A-Za-z0-9._-]+$")
    @JsonDeserialize(using = StrictStringDeserializer.class) String correlationId
) {}
