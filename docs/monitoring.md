# Monitoring & Observability

## Actuator endpoints

Actuator uses `/` as its base path. The default configuration exposes these routes without application-level authentication:

|        Endpoint         |                     Purpose                     |
|-------------------------|-------------------------------------------------|
| `GET /health`           | Overall application health                      |
| `GET /info`             | `app.name`, `app.version` and `app.environment` |
| `GET /metrics`          | Names of registered Micrometer meters           |
| `GET /metrics/{metric}` | Measurements for a registered meter             |

The default health response shows only `status` (for example, `{"status":"UP"}` with HTTP `200`). The Docker image probes this route. MongoDB health checks are disabled by default, so an `UP` response does not confirm database connectivity. There is no separate liveness or readiness group configured.

The `local` profile also exposes `/env` and changes health details to `when-authorized`. The [integration-test profile](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/test/resources/application-integration-test.yml) restricts exposure to `health`; that restriction is not the application default. See [Configuration](configuration.md#actuator-and-service-info) for the properties and defaults.

## Structured logging

[`logback-spring.xml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/logback-spring.xml) writes ECS JSON to the console with the service name and version. Request logs include the MDC fields described in [Filters & Middleware](filters.md) while that context is active. Search for `trace.id` to correlate a request with an [error response](error-handling.md#log-correlation).

Example event (selected fields):

```json
{
  "log.level": "INFO",
  "log.logger": "uk.gov.defra.trade.imports.fish.be.service.NotificationService",
  "trace.id": "docs-create-example",
  "http.request.method": "POST",
  "url.full": "http://localhost:8085/notifications",
  "message": "Created draft notification with id: 550e8400-e29b-41d4-a716-446655440000"
}
```

## Micrometer collection

`management.metrics.enable.*` is a deny-by-default allowlist. It enables the following meters in [`application.yml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/application.yml):

|                       Meter or group                        |                         What it measures                          |
|-------------------------------------------------------------|-------------------------------------------------------------------|
| `notification_created`                                      | Successful inserts, excluding idempotent replays                  |
| `notification_updated`                                      | Successful notification PATCH requests, including repeated values |
| `controller.createNotification.time`                        | POST handler timing                                               |
| `controller.getNotification.time`                           | GET handler timing                                                |
| `controller.updateNotification.time`                        | PATCH handler timing                                              |
| `jvm.memory.committed`, `jvm.memory.used`, `jvm.memory.max` | JVM memory measurements                                           |
| `jvm.threads.live`, `jvm.threads.peak`                      | JVM thread counts                                                 |
| `http.server.requests.active`                               | Active HTTP request measurements                                  |

The `controller` prefix is enabled, and the two notification counters are enabled explicitly using bracket syntax (for example, `"[notification_created]": true`) to preserve underscores. The standard completed-request meter `http.server.requests` is disabled by default. Some meters only appear once registered; for example, the creation counter is registered after the first successful insert.

The handler timers belong to the [notification controller](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/controller/NotificationController.java). The [document routes](document-api.md) do not have equivalent timers. Attaching or removing a file can change the draft's `updatedAt` without incrementing `notification_updated`.

```bash
curl http://localhost:8085/metrics
curl http://localhost:8085/metrics/notification_created
```

## CloudWatch EMF publisher

`METRICS_ENABLED` controls creation of the [`EmfMetricsPublisher`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/service/EmfMetricsPublisher.java) bean, not Micrometer collection. The publish method declares a 60-second fixed rate, but the application does not enable Spring scheduling or otherwise call the method in production code. Do not rely on periodic CloudWatch export from this configuration.

When invoked, the publisher sends registered measurements to the EMF logger by meter name, without Micrometer tags, removes the `controller` meters from the registry and flushes the logger. It reads the namespace from `aws.emf.namespace`; the other `aws.emf.*` Spring properties and `cdp.cloudwatch.endpoint` are not passed to it. Any library-level agent settings must be provided separately through its process environment.
