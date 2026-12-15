package uk.gov.defra.trade.imports.fish.be.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Integration test for actuator endpoint configuration (production profile).
 * Verifies CDP platform requirements for health checks and endpoint security.
 *
 * <p>Note: Uses TestRestTemplate with RANDOM_PORT to test actual HTTP endpoints
 * including actuator endpoints. MockMvc is not suitable for actuator testing
 * as it only tests the Spring MVC layer.
 */
class HealthCheckConfigIT extends IntegrationBase {

  @Autowired private TestRestTemplate restTemplate;

  @Test
  void healthEndpoint_isAccessible() {
    ResponseEntity<String> response = restTemplate.getForEntity("/health", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getContentType()).isNotNull();
    assertThat(response.getHeaders().getContentType().toString())
        .containsAnyOf("application/json", "application/vnd.spring-boot.actuator.v3+json");
    assertThat(response.getBody()).contains("\"status\":\"UP\"");
  }

  @Test
  void healthEndpoint_respondsQuickly() {
    // CDP requirement: Health check must respond quickly (< 5 seconds)
    // NO database connectivity checks allowed
    long startTime = System.currentTimeMillis();

    ResponseEntity<String> response = restTemplate.getForEntity("/health", String.class);

    long duration = System.currentTimeMillis() - startTime;

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    // Assert response is very fast (should be < 100ms without DB checks)
    assertThat(duration)
        .as("Health check should respond quickly without database connectivity checks")
        .isLessThan(1000L); // 1 second max, should be much faster
  }

  @Test
  void healthEndpoint_noDetailsExposed() {
    // CDP requirement: show-details: never (production default)
    // Should not expose internal component details
    ResponseEntity<String> response = restTemplate.getForEntity("/health", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).doesNotContain("components").doesNotContain("details");
  }

  @Test
  void healthEndpoint_atRootPath() {
    // Verify it's at /health not /actuator/health
    ResponseEntity<String> response = restTemplate.getForEntity("/health", String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

    // Old path should not exist
    ResponseEntity<String> oldPath = restTemplate.getForEntity("/actuator/health", String.class);
    assertThat(oldPath.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/info", "/metrics", "/env", "/actuator"})
  void managementPath_notAccessible(String path) {
    ResponseEntity<String> response = restTemplate.getForEntity(path, String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }
}
