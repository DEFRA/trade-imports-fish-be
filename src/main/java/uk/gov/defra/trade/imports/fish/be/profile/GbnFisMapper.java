package uk.gov.defra.trade.imports.fish.be.profile;

import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.AIRPLANE_FLIGHT_NUMBER;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.BCP_REFERENCE;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.CHED_DOCUMENT_TYPE;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.COMBINED_NOMENCLATURE;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.DECLARATION_STATEMENTS;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.DOCUMENT_TYPES;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.EORI;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.KILOGRAM;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.MODEL;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.ROAD_VEHICLE_REGISTRATION;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.SHIP_IMO_NUMBER;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.SPECIES;
import static uk.gov.defra.trade.imports.fish.be.profile.GbnFisProfile.TYPE;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ContainerNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import uk.gov.defra.trade.imports.fish.be.domain.Arrival;
import uk.gov.defra.trade.imports.fish.be.domain.Commodity;
import uk.gov.defra.trade.imports.fish.be.domain.DocumentRef;
import uk.gov.defra.trade.imports.fish.be.domain.ExportRegion;
import uk.gov.defra.trade.imports.fish.be.domain.Notification;
import uk.gov.defra.trade.imports.fish.be.domain.NotificationAggregate;
import uk.gov.defra.trade.imports.fish.be.domain.Species;
import uk.gov.defra.trade.imports.fish.be.domain.TransportMode;

/**
 * Builds the GBN-FIS profile payload (version 1) from the stored notification. The service keeps its own model and
 * maps to the profile, as the animals service does for GBN-AG. docs/gbn-fis-profile.md lists the mapping.
 */
@Component
public class GbnFisMapper {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    public ObjectNode toPayload(NotificationAggregate aggregate) {
        Notification notification = aggregate.getNotification();
        ObjectNode payload = JSON.objectNode();
        payload.put("$model", MODEL);
        payload.put("$type", TYPE);
        payload.set("exchangedDocument", exchangedDocument(aggregate, notification));
        payload.set("specifiedConsignment", consignment(notification));
        return payload;
    }

    private static ObjectNode exchangedDocument(NotificationAggregate aggregate, Notification notification) {
        ObjectNode document = JSON.objectNode();
        putText(document, "identifier", aggregate.getReference());
        if (aggregate.getStatus() != null) {
            document.put("notificationStatusCode", aggregate.getStatus().name());
        }
        if (aggregate.getSubmittedAt() != null) {
            document.put("issueDateTime", aggregate.getSubmittedAt().toString());
        }
        if (notification == null) {
            return document;
        }
        declaration(document, notification.declaration());
        ArrayNode documents = JSON.arrayNode();
        if (notification.documents() != null) {
            notification.documents().forEach(stored -> documents.add(referencedDocument(stored)));
        }
        if (notification.ched() != null && notification.ched().reference() != null) {
            documents.add(JSON.objectNode().put("typeCode", CHED_DOCUMENT_TYPE).put("urlId", DOCUMENT_TYPES)
                .put("identifier", notification.ched().reference()));
        }
        setIfNotEmpty(document, "referenceDocument", documents);
        return document;
    }

    private static ObjectNode referencedDocument(DocumentRef stored) {
        ObjectNode document = JSON.objectNode();
        if (stored.documentType() != null) {
            document.put("typeCode", stored.documentType().name());
        }
        document.put("urlId", DOCUMENT_TYPES);
        putText(document, "identifier", stored.documentReference());
        putText(document, "documentId", stored.documentId());
        putText(document, "reviewStatus", stored.reviewStatus());
        return document;
    }

