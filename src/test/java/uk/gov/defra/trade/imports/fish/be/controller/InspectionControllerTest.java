package uk.gov.defra.trade.imports.fish.be.controller;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import uk.gov.defra.trade.imports.fish.be.configuration.InspectionSecurityConfig;
import uk.gov.defra.trade.imports.fish.be.controller.dto.CatchCertificateResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentDetailResponse;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListItem;
import uk.gov.defra.trade.imports.fish.be.controller.dto.ConsignmentListResponse;
import uk.gov.defra.trade.imports.fish.be.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.fish.be.exceptions.InspectionForbiddenException;
import uk.gov.defra.trade.imports.fish.be.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.fish.be.service.ConsignmentService;
import uk.gov.defra.trade.imports.fish.be.service.InspectionPortResolver;

@WebMvcTest(InspectionController.class)
@Import({InspectionSecurityConfig.class, InspectionPortResolver.class})
class InspectionControllerTest {
    private static final String REFERENCE = "GBN-FIS-26-AXN04";
    private static final String ID = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String RELATIONSHIP = ID + ":310100101:Port of Grimsby:1:External:0";
    private static final Set<String> GRIMSBY_PORTS = Set.of("GBGSY", "GRIMSBY");
    private static final String ISSUER = "https://issuer.example.test/";
    private static final String AUDIENCE = "inspection-test";
    private static HttpServer jwks;
    private static RSAKey key;

    @Autowired private MockMvc mvc;
    @MockitoBean private ConsignmentService service;

