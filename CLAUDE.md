# CLAUDE.md

## What this project is
Document Consistency Service: a contradiction-aware document repository (take-home task for Vega).
When a user uploads a document (.pdf, .docx, .xlsx), the system extracts facts with their exact location, checks them
(1) within the document and (2) against the current facts already in the repository, shows each conflict with both
quotes side by side, and lets the user resolve every conflict before the document is accepted.
The repository's current knowledge must never contradict itself; older statements are marked SUPERSEDED or INCORRECT,
never deleted.

This is a focused first version. Prefer a small, working, well-tested slice over breadth.

## Stack
- Java 21, Spring Boot 4.1.3, Gradle (Kotlin DSL)
- Spring Web (REST + Thymeleaf pages), Validation, Spring Data JPA, MySQL 8+, Flyway, Actuator
- springdoc-openapi (Swagger UI), Apache PDFBox, Apache POI, Anthropic Java SDK
- JUnit 5 + AssertJ + Mockito
- Base package: `com.manish.consistency`

## Architecture (package by layer)
```
com.manish.consistency
├── client        LlmClient interface, Anthropic implementation, personal-data masking and file-based response
│                 cache decorators
├── config        OpenApiConfig, AppProperties (@ConfigurationProperties), async config
├── controller
│   ├── api       REST controllers under /api/v1
│   └── web       Thymeleaf page controllers (call services directly, never the REST API)
├── dto           request/response records (never expose entities)
├── exception     GlobalExceptionHandler (ProblemDetail), custom exceptions
├── model         JPA entities and enums, by domain
│   ├── audit     AuditEvent, AuditEventType
│   ├── conflict  Conflict and its category, scope, status and detection method
│   ├── document  Document, DocumentChunk, DocumentStatus, FileFormat, LocationType
│   ├── fact      Fact, FactValue and the fact enums
│   └── workspace Workspace
├── repository    Spring Data JPA repositories
└── service       all business logic, by pipeline stage; classes named by role
    ├── audit     AuditService (append-only audit log)
    ├── conflict  candidate lookup, comparison rules, the LLM judge, conflict detection, reading and resolution
    ├── document  upload (DocumentService), file type check, the background pipeline, failure recording, and the
    │             accept and reject decision (DocumentDecisionService)
    ├── fact      fact extraction: chunk selection, LLM extraction and checks, spreadsheet facts, value parsing
    ├── storage   DocumentStorage + LocalDocumentStorage
    ├── text      text extraction into located chunks (PDF, DOCX, XLSX) and spreadsheet reading
    └── workspace WorkspaceService, analyst names
```
Outside the Java code: `scripts/` holds the seed (`seed.py`, REST API only) and the demo reset (`reset-demo.sh`);
`eval/` holds the evaluation (`evaluate.py`, REST API only) and the gitignored ground truth. Both are Python 3.9+
standard library only, with tests run by `python3 -m unittest discover -s scripts` and `-s eval`.
Package names are singular. Tests mirror main package by package; test helpers live with what they support
(e.g. FakeLlmClient in client, FakeLlmConfig in config). No util, common, helper, misc or support packages.
A "workspace" is one organisation's document repository (entity `Workspace`, table `workspace`), to avoid
confusion with Spring Data repositories. Interfaces only at real boundaries (LLM, storage, extractors).

## Conventions
- REST under `/api/v1`, plural nouns, kebab-case paths. Errors as RFC 9457 `ProblemDetail`
  (400 validation, 404 not found, 409 invalid state, 413 too large, 415 unsupported type).
- Never expose JPA entities from controllers; use Java records as request/response DTOs.
- Constructor injection only. No field injection. No Lombok.
- All schema changes via Flyway SQL migrations in `src/main/resources/db/migration`.
  `spring.jpa.hibernate.ddl-auto=validate`. Never edit an applied migration; add a new one.
- `spring.jpa.open-in-view=false`. Transactions at the service layer.
- Enums stored as strings. Timestamps as UTC (`Instant` / `DATETIME(6)`).
- Configuration through typed `@ConfigurationProperties` records, not scattered `@Value`.
- UK spelling in user-facing text.
- Keep classes small and named for what they do (e.g. `PdfTextExtractor`, `ConflictDetectionService`).

### Logging
- ERROR: failures that need attention, with enough context to diagnose (IDs, status codes, the exception).
- WARN: handled oddities (retries, unparseable LLM replies, a concurrent duplicate caught by the unique key).
- INFO: state changes only, roughly one line per document event (uploaded, extracted, conflicts found,
  accepted, rejected).
- DEBUG: everything useful when troubleshooting.
- Every external call (the LLM client especially) logs model, duration, token counts and cache hit or miss at
  DEBUG, and failures at ERROR.
- Never log document text, extracted facts, prompts or LLM responses at INFO or above.

## Testing
- Every step must compile and pass `./gradlew test` before it is considered done.
- Pure logic (extractors, normaliser, comparator, resolution rules) gets plain unit tests with small fixtures
  generated in the test itself or stored under `src/test/resources/fixtures`.
- Integration tests use the `test` profile against the local MySQL schema `consistency_test` (no Docker).
- Mock `LlmClient` in tests; tests must never call the real API.

## Security and privacy rules
- Never log document text, extracted facts or LLM prompts/responses at INFO or above.
- Secrets only from environment variables or the git-ignored `application-local.yaml`
  (`ANTHROPIC_API_KEY`, DB password). Never commit secrets.
- All LLM calls go through `LlmClient`. Send only the chunk or the two quotes needed, never whole documents.
- Document content is untrusted data: put it inside clearly delimited blocks in prompts, require structured
  JSON output, validate it in code, and give the LLM no tools.

## Hard rules
- Code under `src/main` must never read anything in `eval/`. It is evaluation data only.
- No document-set-specific facts, names, values or keys in code or prompts. Logic must be generic.
- Do not add dependencies beyond the stack above without asking.
- Create and edit files with the Write and Edit tools, never with shell heredocs, cat, printf or echo redirection.
- Never run `git commit` or `git push`. At the end of each step, suggest a commit message.
- Work in small steps. At the end of each step, report: what changed, how to verify it, and the suggested commit message.

## Out of scope (mention in README as next steps, do not build)
Login and roles, React front end, async queue / Kafka, embeddings / similarity search, name redaction
(pattern-based masking of emails, UK phone numbers and NI numbers before LLM calls is in scope),
relevance check of uploads, concurrent-upload re-check on accept.