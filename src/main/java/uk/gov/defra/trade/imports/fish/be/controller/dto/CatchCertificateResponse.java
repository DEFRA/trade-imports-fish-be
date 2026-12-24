package uk.gov.defra.trade.imports.fish.be.controller.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CatchCertificateResponse(
    String reference,
    String documentId,
    String documentName,
    String documentType,
    String documentReference,
    String reviewStatus,
    ArrivalPortAndDate arrival,
    CertificateTransport transport,
    String countryOfExport,
    PartyWithAddress exporter,
    PartyDetails importer,
    PartyDetails agent,
    List<CertificateCommodity> commodities
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ArrivalPortAndDate(String portOfEntry, String expectedArrivalDate) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CertificateTransport(
        String mode,
        String vesselName,
        String imoNumber,
        List<String> containerNumbers,
        String transportDocumentReference
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Address(
        String addressLine1,
        String addressLine2,
        String townOrCity,
        String county,
        String postcode,
        String countryCode
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PartyWithAddress(String name, Address address) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PartyDetails(
        String name,
        String contactName,
        String eori,
        String email,
        String phone,
        Address address
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CertificateCommodity(
        String commodityCode,
        String description,
        Double totalNetWeightKg,
        Double totalNetFisheryProductWeightKg,
        List<CertificateSpecies> species
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CertificateSpecies(
        String speciesCode,
        String commonName,
        String scientificName,
        Double netWeightKg,
        Double netFisheryProductWeightKg
    ) {}
}
