package uk.gov.defra.trade.imports.fish.be.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;

@Component
public class InspectionPortResolver {
    private static final Map<String, Set<String>> PORT_VALUES_BY_RELATIONSHIP_NAME = Map.of(
        "Port of Grimsby", Set.of("GBGSY", "GRIMSBY"),
        "Port of Dover", Set.of("GBDVR", "DOVER"));

    public Set<String> portValuesFor(Jwt jwt) {
        var claims = jwt.getClaims();
        if (!"trade-imports-fish-frontend".equals(claims.get("serviceId"))
            || !(claims.get("currentRelationshipId") instanceof String id)
            || !(claims.get("roles") instanceof List<?> roles)
            || !roles.contains(id + ":CompetentAuthority:3")
            || !(claims.get("relationships") instanceof List<?> relationships)) {
            throw new InspectionForbiddenException();
        }

        var activeRelationships = relationships.stream()
            .filter(String.class::isInstance).map(String.class::cast)
            .filter(entry -> entry.startsWith(id + ":"))
            .map(entry -> entry.split(":", -1)).toList();
        if (activeRelationships.size() != 1 || activeRelationships.getFirst().length != 6) {
            throw new InspectionForbiddenException();
        }
        Set<String> portValues = PORT_VALUES_BY_RELATIONSHIP_NAME.get(activeRelationships.getFirst()[2]);
        if (portValues == null) {
            throw new InspectionForbiddenException();
        }
        return portValues;
    }
}