    private static void declaration(ObjectNode document, Map<String, Object> declaration) {
        if (declaration == null) {
            return;
        }
        putText(document, "declarationOptionVersion", declaration.get("optionVersion"));
        ObjectNode authentication = JSON.objectNode();
        putText(authentication, "actualDateTime", declaration.get("acceptedAt"));
        ArrayNode clauses = JSON.arrayNode();
        if (declaration.get("statements") instanceof List<?> statements) {
            for (Object item : statements) {
                if (item instanceof Map<?, ?> statement) {
                    ObjectNode clause = JSON.objectNode();
                    putText(clause, "identifier", statement.get("code"));
                    clause.put("content", Boolean.TRUE.equals(statement.get("accepted")) ? "ACCEPTED" : "NOT_ACCEPTED");
                    clause.put("urlId", DECLARATION_STATEMENTS);
                    clauses.add(clause);
                }
            }
        }
        setIfNotEmpty(authentication, "includedClause", clauses);
        setIfNotEmpty(document, "firstSignatoryAuthentication", authentication);
    }

    private static ObjectNode consignment(Notification notification) {
        ObjectNode consignment = JSON.objectNode();
        if (notification == null) {
            return consignment;
        }
        setIfNotEmpty(consignment, "consignorParty", party(notification.exporter()));
        setIfNotEmpty(consignment, "importer", party(notification.importer()));
        putText(consignment, "landingType", notification.landingType());
        if (notification.countryOfExport() != null) {
            consignment.set("exportCountry",
                JSON.objectNode().set("code", JSON.objectNode().put("value", notification.countryOfExport())));
        }
        if (notification.exportRegion() != null) {
            consignment.put("exportRegion", notification.exportRegion() == ExportRegion.EU ? "EUROPE" : "REST_OF_WORLD");
        }
        Arrival arrival = notification.arrival();
        if (arrival != null && arrival.portOfEntry() != null) {
            consignment.set("unloadingBaseportLocation", JSON.objectNode().put("identifier", arrival.portOfEntry()));
        }
        if (arrival != null && arrival.borderControlPost() != null) {
            consignment.set("borderControlPostLocation",
                JSON.objectNode().put("identifier", arrival.borderControlPost()).put("urlId", BCP_REFERENCE));
        }
        ObjectNode movement = movement(notification.transport(), arrival);
        if (!movement.isEmpty()) {
            consignment.set("mainCarriageLogisticsTransportMovement", JSON.arrayNode().add(movement));
        }
        if (notification.transport() != null && notification.transport().containerNumbers() != null) {
            ArrayNode equipment = JSON.arrayNode();
            notification.transport().containerNumbers()
                .forEach(container -> equipment.add(JSON.objectNode().put("identifier", container)));
            setIfNotEmpty(consignment, "utilizedLogisticsTransportEquipment", equipment);
        }
        if (notification.commodities() != null) {
            ArrayNode items = JSON.arrayNode();
            notification.commodities().forEach(commodity -> items.add(consignmentItem(commodity)));
            setIfNotEmpty(consignment, "includedConsignmentItem", items);
        }
        return consignment;
    }

    private static ObjectNode movement(Notification.Transport transport, Arrival arrival) {
        ObjectNode movement = JSON.objectNode();
        if (transport != null) {
            TransportMode mode = transport.mode();
            if (mode != null) {
                movement.put("modeCode", modeCode(mode));
                switch (mode) {
                    case VESSEL -> putIdentifier(movement, transport.imoNumber(), SHIP_IMO_NUMBER);
                    case ROAD_VEHICLE -> putIdentifier(movement, transport.vehicleRegistration(), ROAD_VEHICLE_REGISTRATION);
                    case AIR_FREIGHT -> putIdentifier(movement, transport.flightNumber(), AIRPLANE_FLIGHT_NUMBER);
                }
            }
            putText(movement, "vesselName", transport.vesselName());
            if (transport.transportDocumentReference() != null) {
                movement.set("transportContractRelatedReferencedDocument", JSON.arrayNode()
                    .add(JSON.objectNode().put("identifier", transport.transportDocumentReference())));
            }
        }
        if (arrival != null && arrival.expectedArrivalAt() != null) {
            ObjectNode event = JSON.objectNode().put("scheduledOccurrenceDateTime", arrival.expectedArrivalAt().toString());
            if (arrival.portOfEntry() != null) {
                event.set("occurrenceLogisticsLocation", JSON.objectNode().put("identifier", arrival.portOfEntry()));
            }
            movement.set("arrivalEvent", JSON.arrayNode().add(event));
        }
        return movement;
    }

