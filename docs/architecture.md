# Architecture & Setup

Trade Imports Fish Backend is a Spring Boot 3.5.5 service built with Java 25 and Maven. It persists fish import notification drafts and supporting document metadata in MongoDB and provides ECS logs and Actuator metrics for operation on CDP.

## Service structure

[`Application.java`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/Application.java) starts Spring Boot and provides a UTC clock. The application code is under `src/main/java/uk/gov/defra/trade/imports/fish/be/`.

|          Package           |                                    Responsibility                                    |
|----------------------------|--------------------------------------------------------------------------------------|
| `controller`               | [Notification](api.md) and [supporting document](document-api.md) routes and DTOs    |
| `service`                  | [Draft and document persistence](services.md), commodity lookup and EMF publisher    |
| `domain`                   | Notification, upload session and document set models and MongoDB repositories        |
| `configuration`            | [MongoDB, AWS, HTTP clients, proxy, TLS and metrics configuration](configuration.md) |
| `exceptions`               | [ProblemDetail error responses](error-handling.md)                                   |
| `filter` and `interceptor` | [Inbound logging context and outbound trace propagation](filters.md)                 |

Spring Boot is configured for graceful shutdown with a 30-second timeout per shutdown phase. See [Configuration](configuration.md#server) for the server properties.

## Running locally

With Docker and Docker Compose, start all five services in [compose.yml](https://github.com/DEFRA/trade-imports-fish-be/blob/main/compose.yml) from the repository root. No Compose profile is required.

```bash
docker compose up --build -d
```

|         Service         |      Host address       |                               Role                               |
|-------------------------|-------------------------|------------------------------------------------------------------|
| `trade-imports-fish-be` | `http://localhost:8085` | Notification and document APIs                                   |
| `mongodb`               | `localhost:27017`       | MongoDB 7.0.28, single-member replica set `rs0`                  |
| `floci`                 | `http://localhost:4566` | Local AWS endpoints for S3, SQS and DynamoDB                     |
| `redis`                 | `localhost:6379`        | Redis host configured for CDP Uploader                           |
| `cdp-uploader`          | `http://localhost:7337` | Separate upload service with mock virus scanning enabled locally |

The MongoDB health check initialises `rs0` if needed and waits for a writable primary. The [MongoDB init script](https://github.com/DEFRA/trade-imports-fish-be/blob/main/compose/mongo/10-init.js) does not seed records. The backend waits for healthy MongoDB and Floci containers, not for CDP Uploader.

To run the backend from an IDE or Maven instead, start only the infrastructure, then use a local Java 25 toolchain:

```bash
docker compose up -d mongodb floci redis cdp-uploader
ENVIRONMENT=local SPRING_PROFILES_ACTIVE=local mvn spring-boot:run
```

Wait for MongoDB to become healthy before starting Maven. If using a separate MongoDB deployment, set `MONGO_URI` as needed and ensure it supports [document transactions](services.md#document-persistence). See [local profile and Compose](configuration.md#local-profile-and-compose) for connection settings and [API & Routes](api.md#create-or-replay-a-draft) for a first request.

### Local uploader resources

The [Floci startup hook](https://github.com/DEFRA/trade-imports-fish-be/blob/main/compose/floci/start.d/10-setup-resources.sh) requests the `cdp-uploader-quarantine` and `trade-imports-fish-documents` buckets, the `cdp-uploader-session` DynamoDB table, and SQS queues for mock scanning, results, callbacks and downloads. It configures quarantine object creation events to notify `mock-clamav`. The uploader's DynamoDB table is separate from the backend's [MongoDB registrations](services.md#document-persistence).

If Floci was already running when the hook changed, rerun it against the local emulator and start the uploader:

```bash
docker compose exec -T floci sh /etc/floci/init/start.d/10-setup-resources.sh
docker compose up -d cdp-uploader
```

Inspect the command output for AWS CLI errors. The hook tolerates failures, and the Floci health check tests only whether port `4566` is open.

## Testing

Run unit tests with `mvn test`. Run `mvn clean verify` to include integration tests, which need a Docker-compatible runtime for Testcontainers. The build is configured in [`pom.xml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/pom.xml).

The `verify` phase writes `target/site/jacoco/jacoco.xml` after both unit and integration tests complete. SonarCloud imports this report for coverage. The same phase also enforces a minimum bundle line coverage of 65%. The POM also configures Spotless to format Markdown under `docs/` (`mvn spotless:check`, `mvn spotless:apply`).

The [Check Pull Request workflow](https://github.com/DEFRA/trade-imports-fish-be/blob/main/.github/workflows/check-pull-request.yml) runs on pull requests targeting `main` when opened, edited, reopened, synchronised or marked ready for review. It uses Corretto 25 to run `mvn -B -e clean verify`, then builds the Docker image without cache. It skips the SonarCloud scan for `dependabot[bot]`. Dependency Review is configured to comment on the pull request and fail at moderate severity or above.

## Building and publishing

The multi-stage [Dockerfile](https://github.com/DEFRA/trade-imports-fish-be/blob/main/Dockerfile) packages the application as `app.jar` using Amazon Corretto 25. The final image runs as a non-root user and checks `/health`.

```bash
docker build -t trade-imports-fish-be:latest .
```

The [Publish workflow](https://github.com/DEFRA/trade-imports-fish-be/blob/main/.github/workflows/publish.yml) publishes stable releases on `main`. For a feature branch, run **Publish** manually and select a branch named `feature/FISB-1234-description`, `bugfix/FISB-1234-description`, `ci/FISB-1234-description` or `chore/FISB-1234-description`. The description uses lowercase, hyphen-separated segments.

The manual workflow runs `mvn -B -e clean verify` before publishing a prerelease image to ECR rather than Docker Hub. [`configure-publish-settings.js`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/scripts/configure-publish-settings.js) rejects prereleases that would reuse a stable image tag. After publishing, select the resulting version in the CDP Portal.

## Documentation site

### Editing and formatting

Run `mvn spotless:check` from the repository root to check Markdown under `docs/`, or `mvn spotless:apply` to format it. Spotless uses Flexmark on the JVM; formatting does not require Node.js or npm.

The optional [pre-commit hook setup](https://github.com/DEFRA/trade-imports-fish-be/blob/main/README.md#git-pre-commit-hook) uses Copilot CLI to update documentation for eligible staged changes outside `docs/`. If the updater changes the docs, it formats and stages them. Documentation-only commits skip the updater, but the hook still runs a strict MkDocs build and the Maven unit tests.

### Building and deploying

The [Deploy documentation workflow](https://github.com/DEFRA/trade-imports-fish-be/blob/main/.github/workflows/build-docs.yml) runs `mkdocs build --strict` using `mkdocs-material` 9.8.1 on Python 3.12. The [configured output folder](https://github.com/DEFRA/trade-imports-fish-be/blob/main/mkdocs.yml) is `_site`.

- Pull requests to `main` that change `docs/**` or `mkdocs.yml` run the build on `opened`, `reopened`, `edited` and `synchronize`.
- Pushes to `main` that touch those paths, and manual `workflow_dispatch` runs, also deploy to GitHub Pages.
