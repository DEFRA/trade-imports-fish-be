# Architecture & Setup

Trade Imports Fish Backend is a Spring Boot 3.5.5 service built with Java 25 and Maven. It exposes a REST API for fish import notification drafts, persists them in MongoDB, and provides ECS logs and Actuator metrics for operation on CDP.

## Service structure

[`Application.java`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/src/main/java/uk/gov/defra/trade/imports/fish/be/Application.java) starts Spring Boot and provides a UTC clock. The application code is under `src/main/java/uk/gov/defra/trade/imports/fish/be/`.

|          Package           |                                    Responsibility                                    |
|----------------------------|--------------------------------------------------------------------------------------|
| `controller`               | [Notification routes and request DTOs](api.md)                                       |
| `service`                  | [Draft lifecycle and reference allocation](services.md), and EMF publisher           |
| `domain`                   | Notification model and MongoDB repository                                            |
| `configuration`            | [MongoDB, AWS, HTTP clients, proxy, TLS and metrics configuration](configuration.md) |
| `exceptions`               | [ProblemDetail error responses](error-handling.md)                                   |
| `filter` and `interceptor` | [Inbound logging context and outbound trace propagation](filters.md)                 |

Spring Boot is configured for graceful shutdown with a 30-second timeout per shutdown phase. See [Configuration](configuration.md#server) for the server properties.

## Running locally

The [Compose file](https://github.com/DEFRA/trade-imports-fish-be/blob/main/compose.yml) defines the backend, MongoDB 7.0.28 and Floci (an AWS emulator). It does not define a Redis service or require a Compose profile.

With Docker and Docker Compose, build and start all three services:

```bash
docker compose up --build -d
```

The backend is on `http://localhost:8085`, MongoDB on `localhost:27017`, and Floci on `http://localhost:4566`. The MongoDB init script does not seed any records.

To run the backend from an IDE or Maven instead, start only the infrastructure, then use a local Java 25 toolchain:

```bash
docker compose up -d mongodb floci
ENVIRONMENT=local SPRING_PROFILES_ACTIVE=local mvn spring-boot:run
```

`ENVIRONMENT=local` enables the bundled commodity reference-data fallback when the external reference-data settings are unavailable. With a separately installed MongoDB, skip Compose and set `MONGO_URI` to the running instance if it differs from the default. See [API & Routes](api.md) for a draft creation request and [Configuration](configuration.md#local-profile-and-compose) for local overrides.

## Testing

Run unit tests with `mvn test`. Run `mvn clean verify` to include integration tests, which need a Docker-compatible runtime for Testcontainers. The build is configured in [`pom.xml`](https://github.com/DEFRA/trade-imports-fish-be/blob/main/pom.xml).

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

The `Deploy documentation` workflow (`.github/workflows/build-docs.yml`) runs `mkdocs build --strict` using `mkdocs-material` 9.8.1 on Python 3.12. The configured output folder is `_site`.

- Pull requests to `main` that change `docs/**` or `mkdocs.yml` run the build on `opened`, `reopened`, `edited` and `synchronize`.
- Pushes to `main` that touch those paths, and manual `workflow_dispatch` runs, also deploy to GitHub Pages.
