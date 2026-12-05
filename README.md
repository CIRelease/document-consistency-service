# Document Consistency Service

A contradiction-aware document repository. When a document (.pdf, .docx, .xlsx) is uploaded, the service extracts
facts with their exact location, checks them within the document and against the repository's current facts, and
asks the user to resolve every conflict before the document is accepted. Older statements are marked SUPERSEDED or
INCORRECT, never deleted.

> Status: documents can be uploaded; their text is extracted in the background into located chunks (status
> PROCESSING). Fact extraction and conflict detection are added in later steps.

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

## Analyst identity

There is no login in this version. Analysts **identify** themselves (this is not authentication):

- **Pages:** the first visit asks for your name (2 to 60 characters), which is kept in the HTTP session and
  shown in the header ("Working as … · Change").
- **API:** every request that changes something must send the header `X-Analyst-Name`. If it is missing or
  invalid, the response is `400` with a ProblemDetail body.

The name is recorded as the uploader and as the actor in the audit log.

## API

All errors are RFC 9457 ProblemDetail (`application/problem+json`). Full details are in Swagger UI.

| Method and path                                         | What                                               |
|---------------------------------------------------------|----------------------------------------------------|
| `POST /api/v1/workspaces/{workspaceId}/documents`        | Upload (multipart field `file`); `202` + Location  |
| `GET  /api/v1/workspaces/{workspaceId}/documents?status=`| List documents, newest first                       |
| `GET  /api/v1/documents/{documentId}`                    | One document                                       |
| `GET  /api/v1/documents/{documentId}/chunks`             | Extracted text chunks with locations, in order     |
| `GET  /api/v1/workspaces/{workspaceId}/audit-events`     | Audit log, newest first (at most 200)              |

```bash
curl -i -H 'X-Analyst-Name: Jane Doe' -F file=@report.pdf http://localhost:8080/api/v1/workspaces/1/documents
```

Uploads are checked by extension **and** content signature (PDF, or ZIP for DOCX/XLSX). Files are stored
under `consistency.storage.directory` named by their SHA-256, never by the original filename. The same file
cannot be a live document twice in a workspace (`409`), but can be uploaded again once the earlier copy has
been rejected or has failed.

## Text extraction

After an upload commits, its text is extracted on a small background thread pool (status UPLOADED → PROCESSING,
or FAILED with a short reason such as a password-protected PDF, a corrupt file or no extractable text). Each
chunk is one locatable unit, with its location:

| Format | Chunk                                   | Location example                         |
|--------|-----------------------------------------|------------------------------------------|
| PDF    | one page (long pages split at sentences) | `Page 3`                                 |
| DOCX   | one paragraph                           | `Fees › Annual fee · ¶12`                |
| DOCX   | one table row, `Header: value \| …`     | `Fees › Table 2 · row 3`                 |
| XLSX   | one row, `Header: value \| …`           | `Revenue!A5:F5`                          |

No row is dropped: header rows and title rows above them are chunks too. DOCX merged cells are resolved by cell
identity, never by text. XLSX formulas are never evaluated (the cached result is used) and dates are shown as ISO.
A document's chunks can be seen on its page (click the filename) or through the API.

`./gradlew test --tests '*SamplesExtractionTest'` runs every extractor over a local `samples/` folder (git-ignored)
and writes a report to `build/samples-report.txt`; it is skipped when the folder is absent.

## Known limitations

- A document left in UPLOADED or PROCESSING by a crash or restart is not picked up again (no recovery job yet).
- Scanned PDFs fail with "no extractable text" (no OCR).
- DOCX headers, footers, footnotes, comments and text boxes are not extracted.
- XLSX files are read with POI's in-memory model; zip-bomb limits apply, but very large sheets use a lot of memory.
- Password-protected Office files are refused at upload (they are not ZIP containers, so the content check fails).
- A page upload larger than 50 MB gets the JSON `413` ProblemDetail rather than a message on the page,
  because the size limit is enforced before the page controller runs.
- The pages have no CSRF protection, because there is no login yet.

## Next steps (out of scope for the first version)

Login and roles, a React front end, an async queue (e.g. Kafka), embeddings / similarity search, personal-data
redaction, relevance checks of uploads, and re-checking concurrent uploads on accept.
