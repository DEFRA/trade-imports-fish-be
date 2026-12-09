package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import uk.gov.defra.trade.imports.fish.be.domain.UploadStatus;

@ValidDocumentSet
public record CreateDocumentSetRequest(
    @NotBlank @JsonDeserialize(using = StrictStringDeserializer.class) String organisationId,
    @NotNull UploadStatus uploadStatus,
    @NotEmpty List<@NotNull @Valid UploadedFileFields> files
) {}
