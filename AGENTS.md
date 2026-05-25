# Repository Guidelines

## Project Structure & Module Organization

This is a Java 17 Spring Boot application for an AI-assisted operations agent. Backend code lives in `src/main/java/org/example`, organized by role: `controller` for HTTP endpoints, `service` for business and agent logic, `repository` for JPA access, `entity` and `dto` for data models, `config` for Spring configuration, and `agent/tool` for local tool callbacks. Static frontend assets are in `src/main/resources/static`. Runtime configuration is in `src/main/resources/application.yml`. Tests are under `src/test/java`, matching the package structure of production code. Infrastructure and data resources include `vector-database.yml`, `prometheus/`, `sql/`, `aiops-docs/`, and local model files under `models/`.

## Build, Test, and Development Commands

- `mvn test` runs the JUnit/Spring test suite.
- `mvn clean package` compiles, tests, and builds the application jar in `target/`.
- `docker compose -f vector-database.yml up -d` starts MySQL, Redis, Prometheus, Milvus, Etcd, MinIO, and Attu.
- `mvn spring-boot:run` starts the app locally; override local service settings when needed, for example `-Dspring-boot.run.arguments="--spring.datasource.url=jdbc:mysql://localhost:3306/super_biz_agent --spring.data.redis.password= --milvus.host=localhost --milvus.port=19530"`.

The app serves the web UI at `http://localhost:9900`.

## Coding Style & Naming Conventions

Use standard Java conventions with 4-space indentation. Keep package names lowercase and class names descriptive by responsibility, such as `ChatController`, `VectorSearchService`, or `JwtAuthenticationFilter`. Prefer constructor injection for Spring beans when adding new services. Keep controllers thin; place business flow, agent orchestration, and integration logic in services. Static frontend files use plain HTML, CSS, and JavaScript in `src/main/resources/static`.

## Testing Guidelines

Tests use Spring Boot’s test stack and JUnit 5. Name unit tests after the target class with a `Test` suffix, for example `RerankProcessorTest`. Add focused tests for new service logic, ranking behavior, tool registration, and fallback paths. Run `mvn test` before submitting changes. Integration tests that require MySQL, Redis, or Milvus should document required Docker services clearly.

## Commit & Pull Request Guidelines

Use concise, imperative commit subjects, for example `Add rerank fallback test` or `Fix JWT logout handling`. Pull requests should include a short description, the commands run for verification, related issue links if any, and screenshots when changing `static/` UI assets. Call out configuration changes, schema changes in `sql/`, and any new external service dependencies.

## Security & Configuration Tips

Do not commit secrets, local runtime files, uploaded content, logs, Docker volumes, or private `application-*.yml` files. Keep DashScope keys, JWT secrets, and MCP endpoints in environment-specific configuration. Treat `volumes/`, `target/`, `uploads/`, and `*.log` as generated local state.
