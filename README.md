# Document Consistency Service

A contradiction-aware document repository. When a document (.pdf, .docx, .xlsx) is uploaded, the service extracts
facts with their exact location, checks them within the document and against the repository's current facts, and
asks the user to resolve every conflict before the document is accepted. Older statements are marked SUPERSEDED or
INCORRECT, never deleted.

> Status: project skeleton. Upload, extraction and conflict detection are added in later steps.

## Prerequisites

- Java 21
- MySQL 8.0.16 or later (CHECK constraints are enforced from 8.0.16)

## Database setup

```sql
CREATE DATABASE consistency      CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE consistency_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

Flyway creates the tables on start-up. The test suite **cleans and re-creates** `consistency_test` on every run, so
never point it at a database you care about.

## Configuration

| Variable            | Default | Purpose                                   |
|---------------------|---------|-------------------------------------------|
| `DB_USERNAME`       | `root`  | MySQL user                                |
| `DB_PASSWORD`       | (empty) | MySQL password                            |
| `ANTHROPIC_API_KEY` | (none)  | Claude API key (not needed for the tests) |

Alternatively, copy `src/main/resources/application-local.example.yaml` to
`src/main/resources/application-local.yaml` (git-ignored), fill it in and run with the `local` profile.

## Running

```bash
./gradlew test                                          # unit and integration tests (needs local MySQL)
./gradlew bootRun                                       # start on http://localhost:8080
./gradlew bootRun --args='--spring.profiles.active=local'  # with application-local.yaml
```

| URL                                       | What                  |
|-------------------------------------------|-----------------------|
| http://localhost:8080/                    | Documents page        |
| http://localhost:8080/swagger-ui.html     | Swagger UI            |
| http://localhost:8080/v3/api-docs         | OpenAPI document      |
| http://localhost:8080/actuator/health     | Health check          |

## Next steps (out of scope for the first version)

Login and roles, a React front end, an async queue (e.g. Kafka), embeddings / similarity search, personal-data
redaction, relevance checks of uploads, and re-checking concurrent uploads on accept.