    /** UN/ECE Recommendation 19 transport mode codes. */
    private static int modeCode(TransportMode mode) {
        return switch (mode) {
            case VESSEL -> 1;
            case ROAD_VEHICLE -> 3;
            case AIR_FREIGHT -> 4;
        };
    }

    private static void putIdentifier(ObjectNode node, String identifier, String urlId) {
        if (identifier != null) {
            node.put("identifier", identifier).put("urlId", urlId);
        }
    }

    private static ObjectNode consignmentItem(Commodity commodity) {
        ArrayNode lines = JSON.arrayNode();
        List<Species> species = commodity.species() == null ? List.of() : commodity.species();
        for (int index = 0; index < species.size(); index++) {
            Species entry = species.get(index);
            ObjectNode line = JSON.objectNode().put("sequenceNumeric", index + 1);
            if (commodity.description() != null) {
                line.set("description", JSON.arrayNode().add(commodity.description()));
            }
            putText(line, "scientificName", entry.scientificName());
            if (entry.speciesCode() != null) {
                line.put("typeCode", entry.speciesCode()).put("urlId", SPECIES);
            }
            putText(line, "commonName", entry.commonName());
            setIfNotEmpty(line, "netWeight", weight(entry.netWeightKg()));
            setIfNotEmpty(line, "netFisheryProductWeight", weight(entry.netFisheryProductWeightKg()));
            if (commodity.commodityCode() != null) {
                line.set("applicableClassification", JSON.arrayNode().add(JSON.objectNode().put("systemId", "CN")
                    .set("classCode", JSON.objectNode().put("value", commodity.commodityCode())
                        .put("urlId", COMBINED_NOMENCLATURE))));
            }
            lines.add(line);
        }
        ObjectNode item = JSON.objectNode();
        setIfNotEmpty(item, "includedTradeLineItem", lines);
        return item;
    }

    private static ObjectNode weight(Double kilograms) {
        ObjectNode weight = JSON.objectNode();
        if (kilograms != null) {
            weight.put("value", BigDecimal.valueOf(kilograms).stripTrailingZeros().toPlainString())
                .put("unitCode", KILOGRAM);
        }
        return weight;
    }

    private static ObjectNode party(Map<String, Object> stored) {
        ObjectNode party = JSON.objectNode();
        if (stored == null) {
            return party;
        }
        putText(party, "name", stored.get("name"));
        if (stored.get("eori") != null) {
            party.put("identifier", stored.get("eori").toString()).put("urlId", EORI);
        }
        if (stored.get("address") instanceof Map<?, ?> address) {
            ObjectNode postal = JSON.objectNode();
            putText(postal, "lineOne", address.get("addressLine1"));
            putText(postal, "lineTwo", address.get("addressLine2"));
            putText(postal, "cityName", address.get("townOrCity"));
            putText(postal, "countrySubDivisionName", address.get("county"));
            putText(postal, "postcodeCode", address.get("postcode"));
            putText(postal, "countryId", address.get("countryCode"));
            setIfNotEmpty(party, "postalAddress", postal);
        }
        ObjectNode contact = JSON.objectNode();
        putText(contact, "personName", stored.get("contactName"));
        putText(contact, "emailURIUniversalCommunication", stored.get("email"));
        putText(contact, "telephoneUniversalCommunication", stored.get("phone"));
        if (!contact.isEmpty()) {
            party.set("definedContact", JSON.arrayNode().add(contact));
        }
        return party;
    }

    private static void putText(ObjectNode node, String field, Object value) {
        if (value instanceof Date date) {
            // Values in the untyped sections decode from BSON dates as java.util.Date; the profile needs ISO-8601.
            node.put(field, date.toInstant().toString());
        } else if (value != null) {
            node.put(field, value.toString());
        }
    }

    private static void setIfNotEmpty(ObjectNode node, String field, ContainerNode<?> value) {
        if (!value.isEmpty()) {
            node.set(field, value);
        }
    }
}
