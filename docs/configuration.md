# Configuration

The tables describe defaults in [`application.yml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/application.yml). The [local profile and Compose](#local-profile-and-compose) override some of these values.

## Server

|                   Property                    | Environment variable |         Default         |
|-----------------------------------------------|----------------------|-------------------------|
| `server.port`                                 | `PORT`               | `8085`                  |
| `server.shutdown`                             |                      | `graceful`              |
| `spring.lifecycle.timeout-per-shutdown-phase` |                      | `30s`                   |
| `spring.application.name`                     |                      | `trade-imports-fish-be` |

## MongoDB

|                             Property                              |     Environment variable      |           Default            |
|-------------------------------------------------------------------|-------------------------------|------------------------------|
| `spring.data.mongodb.uri`                                         | `MONGO_URI`                   | `mongodb://localhost:27017/` |
| `spring.data.mongodb.database`                                    | `MONGO_DATABASE`              | `trade-imports-fish-be`      |
| `spring.data.mongodb.auto-index-creation`                         |                               | `true`                       |
| `spring.data.mongodb.read-preference`                             | `MONGO_READ_PREFERENCE`       | `secondary`                  |
| `spring.data.mongodb.write-concern`                               | `MONGO_WRITE_CONCERN`         | `majority`                   |
| `spring.data.mongodb.connection-pool.min-size`                    | `MONGO_POOL_MIN_SIZE`         | `10`                         |
| `spring.data.mongodb.connection-pool.max-size`                    | `MONGO_POOL_MAX_SIZE`         | `100`                        |
| `spring.data.mongodb.connection-pool.max-wait-time-ms`            | `MONGO_POOL_MAX_WAIT_TIME_MS` | `2000`                       |
| `spring.data.mongodb.connection-pool.max-connection-idle-time-ms` | `MONGO_POOL_MAX_IDLE_TIME_MS` | `60000`                      |
| `spring.data.mongodb.ssl.enabled`                                 |                               | `true`                       |

[`MongoConfig`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/configuration/MongoConfig.java) applies the custom SSL context when `spring.data.mongodb.ssl.enabled` is `true`. This setting does not enable MongoDB TLS on its own: enable TLS in `MONGO_URI` (for example, with `tls=true`). The default URI does not use TLS. See [MongoDB persistence](services.md#mongodb-persistence) for notification operations that override the client read preference.

## CDP and AWS

|         Property          |   Environment variable   |            Default             |                                             Purpose                                              |
|---------------------------|--------------------------|--------------------------------|--------------------------------------------------------------------------------------------------|
| `cdp.certificate`         | `TRUSTSTORE_CDP_ROOT_CA` | Empty                          | Base64-encoded X.509 root certificate added to the JVM trust roots in the custom SSL context     |
| `cdp.service-version`     | `SERVICE_VERSION`        | `0.0.0-local`                  | Service version in logs and `/info`                                                              |
| `cdp.tracing.header-name` | `TRACING_HEADER`         | `x-cdp-request-id`             | Trace correlation header                                                                         |
| `cdp.proxyUrl`            | `HTTP_PROXY`             | Empty                          | Proxy URL with a host and port, applied to Java HTTP and HTTPS clients that use the JVM defaults |
| `cdp.s3.documents-bucket` | `CDP_DOCUMENTS_BUCKET`   | `trade-imports-fish-documents` | Declared bucket name; not used to validate or select the S3 location in a document set           |
| `aws.region`              | `AWS_REGION`             | `eu-west-2`                    | Region for the configured STS client                                                             |
| `aws.emf.namespace`       | `AWS_EMF_NAMESPACE`      | `trade-imports-fish-be`        | Namespace read by the EMF publisher                                                              |

The STS client uses the AWS SDK's `DefaultCredentialsProvider` chain. The draft service does not call STS directly.

`cdp.metrics.enabled`, `cdp.cloudwatch.endpoint`, `aws.emf.enabled`, `aws.emf.environment`, `aws.emf.service.name` and `aws.emf.service.type` are declared in YAML but not read by the publisher. See [CloudWatch EMF publisher](monitoring.md#cloudwatch-emf-publisher) for how publishing is wired.

## Commodity reference data

|             Property              |   Environment variable   | Default |                           Purpose                            |
|-----------------------------------|--------------------------|---------|--------------------------------------------------------------|
| `reference-data.api-url`          | `REFERENCE_DATA_API_URL` | Empty   | Base URL for the commodity reference data API                |
| `reference-data.commodities-path` | `COMMODITIES_PATH`       | Empty   | Path resolved against the base URL to request commodity data |

[`application.yml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/application.yml) declares these settings. The resolved endpoint must use HTTP or HTTPS and must not contain credentials. In `local`, `dev`, `test`, `perf-test` and `ext-test`, a failed remote load can fall back to the bundled commodity data; in other environments, unavailable reference data results in `503`.

## S3 documents

|         Property          |  Environment variable  |                  Default                  |                                 Purpose                                  |
|---------------------------|------------------------|-------------------------------------------|--------------------------------------------------------------------------|
| `cdp.s3.documents-bucket` | `CDP_DOCUMENTS_BUCKET` | `trade-imports-fish-documents`            | Bucket the [PDF content route](inspection-api.md#pdf-content) reads from |
| `cdp.s3.endpoint`         | `AWS_ENDPOINT_URL`     | Unset; `http://localhost:4566` in `local` | Optional S3 endpoint override; when set, path-style access is used       |

[`AwsConfig`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/configuration/AwsConfig.java) builds the `S3Client` with `aws.region` and the default credentials provider. The endpoint is only applied when `cdp.s3.endpoint` is non-blank, which `application-local.yml` sets from `AWS_ENDPOINT_URL`.

## Logging

|                      Property                      |          Environment variable           | Default |
|----------------------------------------------------|-----------------------------------------|---------|
| `logging.level.root`                               | `LOG_LEVEL`                             | `info`  |
| `logging.level.uk.gov.defra.trade.imports.fish.be` | `LOG_LEVEL`                             | `DEBUG` |
| `logging.level.org.springframework`                | `LOGGING_LEVEL_ORG_SPRINGFRAMEWORK`     | `INFO`  |
| `logging.level.org.springframework.web`            | `LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_WEB` | `INFO`  |
| `logging.level.org.mongodb`                        | `LOGGING_LEVEL_ORG_MONGODB_DRIVER`      | `WARN`  |

The default MongoDB property targets the `org.mongodb` parent logger. Logback separately sets `org.mongodb.driver` to `WARN`; the local profile configures the driver logger directly.

## Actuator and service info

|                  Property                   | Environment variable |           Default           |                        Purpose                        |
|---------------------------------------------|----------------------|-----------------------------|-------------------------------------------------------|
| `management.endpoints.web.base-path`        |                      | `/`                         | Base path for exposed endpoints                       |
| `management.endpoints.web.exposure.include` |                      | `health,metrics,info,cache` | Web exposure list; no `cache` endpoint is implemented |
| `management.endpoint.health.show-details`   |                      | `never`                     | Suppresses health details                             |
| `management.health.mongo.enabled`           |                      | `false`                     | Excludes MongoDB from overall health                  |
| `management.metrics.enabled`                | `METRICS_ENABLED`    | `true`                      | Enables the EMF publisher bean, not meter collection  |
| `info.app.environment`                      | `ENVIRONMENT`        | `local`                     | Environment shown by `/info`                          |

`info.app.name` and `info.app.version` come from `spring.application.name` and `cdp.service-version`. For the available routes and meter allowlist, see [Monitoring & Observability](monitoring.md).

## Local profile and Compose

`SPRING_PROFILES_ACTIVE=local` loads [`application-local.yml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/resources/application-local.yml). It sets root and application logging to `DEBUG`, configures the MongoDB driver logger, exposes `health,info,metrics,env` and sets health details to `when-authorized`. It disables the custom MongoDB SSL context and defaults `MONGO_URI` to `mongodb://localhost:27017/?directConnection=true` and `MONGO_READ_PREFERENCE` to `primary`.

[`compose.yml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/compose.yml) activates the local profile for the backend, sets `PORT=8085`, `ENVIRONMENT=local` and `MONGO_URI=mongodb://mongodb:27017/?replicaSet=rs0`, and forwards `REFERENCE_DATA_API_URL` and `COMMODITIES_PATH` (empty by default). Both `AWS_ENDPOINT_URL` and `AWS_EMF_AGENT_ENDPOINT` point to `http://floci:4566` inside Docker.

`CDP_UPLOADER_VERSION` selects the separate uploader image tag (default `latest`). Compose sets `CONSUMER_BUCKETS=trade-imports-fish-documents` independently of `CDP_DOCUMENTS_BUCKET`, `REDIS_HOST=redis` and `MOCK_VIRUS_SCAN_ENABLED=true`. The uploader's `DYNAMODB_ENDPOINT`, `S3_ENDPOINT` and `SQS_ENDPOINT` point to Floci. See [Local uploader resources](architecture.md#local-uploader-resources) for setup.
