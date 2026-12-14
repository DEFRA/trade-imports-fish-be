# Trade Imports Fish Backend Documentation

This documentation covers the technical architecture, components, and operational procedures for the Trade Imports Fish Backend service.

## Overview

The Trade Imports Fish Backend is a Spring Boot service that creates, reads and updates fish import notification drafts. It persists drafts in MongoDB and provides structured logs and Actuator endpoints.

## Documentation Structure

- [Architecture & Setup](architecture.md) — Service structure, local development, testing, publishing and documentation tooling
- [API & Routes](api.md) — Draft endpoints, request validation, creation replays and response examples
- [Notification API design](notification-api.md) — Transport and arrival design, decisions and test scenarios
- [Core Services](services.md) — Draft persistence, reference allocation, atomic updates and schema resources
- [GBN-FIS profile](gbn-fis-profile.md) — Mapping notifications to the GBN-FIS profile (version 1) and checking them before every save
- [Configuration](configuration.md) — Environment variables, defaults and local profile overrides
- [Error Handling](error-handling.md) — ProblemDetail responses, status codes and log correlation
- [Filters & Middleware](filters.md) — Inbound trace context, outbound trace propagation and health-request log suppression
- [Monitoring & Observability](monitoring.md) — Actuator endpoints, ECS logging, Micrometer and EMF publisher behavior
- [ADR 0001: Canonical notification JSON](adr/0001-canonical-notification-contract.md) — Canonical notification JSON and incremental draft updates
- [ADR 0002: Idempotent creation replay](adr/0002-idempotent-creation-replay.md) — Retaining the original creation request outside notification content
- [ADR 0003: GBN-FIS profile mapping](adr/0003-gbn-fis-profile-mapping.md) — Keeping the service model and mapping to the GBN-FIS profile
