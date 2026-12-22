package uk.gov.defra.trade.imports.fish.be.service;

import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;

@Component
public class InspectionPortResolver {
    // Java whitespace controls and Unicode separators, including non-breaking spaces, in both regex engines.
    private static final String PORT_WHITESPACE = "[\\x09-\\x0D\\x1C-\\x1F\\p{Z}]*";
    // TODO: Match organisations to UN/LOCODE values once portOfEntry stores codes instead of names.
    private static final Map<String, String> PORT_BY_ORGANISATION_ID = Map.of(
        "7c9e6679-7425-40de-944b-e07fc1f90ae7", "Grimsby",
        "b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05", "Dover");

    public String portFor(String organisationId) {
        String port = PORT_BY_ORGANISATION_ID.get(organisationId);
        if (port == null) {
            throw new InspectionForbiddenException();
        }
        return port;
    }

    static Pattern portPattern(String port) {
        return Pattern.compile("^" + PORT_WHITESPACE + Pattern.quote(port) + PORT_WHITESPACE + "\\z",
            Pattern.CASE_INSENSITIVE);
    }
}
