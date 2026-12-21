package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.ArrivalTiming;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.CommodityLine;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem.DocumentSummary;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsignmentDetailResponse(
    String reference,
    String status,
    Instant subbmitedAtDate,
    ArrivalTiming arrival,
    PartyIdentity importer,
    TransportSummary transport,
    String countryOfExport,
    List<CommodityLine> commodities,
    List<DocumentSummary> documents
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PartyIdentity(String name, String eori) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TransportSummary(String mode, String vesselName, String imoNumber, List<String> containerNumbers) {}
}
