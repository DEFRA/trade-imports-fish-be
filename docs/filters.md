# Filters & Middleware

## Request tracing

[`RequestTracingFilter`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/filter/RequestTracingFilter.java) is a servlet filter registered at `Ordered.HIGHEST_PRECEDENCE`. It populates the logging MDC (Mapped Diagnostic Context) before passing the HTTP request down the filter chain.

|          MDC field          |                                               Value                                               |
|-----------------------------|---------------------------------------------------------------------------------------------------|
| `trace.id`                  | Nonblank value of the tracing header, configured by `TRACING_HEADER` (default `x-cdp-request-id`) |
| `http.request.method`       | HTTP method                                                                                       |
| `url.full`                  | Request URL without its query string                                                              |
| `http.response.status_code` | Response status, set only after the filter chain returns                                          |

The service does not generate or validate the format of a trace ID. The filter clears the MDC in `finally` so request metadata does not leak between servlet threads' requests. It does not log the final response status before clearing it, so controller and service logs do not include that status from this filter.

## Health-request log suppression

[`HealthCheckFilter`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/filter/HealthCheckFilter.java) is a Logback event filter attached to the console appender. It denies events whose MDC `url.full` contains `/health`, not just events for the exact path `/health`. It does not change HTTP request handling or suppress events that lack a matching MDC value.

## Outbound trace propagation

[`TraceIdPropagationInterceptor`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/interceptor/TraceIdPropagationInterceptor.java) copies a nonblank MDC `trace.id` to the configured tracing header on outbound requests from the `RestClient` and `RestTemplate` builders supplied by [`RestClientConfig`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/configuration/RestClientConfig.java). This does not apply to arbitrary HTTP clients. A draft PATCH that includes commodities can make an outbound GET through these builders when commodity reference data is not cached.
