package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record Notification(
    Transport transport,
    Arrival arrival,
    String landingType,
    String countryOfExport,
    ExportRegion exportRegion,
    Ched ched,
    List<Commodity> commodities,
    Map<String, Object> importer,
    Map<String, Object> exporter,
    List<Map<String, Object>> documents,
    Map<String, Object> declaration
) {
    public Notification(Transport transport) {
        this(transport, null, null, null, null, null, null, null, null, null, null);
    }

    public Notification withDeclaration(Map<String, Object> acceptedDeclaration) {
        return withSubmission(importer, acceptedDeclaration);
    }

    public Notification withSubmission(Map<String, Object> capturedImporter, Map<String, Object> acceptedDeclaration) {
        return new Notification(transport, arrival, landingType, countryOfExport, exportRegion,
            ched, commodities, capturedImporter, exporter, documents, acceptedDeclaration);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Transport(
        TransportMode mode,
        String vesselName,
        String imoNumber,
        String flightNumber,
        String vehicleRegistration,
        List<String> containerNumbers,
        String transportDocumentReference
    ) {
        public Transport(TransportMode mode) {
            this(mode, null, null, null, null, null, null);
        }
    }
}
