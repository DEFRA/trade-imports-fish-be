package uk.gov.defra.trade.imports.fish.be.service;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Year;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class ReferenceNumberGenerator {
    /** Crockford base32: digits and upper-case letters without I, L, O and U. */
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int SUFFIX_LENGTH = 6;
    private final Clock clock;
    private final SecureRandom random;

    @Autowired
    public ReferenceNumberGenerator() {
        this(Clock.systemUTC(), new SecureRandom());
    }

    ReferenceNumberGenerator(Clock clock, SecureRandom random) {
        this.clock = clock;
        this.random = random;
    }

    public String generate() {
        StringBuilder suffix = new StringBuilder(SUFFIX_LENGTH);
        for (int i = 0; i < SUFFIX_LENGTH; i++) {
            suffix.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return String.format(Locale.ROOT, "GBN-FIS-%02d-%s", Year.now(clock).getValue() % 100, suffix);
    }
}
