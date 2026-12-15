package uk.gov.defra.trade.imports.fish.be.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.HashMap;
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
    Map<String, Object> agent,
    String responsibleParty,
    Map<String, Object> exporter,
    List<Map<String, Object>> documents,
    Map<String, Object> declaration
) {
    public Notification(Transport transport) {
        this(transport, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public Notification withSubmission(Map<String, Object> capturedImporter, Map<String, Object> acceptedDeclaration) {
        return new Notification(transport, arrival, landingType, countryOfExport, exportRegion,
            ched, commodities, capturedImporter, agent, responsibleParty, exporter, documents, acceptedDeclaration);
    }

    public Notification withSubmittingAgent(String agentName, String agentEmail) {
        var details = agent == null ? new HashMap<String, Object>() : new HashMap<>(agent);
        details.put("name", agentName);
        if (agentEmail != null) {
            details.put("email", agentEmail);
        }
        return new Notification(transport, arrival, landingType, countryOfExport, exportRegion,
            ched, commodities, importer, details, "AGENT", exporter, documents, declaration);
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
