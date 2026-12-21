package uk.gov.defra.trade.imports.fish.be.service;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;

@Component
public class InspectionPortResolver {
    // Java whitespace controls and Unicode separators, including non-breaking spaces, in both regex engines.
    private static final String PORT_WHITESPACE = "[\\x09-\\x0D\\x1C-\\x1F\\p{Z}]*";
    private static final Map<String, Port> PORTS_BY_ID = Map.of(
        "7c9e6679-7425-40de-944b-e07fc1f90ae7", new Port("GBGSY", "Grimsby"),
        "b3f1a2d4-5e68-4c1b-9a37-2d8e4f6a1c05", new Port("GBDVR", "Dover"));

    private static final class Port {
        private final String name;
        private final Set<String> aliases;
        private final Pattern pattern;

        private Port(String code, String name) {
            this.name = name;
            aliases = Set.of(code, name.toUpperCase(Locale.ROOT));
            pattern = portPattern(aliases);
        }
    }

    public Set<String> portValuesFor(String authorization) {
        Port port = PORTS_BY_ID.get(authorization);
        if (port == null) {
            throw new InspectionForbiddenException();
        }
        return port.aliases;
    }

    static String displayName(String value) {
        if (value == null) {
            return null;
        }
        for (Port port : PORTS_BY_ID.values()) {
            if (port.pattern.matcher(value).matches()) {
                return port.name;
            }
        }
        return value;
    }

    static Pattern portPattern(Set<String> ports) {
        String aliases = ports.stream().map(Pattern::quote).collect(Collectors.joining("|"));
        return Pattern.compile("^" + PORT_WHITESPACE + "(?:" + aliases + ")" + PORT_WHITESPACE + "\\z",
            Pattern.CASE_INSENSITIVE);
    }
}
