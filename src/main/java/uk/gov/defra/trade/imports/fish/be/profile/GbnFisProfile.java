package uk.gov.defra.trade.imports.fish.be.profile;

/** Fixed values of the GBN-FIS profile version 1 (src/main/resources/schemas/gbn-fis-v1). */
public final class GbnFisProfile {
    public static final String MODEL = "defra/certificate-internal/1";
    public static final String TYPE = "gbn-fis";
    public static final String SCHEMA_LOCATION = "classpath:/schemas/gbn-fis-v1/";

    private static final String REFDATA = "https://refdata.tbc.defra.gov.uk/";
    public static final String DOCUMENT_TYPES = REFDATA + "gbn-fis-document-types";
    public static final String DECLARATION_STATEMENTS = REFDATA + "gbn-fis-declaration-statements";
    public static final String SPECIES = REFDATA + "gbn-fis-species";
    public static final String BCP_REFERENCE = REFDATA + "bcp_reference";
    public static final String ROAD_VEHICLE_REGISTRATION = REFDATA + "road_vehicle_registration";
    public static final String AIRPLANE_FLIGHT_NUMBER = REFDATA + "airplane_flight_number";
    public static final String EORI = "https://traces-codelists.ec.europa.eu/eori_number";
    public static final String SHIP_IMO_NUMBER = "https://traces-codelists.ec.europa.eu/ship_imo_number";
    public static final String COMBINED_NOMENCLATURE = "https://traces-codelists.ec.europa.eu/cn";

    public static final String CHED_DOCUMENT_TYPE = "CHED";
    public static final String KILOGRAM = "KGM";

    private GbnFisProfile() {}
}