    @DynamicPropertySource
    static void trustTestIssuer(DynamicPropertyRegistry registry) throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test").generate();
        byte[] publicKeys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/keys", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, publicKeys.length);
                exchange.getResponseBody().write(publicKeys);
            }
        });
        jwks.start();
        registry.add("inspection.jwt.issuer", () -> ISSUER);
        registry.add("inspection.jwt.audience", () -> AUDIENCE);
        registry.add("inspection.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/keys");
    }

    @AfterAll
    static void stopKeyServer() {
        if (jwks != null) {
            jwks.stop(0);
        }
    }

    private JWTClaimsSet.Builder inspector() {
        return inspector(ID, "Port of Grimsby");
    }

    private JWTClaimsSet.Builder inspector(String relationshipId, String relationshipName) {
        String relationship = relationshipId + ":310100101:" + relationshipName + ":1:External:0";
        return new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject("test-inspector")
            .expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .claim("serviceId", "trade-imports-fish-frontend")
            .claim("currentRelationshipId", relationshipId)
            .claim("roles", List.of("other:Importer:1", relationshipId + ":CompetentAuthority:3"))
            .claim("relationships", List.of("other:1:Other port:1:External:0", relationship));
    }

    private String bearer(JWTClaimsSet.Builder claims, RSAKey signingKey) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
        jwt.sign(new RSASSASigner(signingKey));
        return "Bearer " + jwt.serialize();
    }

    private static ConsignmentListResponse listResponse() {
        return new ConsignmentListResponse(List.of(new ConsignmentListItem(REFERENCE, "SUBMITTED",
            new ConsignmentListItem.ArrivalTiming(Instant.parse("2026-11-30T06:00:00Z")),
            new ConsignmentListItem.PartyName("New England Seafood International Ltd"), "IS",
            List.of(new ConsignmentListItem.CommodityLine("03024400", "Mackerel, fresh or chilled", 2000.0,
                List.of(new ConsignmentListItem.SpeciesLine("MAC", "Atlantic mackerel", "Scomber scombrus",
                    1200.0)))),
            List.of(new ConsignmentListItem.DocumentSummary("CC-IS-2026-11021-01", "CATCH_CERTIFICATE",
                "ISL 2026 CC 004417", "COMPLETE")))), 10, 0, 31);
    }

    private static ConsignmentDetailResponse detailResponse() {
        return new ConsignmentDetailResponse(REFERENCE, "SUBMITTED",
            new ConsignmentListItem.ArrivalTiming(Instant.parse("2026-11-30T06:00:00Z")),
            new ConsignmentDetailResponse.PartyIdentity("New England Seafood International Ltd", "GB123456789012"),
            new ConsignmentDetailResponse.TransportSummary("VESSEL", "NORDIC STAR", "9876543",
                List.of("MSCU1102101", "MSCU1102102")),
            "IS",
            List.of(new ConsignmentListItem.CommodityLine("03024400", "Mackerel, fresh or chilled", 2000.0,
                List.of(new ConsignmentListItem.SpeciesLine("MAC", "Atlantic mackerel", "Scomber scombrus",
                    1200.0)))),
            List.of(new ConsignmentListItem.DocumentSummary("CC-IS-2026-11021-01", "CATCH_CERTIFICATE",
                "ISL 2026 CC 004417", "COMPLETE")));
    }

    @Test
    void grimsbyRoutesPassBothResolvedPortValuesToTheService() throws Exception {
        String token = bearer(inspector(), key);
        when(service.findAll(GRIMSBY_PORTS, 10, 0)).thenReturn(listResponse());
        when(service.findByReference(GRIMSBY_PORTS, REFERENCE)).thenReturn(detailResponse());

        mvc.perform(get("/consignments").header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.limit").value(10))
            .andExpect(jsonPath("$.offset").value(0))
            .andExpect(jsonPath("$.total").value(31))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].reference").value(REFERENCE))
            .andExpect(jsonPath("$.items[0].status").value("SUBMITTED"))
            .andExpect(jsonPath("$.items[0].arrival.expectedArrivalAt").value("2026-11-30T06:00:00Z"))
            .andExpect(jsonPath("$.items[0].importer.name").value("New England Seafood International Ltd"))
            .andExpect(jsonPath("$.items[0].countryOfExport").value("IS"))
            .andExpect(jsonPath("$.items[0].commodities[0].commodityCode").value("03024400"))
            .andExpect(jsonPath("$.items[0].commodities[0].totalNetWeightKg").value(2000.0))
            .andExpect(jsonPath("$.items[0].commodities[0].totalNetFisheryProductWeightKg").doesNotExist())
            .andExpect(jsonPath("$.items[0].commodities[0].species[0].netWeightKg").value(1200.0))
            .andExpect(jsonPath("$.items[0].documents[0].documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.items[0].documents[0].reviewStatus").value("COMPLETE"))
            .andExpect(jsonPath("$.items[0].id").doesNotExist())
            .andExpect(jsonPath("$.items[0].importer.eori").doesNotExist());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value(REFERENCE))
            .andExpect(jsonPath("$.status").value("SUBMITTED"))
            .andExpect(jsonPath("$.arrival.expectedArrivalAt").value("2026-11-30T06:00:00Z"))
            .andExpect(jsonPath("$.importer.name").value("New England Seafood International Ltd"))
            .andExpect(jsonPath("$.importer.eori").value("GB123456789012"))
            .andExpect(jsonPath("$.importer.email").doesNotExist())
            .andExpect(jsonPath("$.transport.mode").value("VESSEL"))
            .andExpect(jsonPath("$.transport.vesselName").value("NORDIC STAR"))
            .andExpect(jsonPath("$.transport.imoNumber").value("9876543"))
            .andExpect(jsonPath("$.transport.containerNumbers[1]").value("MSCU1102102"))
            .andExpect(jsonPath("$.transport.transportDocumentReference").doesNotExist())
            .andExpect(jsonPath("$.countryOfExport").value("IS"))
            .andExpect(jsonPath("$.commodities[0].totalNetWeightKg").value(2000.0))
            .andExpect(jsonPath("$.commodities[0].species[0].speciesCode").value("MAC"))
            .andExpect(jsonPath("$.commodities[0].species[0].netWeightKg").value(1200.0))
            .andExpect(jsonPath("$.commodities[0].totalNetFisheryProductWeightKg").doesNotExist())
            .andExpect(jsonPath("$.documents[0].documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.documents[0].reviewStatus").value("COMPLETE"))
            .andExpect(jsonPath("$.agent").doesNotExist())
            .andExpect(jsonPath("$.exporter").doesNotExist())
            .andExpect(jsonPath("$.submittedAt").doesNotExist())
            .andExpect(jsonPath("$.id").doesNotExist())
            .andExpect(jsonPath("$.message").doesNotExist());
        verify(service).findByReference(GRIMSBY_PORTS, REFERENCE);
    }

    @Test
    void emptyPageIsOkWithEmptyItemsAndTotal() throws Exception {
        when(service.findAll(GRIMSBY_PORTS, 10, 0)).thenReturn(new ConsignmentListResponse(List.of(), 10, 0, 0));

        mvc.perform(get("/consignments").header("Authorization", bearer(inspector(), key)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0))
            .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void resolvesDoverRelationshipToBothAcceptedPortValues() throws Exception {
        Set<String> doverPorts = Set.of("GBDVR", "DOVER");
        when(service.findAll(doverPorts, 10, 0)).thenReturn(new ConsignmentListResponse(List.of(), 10, 0, 0));

        mvc.perform(get("/consignments").header("Authorization",
                bearer(inspector("2", "Port of Dover"), key)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

        verify(service).findAll(doverPorts, 10, 0);
    }

    @Test
    void documentRouteReturnsTheCertificatePayloadWithoutInternalFields() throws Exception {
        when(service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1")).thenReturn(certificateResponse());

        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1")
                .header("Authorization", bearer(inspector(), key)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reference").value(REFERENCE))
            .andExpect(jsonPath("$.documentId").value("doc-1"))
            .andExpect(jsonPath("$.documentType").value("CATCH_CERTIFICATE"))
            .andExpect(jsonPath("$.arrival.portOfEntry").value("GBGSY"))
            .andExpect(jsonPath("$.arrival.expectedArrivalDate").value("2026-11-30"))
            .andExpect(jsonPath("$.transport.transportDocumentReference").value("BL-ISL-2026-0318"))
            .andExpect(jsonPath("$.exporter.address.townOrCity").value("Akureyri"))
            .andExpect(jsonPath("$.importer.email").value("imports@nesi.example"))
            .andExpect(jsonPath("$.importer.address.postcode").value("DN37 9TU"))
            .andExpect(jsonPath("$.importer.address.addressLine2").doesNotExist())
            .andExpect(jsonPath("$.commodities[0].totalNetFisheryProductWeightKg").value(1900.0))
            .andExpect(jsonPath("$.commodities[0].species[0].netFisheryProductWeightKg").value(1150.0))
            .andExpect(jsonPath("$.message").doesNotExist())
            .andExpect(jsonPath("$.id").doesNotExist())
            .andExpect(jsonPath("$.creationRequest").doesNotExist())
            .andExpect(jsonPath("$.declaration").doesNotExist())
            .andExpect(jsonPath("$.catchArea").doesNotExist())
            .andExpect(jsonPath("$.flagState").doesNotExist());
        verify(service).findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1");
    }

    private static CatchCertificateResponse certificateResponse() {
        var address = new CatchCertificateResponse.Address("Genesis Way", null, "Healing, Grimsby", null,
            "DN37 9TU", "GB");
        return new CatchCertificateResponse(REFERENCE, "doc-1", "CATCH_CERTIFICATE", "ISL 2026 CC 004417",
            "COMPLETE", new CatchCertificateResponse.ArrivalPortAndDate("GBGSY", "2026-11-30"),
            new CatchCertificateResponse.CertificateTransport("VESSEL", "NORDIC STAR", "9876543",
                List.of("MSCU1102101"), "BL-ISL-2026-0318"),
            "IS",
            new CatchCertificateResponse.PartyWithAddress("Nordic Catch ehf",
                new CatchCertificateResponse.Address("Hafnarbakki 2", null, "Akureyri", null, "600", "IS")),
            new CatchCertificateResponse.PartyDetails("New England Seafood International Ltd", "Jamie Example",
                "GB123456789012", "imports@nesi.example", "+44 1472 000000", address),
            null,
            List.of(new CatchCertificateResponse.CertificateCommodity("03024400", "Mackerel, fresh or chilled",
                2000.0, 1900.0, List.of(new CatchCertificateResponse.CertificateSpecies(
                    "MAC", "Atlantic mackerel", "Scomber scombrus", 1200.0, 1150.0)))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/consignments", "/consignments/GBN-FIS-26-AXN04",
        "/consignments/GBN-FIS-26-AXN04/documents/doc-1"})
    void requiresBearerToken(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void rejectsUntrustedOrInvalidTokensBeforeLookup() throws Exception {
        for (String token : List.of("Bearer malformed",
            bearer(inspector(), new RSAKeyGenerator(2048).generate()),
            bearer(inspector().issuer("https://other.example.test/"), key),
            bearer(inspector().audience("different-audience"), key),
            bearer(inspector().expirationTime(null), key),
            bearer(inspector().expirationTime(Date.from(Instant.now().minusSeconds(300))), key),
            bearer(inspector().notBeforeTime(Date.from(Instant.now().plusSeconds(180))), key))) {
            mvc.perform(get("/consignments").header("Authorization", token)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(service);
    }

    static Stream<Arguments> ineligibleClaims() {
        return Stream.of(
            Arguments.of("serviceId", "another-service"),
            Arguments.of("currentRelationshipId", "other"),
            Arguments.of("roles", List.of("other:CompetentAuthority:3")),
            Arguments.of("roles", List.of(ID + ":CompetentAuthority:30", ID + ":NotCompetentAuthority:3")),
            Arguments.of("roles", ID + ":CompetentAuthority:3"),
            Arguments.of("relationships", List.of()),
            Arguments.of("relationships", List.of(ID + ":1:Port of Brixham:1:External:0")),
            Arguments.of("relationships", List.of(ID + ":1:Port of Grimsby")),
            Arguments.of("relationships", List.of(RELATIONSHIP, ID + ":1:Other port:1:External:0")));
    }

    @ParameterizedTest
    @MethodSource("ineligibleClaims")
    void rejectsIneligibleCompetentAuthorityBeforeLookup(String name, Object value) throws Exception {
        String token = bearer(inspector().claim(name, value), key);
        mvc.perform(get("/consignments/{ref}", REFERENCE).header("Authorization", token))
            .andExpect(status().isForbidden());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header("Authorization", token))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void preservesPaginationAndResourceErrors() throws Exception {
        String token = bearer(inspector(), key);
        when(service.findAll(GRIMSBY_PORTS, 0, 0)).thenThrow(new BadRequestException("Invalid limit"));
        when(service.findByReference(GRIMSBY_PORTS, REFERENCE))
            .thenThrow(new NotFoundException("Consignment not found"))
            .thenThrow(new InspectionForbiddenException());
        mvc.perform(get("/consignments?limit=0").header("Authorization", token)).andExpect(status().isBadRequest());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header("Authorization", token))
            .andExpect(status().isNotFound());
        mvc.perform(get("/consignments/{ref}", REFERENCE).header("Authorization", token))
            .andExpect(status().isForbidden());
    }

    @Test
    void preservesDocumentErrors() throws Exception {
        String token = bearer(inspector(), key);
        when(service.findCatchCertificate(GRIMSBY_PORTS, REFERENCE, "doc-1"))
            .thenThrow(new NotFoundException("Document not found"))
            .thenThrow(new InspectionForbiddenException());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header("Authorization", token))
            .andExpect(status().isNotFound());
        mvc.perform(get("/consignments/{ref}/documents/{id}", REFERENCE, "doc-1").header("Authorization", token))
            .andExpect(status().isForbidden());
    }
}
