package uk.gov.defra.trade.imports.fish.be.controller.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SubmitNotificationRequestTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesJsonBooleansForDeclarationValidation(boolean accepted) throws Exception {
        var request = mapper.readValue(body("2", Boolean.toString(accepted)), SubmitNotificationRequest.class);

        assertThat(request.concurrencyToken()).isEqualTo(2);
        assertThat(request.declaration().statements()).singleElement()
            .extracting(SubmitNotificationRequest.Statement::accepted).isEqualTo(accepted);
    }

    @ParameterizedTest
    @CsvSource({
        "2.9, true, concurrencyToken",
        "'\"2\"', true, concurrencyToken",
        "2, '\"true\"', accepted",
        "2, 1, accepted"
    })
    void rejectsCoercionForSubmissionFields(String version, String accepted, String field) {
        assertThatThrownBy(() -> mapper.readValue(body(version, accepted), SubmitNotificationRequest.class))
            .isInstanceOfSatisfying(MismatchedInputException.class, exception ->
                assertThat(exception.getPath().getLast().getFieldName()).isEqualTo(field));
    }

    private String body(String version, String accepted) {
        return """
            {
              "organisationId":"represented-importer",
              "acceptedByUserId":"test-signer",
              "importer":{"name":"North Quay Seafood Ltd","email":"north-quay-seafood@example.com"},
              "concurrencyToken":%s,
              "declaration":{
                "optionVersion":"v1",
                "statements":[{"code":"IMPORT_NOTIFICATION_DECLARATION","accepted":%s}]
              }
            }
            """.formatted(version, accepted);
    }
}
