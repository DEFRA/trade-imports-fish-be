package uk.gov.defra.trade.imports.fish.be.service;

import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;

@Component
public class InspectionPortResolver {
    private static final Map<String, Set<String>> PORT_VALUES_BY_ID = Map.of(
        "7c9e6679-7425-40de-944b-e07fc1f90ae7", Set.of("GBGSY", "GRIMSBY"),
        "b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05", Set.of("GBDVR", "DOVER"));

    public Set<String> portValuesFor(String authorization) {
        Set<String> portValues = PORT_VALUES_BY_ID.get(authorization);
        if (portValues == null) {
            throw new InspectionForbiddenException();
        }
        return portValues;
    }
}
