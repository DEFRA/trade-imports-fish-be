package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsignmentListItem(
    String reference,
    String status,
    ArrivalTiming arrival,
    PartyName importer,
    String countryOfExport,
    List<CommodityLine> commodities,
    List<DocumentSummary> documents
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ArrivalTiming(String portOfEntry, Instant expectedArrivalAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PartyName(String name) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CommodityLine(
        String commodityCode,
        String description,
        Double totalNetWeightKg,
        List<SpeciesLine> species
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SpeciesLine(String speciesCode, String commonName, String scientificName, Double netWeightKg) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DocumentSummary(
        String documentId,
        String documentName,
        String documentType,
        String documentReference,
        String reviewStatus
    ) {}
}
