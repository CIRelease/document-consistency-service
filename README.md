# Document Consistency Service

A contradiction-aware document repository. When a document (.pdf, .docx or .xlsx) is uploaded, the service extracts
its facts with their exact location and checks them within the document and against the repository's current facts.
Every conflict is shown with both quotes side by side, and an analyst resolves each one before the document is
accepted. Older statements become SUPERSEDED or INCORRECT and are never deleted. The principle: AI gathers evidence,
code decides, a human makes every final decision.

## Prerequisites
- Java 21.
- MySQL 8.0.16 or later.
- Python 3.9 or later for the scripts (standard library only).
- An Anthropic API key, or a filled `llm-cache/` for cache-only mode. The tests need neither.

## Setup
1. Create the two databases. Flyway creates the tables on start-up; the tests clean and re-create `consistency_test`.
   ```bash
   mysql -uroot -e "CREATE DATABASE consistency; CREATE DATABASE consistency_test"
   ```
2. Copy `src/main/resources/application-local.example.yaml` to `src/main/resources/application-local.yaml`
   (git-ignored, never commit it). Fill in your database password, and put your API key in place of the placeholder:
   ```yaml
   consistency:
     llm:
       api-key: sk-ant-your-key-here
   ```
   Environment variables work instead: `DB_USERNAME`, `DB_PASSWORD` and `ANTHROPIC_API_KEY`.
3. Run the app and open http://localhost:8080:
   ```bash
   ./gradlew bootRun --args='--spring.profiles.active=local'  # with application-local.yaml
   ./gradlew bootRun                                          # with environment variables only
   ```

## Try it
The sample documents go in `samples/` (git-ignored).
1. With the app stopped, reset the dev database and the stored files (`llm-cache/` is kept):
   `scripts/reset-demo.sh --yes`
2. Start the app and seed a baseline: `python3 scripts/seed.py --demo`. It uploads the samples one at a time in
   numeric order, holding back 02, 06, 07, 09, 13, 20 and 21. Each conflict is resolved as "both valid" and each
   document is accepted.
3. On the Documents page, enter your name, then upload `samples/06_HR_Memo_Annual_Leave_Mar2026.pdf`. Its status
   is checked every 3 seconds until it needs review.
4. Open its review page and resolve every open conflict (keep the new fact, keep the existing one, both valid or not
   a conflict). Then **Accept**, or **Reject** with a reason. A rejected file can be uploaded again.

Everything is also available through a REST API under `/api/v1`, with Swagger UI at
http://localhost:8080/swagger-ui.html; see [Pages and API](docs/DESIGN.md#pages-and-api).

## Tests
```bash
./gradlew test                              # Java unit and integration tests (needs local MySQL), never calls the API
python3 -m unittest discover -s scripts     # seed script tests
python3 -m unittest discover -s eval        # evaluation script tests
```

## AI tools used
I used Claude in chat as a design partner and reviewer. Claude Code wrote most of the implementation code, from
plans I reviewed and approved. I chose the approach at each step, reviewed the diffs, ran the app and the tests, and
made every commit. More in [AI usage](docs/DESIGN.md#ai-usage).

## Shortcuts taken
- No login or roles: an analyst only states a name.
- A single workspace in practice: a migration creates one and the pages always use it.
- The demo seed imports the baseline as "both valid", so the seeded repository was never reviewed by a person.
- No crash recovery: a document left in processing by a restart is not picked up again.
- Pattern-based personal-data masking only (emails, UK phone numbers and NI numbers), and no OCR.

The full list is in [Shortcuts taken](docs/DESIGN.md#shortcuts-taken).

## More detail
All in [docs/DESIGN.md](docs/DESIGN.md):
- [How it works](docs/DESIGN.md#how-it-works)
- [Design decisions and trade-offs](docs/DESIGN.md#design-decisions-and-trade-offs)
- [At 1,000 documents](docs/DESIGN.md#at-1000-documents)
- [Security and privacy](docs/DESIGN.md#security-and-privacy)
- [Evaluation](docs/DESIGN.md#evaluation): recall 21 / 36 on 25 sample documents, precision 1.2% (a lower bound)
- [Improvements](docs/DESIGN.md#improvements-roughly-by-impact)
- [Known limitations](docs/DESIGN.md#known-limitations)
