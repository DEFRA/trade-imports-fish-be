package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DocumentRef(
    String documentId,
    DocumentType documentType,
    String documentReference,
    String reviewStatus
) {}
