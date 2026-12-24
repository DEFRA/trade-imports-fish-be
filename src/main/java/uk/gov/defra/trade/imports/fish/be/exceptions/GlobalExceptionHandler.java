package uk.gov.defra.trade.imports.fish.be.exceptions;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Global exception handler for REST API error responses.
 * <p>
 * Uses Spring 6 ProblemDetail (RFC 7807) for standardized error responses. Includes request trace
 * ID in error responses for log correlation.
 * <p>
 * CDP Compliance: - Structured error responses with trace ID - Proper HTTP status codes (400, 404,
 * 409, 500) - Validation errors with field-level details - Logs errors with trace ID for
 * troubleshooting
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

  private static final String MDC_TRACE_ID = "trace.id";
  private static final String TRACE_ID_PROPERTY = "traceId";
  private static final URI VALIDATION_ERROR_TYPE =
      URI.create("https://api.cdp.defra.cloud/problems/validation-error");
  private static final String VALIDATION_ERROR_TITLE = "Validation Error";

  @ExceptionHandler(MissingRequestHeaderException.class)
  public ProblemDetail handleMissingHeader(MissingRequestHeaderException ex) {
    if (HttpHeaders.AUTHORIZATION.equalsIgnoreCase(ex.getHeaderName())) {
      return inspectionAccessProblem(HttpStatus.UNAUTHORIZED, "unauthorized", "Authorization header is required");
    }
    return handleInvalidRequest(ex);
  }

  @ExceptionHandler(InspectionForbiddenException.class)
  public ProblemDetail handleInspectionForbidden(InspectionForbiddenException ex) {
    return inspectionAccessProblem(HttpStatus.FORBIDDEN, "forbidden", ex.getMessage());
  }

  private ProblemDetail inspectionAccessProblem(HttpStatus status, String type, String detail) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Inspection access denied: {} (trace: {})", status, traceId);
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(URI.create("https://api.cdp.defra.cloud/problems/" + type));
    if (traceId != null) {
      problem.setProperty(TRACE_ID_PROPERTY, traceId);
    }
    return problem;
  }

  @ExceptionHandler({
      HttpMessageNotReadableException.class,
      MethodArgumentTypeMismatchException.class,
      MissingServletRequestParameterException.class,
      HandlerMethodValidationException.class
  })
  public ProblemDetail handleInvalidRequest(Exception ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Invalid request (trace: {}): {}", traceId, ex.getClass().getSimpleName());
    return validationError("Check the request body, identifiers and required headers", traceId);
  }

  @ExceptionHandler(BadRequestException.class)
  public ProblemDetail handleBadRequest(BadRequestException ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Invalid request (trace: {}): {}", traceId, ex.getMessage());
    return validationError(ex.getMessage(), traceId);
  }

  private ProblemDetail validationError(String detail, String traceId) {
    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    problemDetail.setType(VALIDATION_ERROR_TYPE);
    problemDetail.setTitle(VALIDATION_ERROR_TITLE);
    if (traceId != null) {
      problemDetail.setProperty(TRACE_ID_PROPERTY, traceId);
    }
    return problemDetail;
  }

  /**
   * Handle validation errors (400 Bad Request).
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ProblemDetail handleValidationException(MethodArgumentNotValidException ex) {
    Map<String, String> errors = new HashMap<>();
    for (FieldError error : ex.getBindingResult().getFieldErrors()) {
      errors.put(error.getField(), error.getDefaultMessage());
    }
    return validationProblem(errors, ex);
  }

  @ExceptionHandler(InvalidCommoditySelectionException.class)
  public ProblemDetail handleInvalidCommoditySelection(InvalidCommoditySelectionException ex) {
    return validationProblem(Map.of(ex.field(), ex.getMessage()), ex);
  }

  private ProblemDetail validationProblem(Map<String, String> errors, Exception ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Validation error (trace: {}): {}", traceId, ex.getMessage());

    ProblemDetail problemDetail = validationError("Validation failed for one or more fields", traceId);
    problemDetail.setProperty("errors", errors);
    return problemDetail;
  }

  @ExceptionHandler(CommodityReferenceDataUnavailableException.class)
  public ProblemDetail handleCommodityReferenceDataUnavailable(CommodityReferenceDataUnavailableException ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.error("Commodity reference data unavailable (trace: {})", traceId, ex);
    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
        "Commodity reference data is unavailable. Please try again later.");
    problemDetail.setType(URI.create("https://api.cdp.defra.cloud/problems/commodity-reference-data-unavailable"));
    if (traceId != null) {
      problemDetail.setProperty(TRACE_ID_PROPERTY, traceId);
    }
    return problemDetail;
  }

  @ExceptionHandler(SubmissionValidationException.class)
  public ProblemDetail handleSubmissionValidation(SubmissionValidationException ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Notification submission validation failed (trace: {})", traceId);
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
    problem.setType(VALIDATION_ERROR_TYPE);
    problem.setTitle(VALIDATION_ERROR_TITLE);
    if (traceId != null) {
      problem.setProperty(TRACE_ID_PROPERTY, traceId);
    }
    problem.setProperty("errors", ex.getErrors());
    return problem;
  }

  /**
   * Handle not found errors (404 Not Found).
   */
  @ExceptionHandler(NotFoundException.class)
  public ProblemDetail handleNotFoundException(NotFoundException ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Resource not found (trace: {}): {}", traceId, ex.getMessage());

    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
        HttpStatus.NOT_FOUND,
        ex.getMessage()
    );

    problemDetail.setType(URI.create("https://api.cdp.defra.cloud/problems/not-found"));
    problemDetail.setTitle("Resource Not Found");

    if (traceId != null) {
      problemDetail.setProperty(TRACE_ID_PROPERTY, traceId);
    }

    return problemDetail;
  }

  /**
   * Handle conflict errors (409 Conflict).
   */
  @ExceptionHandler(ConflictException.class)
  public ProblemDetail handleConflictException(ConflictException ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.warn("Resource conflict (trace: {}): {}", traceId, ex.getMessage());

    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
        HttpStatus.CONFLICT,
        ex.getMessage()
    );

    problemDetail.setType(URI.create("https://api.cdp.defra.cloud/problems/conflict"));
    problemDetail.setTitle("Resource Conflict");

    if (traceId != null) {
      problemDetail.setProperty(TRACE_ID_PROPERTY, traceId);
    }

    return problemDetail;
  }

  /**
   * Handle unexpected errors (500 Internal Server Error).
   * <p>
   * Note: Does NOT catch Spring framework exceptions like NoResourceFoundException (404) or other
   * HTTP-related exceptions. Only catches application-level exceptions. This allows Spring to
   * handle its own exceptions appropriately (e.g., 404 for missing endpoints).
   */
  @ExceptionHandler({
      RuntimeException.class,
      IllegalStateException.class,
      IllegalArgumentException.class
  })
  public ProblemDetail handleException(Exception ex) {
    String traceId = MDC.get(MDC_TRACE_ID);
    log.error("Unexpected error (trace: {}): {}", traceId, ex.getMessage(), ex);

    ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "An unexpected error occurred. Please try again later."
    );

    problemDetail.setType(URI.create("https://api.cdp.defra.cloud/problems/internal-error"));
    problemDetail.setTitle("Internal Server Error");

    if (traceId != null) {
      problemDetail.setProperty(TRACE_ID_PROPERTY, traceId);
    }

    return problemDetail;
  }
}
