# Document Consistency Service

A document repository that refuses to contradict itself. When a PDF, Word document or Excel workbook is uploaded,
the service extracts its facts with their exact location, and checks them against each other and against the facts
already in the repository. It shows every conflict with both quotes side by side. An analyst resolves each one before
the document is accepted.

**Principle: AI gathers evidence, code decides, a human makes every final decision.**

## The problem
Organisations keep their facts spread across many documents: annual reports, board minutes, policies, contracts,
price lists and registers. Over time these drift apart. A handbook says one thing about annual leave, while a later
memo says another. A contract's payment terms differ from the supplier register, or a summary table disagrees with
the body text above it. Nobody notices until the wrong figure is relied on.

This service keeps a repository's *current* knowledge consistent:
- **Every fact is located.** It records a page, paragraph, table row or spreadsheet cell, plus a verbatim quote.
- **Conflicts are checked twice.** Each new document is checked against itself and against every current fact
  already in the repository.
- **A person decides every conflict.** For each one, keep the new fact, keep the existing one, accept both as valid,
  or dismiss it as not a conflict.
- **Nothing is deleted.** Older statements become SUPERSEDED or INCORRECT, with a full audit trail.

## Architecture

```mermaid
flowchart TD
    U["Upload<br/>.pdf .docx .xlsx"] --> T["Text extraction<br/><i>code</i><br/>page · paragraph · table row · sheet row"]
    T --> S{"Spreadsheet?"}
    S -- yes --> SF["Spreadsheet facts<br/><i>code only</i>"]
    S -- no --> LF["Fact extraction<br/><i>LLM proposes</i>"]
    LF --> V["Verify quote and numbers<br/>parse values<br/><i>code</i>"]
    SF --> C
    V --> C["Candidate matching<br/><i>code</i><br/>shared content words, top 5 per fact"]
    C --> R["Rules<br/><i>code</i><br/>skip pairs that cannot conflict"]
    R --> J["Judge<br/><i>LLM</i><br/>label + confidence + rationale"]
    J --> A["Analyst review<br/><i>human</i><br/>resolve every open conflict"]
    A --> D["Accept or reject<br/><i>one transaction</i>"]

    subgraph LLM["LlmClient chain"]
        direction LR
        M["Personal-data masking"] --> K["Response cache"] --> API["Claude API"]
    end
    LF -.-> LLM
    J -.-> LLM

    D --> DB[("MySQL<br/>facts · conflicts · audit log")]
    C <--> DB
```

- **Text extraction** splits each file into located chunks. PDFs split by page, Word files by paragraph and table
  row, and workbooks by sheet row.
- **Fact extraction.** An LLM reads prose and proposes facts. Code keeps a fact only if its quote occurs verbatim in
  the chunk and every number in its value occurs in the quote, so the model cannot invent a figure. Spreadsheets
  are handled entirely in code.
- **Candidate matching** finds related facts by shared content words, not equal keys, because the same thing is
  often worded differently in different documents. A bounded, indexed lookup keeps each upload's work fixed as the
  repository grows.
- **Rules** skip pairs that cannot conflict before any LLM call: different periods, different currencies, the same
  value written differently, and so on.
- **The judge** labels each remaining pair: contradiction, legitimate update, not a conflict, or ambiguous. Code
  auto-dismisses only "not a conflict" at confidence 0.90 or above. Everything else stays open for the analyst.
- **Accept** is one all-or-nothing transaction. Superseded facts are locked in id order, and a concurrent change
  returns `409` with nothing changed.

All LLM calls go through one `LlmClient` chain:
- **Masking:** emails, UK phone numbers and National Insurance numbers are swapped for placeholders before anything
  leaves the process.
- **Cache:** a file-based response cache makes re-runs free.
- **Claude API:** the model is given no tools, must reply with structured output, and every reply is validated in
  code.

The code is organised by layer (`controller`, `service`, `repository`, `model`, `client`), with services grouped by
pipeline stage. Details are in [How it works](docs/DESIGN.md#how-it-works).

## Tech stack
- **Backend:** Java 21, Spring Boot 4 (Web, Validation, Data JPA, Actuator), Gradle (Kotlin DSL)
- **Data:** MySQL 8, Flyway migrations, Hibernate in `validate` mode
- **Documents:** Apache PDFBox (PDF), Apache POI (DOCX, XLSX)
- **LLM:** Anthropic Java SDK, Claude Haiku 5.5 with structured output
- **UI:** server-rendered Thymeleaf pages, plus a REST API under `/api/v1` with OpenAPI / Swagger UI (springdoc)
- **Errors:** RFC 9457 `ProblemDetail` throughout
- **Tests:** JUnit 5, AssertJ, Mockito, and integration tests against a real MySQL schema
- **Scripts:** Python 3.9+ standard library only, for seeding and evaluation

## Run it locally

### Prerequisites
- Java 21
- MySQL 8.0.16 or later
- Python 3.9 or later (scripts only)
- An Anthropic API key, needed only for live LLM calls. The tests never call the API.

### Setup
1. Create the two databases. Flyway creates the tables on start-up. The test suite cleans and re-creates
   `consistency_test` on every run.
   ```bash
   mysql -uroot -e "CREATE DATABASE consistency; CREATE DATABASE consistency_test"
   ```
2. Configure the credentials with environment variables:
   ```bash
   export DB_USERNAME=root DB_PASSWORD=... ANTHROPIC_API_KEY=...
   ```
   Alternatively, copy `src/main/resources/application-local.example.yaml` to `application-local.yaml` in the same
   folder (it is git-ignored) and run with the `local` profile.
3. Start the app:
   ```bash
   ./gradlew bootRun                                          # environment variables
   ./gradlew bootRun --args='--spring.profiles.active=local'  # application-local.yaml
   ```

| URL                                   | What                       |
|---------------------------------------|----------------------------|
| http://localhost:8080/                | Documents and review pages |
| http://localhost:8080/swagger-ui.html | REST API (Swagger UI)      |
| http://localhost:8080/actuator/health | Health check               |

### Try it
1. On the Documents page, enter a name (there is no login) and upload a document.
2. Once processing finishes, open its review page and resolve each conflict.
3. Accept the document, or reject it with a reason.

To load a baseline in one go, put your documents in `samples/` (git-ignored), named with a numeric prefix such as
`01_report.pdf`. Then run `python3 scripts/seed.py --all`. It uploads them in numeric order, one at a time, resolves
each conflict as "both valid" and accepts each document. `--demo` does the same, but holds back a few numbers so
they can be uploaded by hand. The 25-document evaluation corpus used below is fictional and is not distributed with
the repository.

To replay recorded LLM replies without an API key, add `--args='--consistency.llm.mode=cache-only'`. This needs a
populated `llm-cache/`.

### Tests
```bash
./gradlew test                              # unit + integration tests (local MySQL), never calls the API
python3 -m unittest discover -s scripts     # seed script tests
python3 -m unittest discover -s eval        # evaluation script tests
```
Tests that need the local `samples/` folder, a warm cache or a live API key skip themselves when those are absent.

## How quality is measured
**Automated tests.**
- Every pure component has plain unit tests with fixtures built in the test itself: extractors, value parser,
  candidate scoring, rules and reply parsers.
- The upload, review, accept and reject flows are covered by integration tests against MySQL, with a fake
  `LlmClient`.

**Offline evaluation.**
- `eval/evaluate.py` compares the conflicts the system stores with a hand-checked ground truth for a 25-document
  fictional company corpus.
- The ground truth has 53 rows: 30 real contradictions, 6 legitimate updates, 13 "not a conflict" traps and 4
  ambiguous cases.
- Results for the view the analyst sees (2026-12-06):

| Measure | Result |
|---|---|
| Recall | 21 / 36 (58%) |
| Recall within a document | 3 / 3 |
| Recall across documents | 18 / 33 |
| Precision | 1.2% (a lower bound: the ground truth is not exhaustive) |

Precision is low partly by design, since the system favours recall; also, the ground truth is not exhaustive, so
some unlisted conflicts may be real, and most of the noise comes from four repetitive documents (see below).

**What the numbers say.**
- **Every miss was traced to its stage.** All 15 happened before the judge: 9 at fact extraction, 6 at candidate
  selection. None was lost to a rule or to auto-dismissal.
  ([diagnosis](eval/results/missed-rows-2026-12-06.md))
- **Most of the noise comes from a few documents.** About 70% of surfaced conflicts come from four long, repetitive
  documents, where the same tables repeat at every board meeting.
- **One change was tried and reverted.** Widening the extraction prompt recovered all six targeted misses, but lost
  five other rows and added 79% more noise, so it was reverted.
  ([report](eval/results/experiment-widened-extraction-2026-12-06.md))

Full method, weaknesses and results: [Evaluation](docs/DESIGN.md#evaluation).

## Trade-offs

| Decision | Why | Cost |
|---|---|---|
| Lean towards recall over precision | A missed conflict can never be reviewed; a false alarm costs a click | Low precision on repetitive documents |
| Code verifies every LLM output | Verbatim quotes and numbers mean the model cannot invent a fact or a figure | Some real facts are dropped |
| Auto-dismiss only "not a conflict" at confidence ≥ 0.90 | An early run dismissed a real contradiction at 0.85 | More pairs left open for the analyst |
| Unjudged pairs block acceptance | Fails safe: if the LLM is down, nothing reaches the repository unchecked | More clicks during an outage |
| Resolve at fact level; documents are immutable | Every change is a status change with a full audit trail | An out-of-date document is flagged, never corrected |
| Candidates by shared words, not embeddings | Simple, explainable, indexed and bounded per upload | True synonyms with no shared word are missed |
| Server-rendered pages | Fast, simple pages with almost no JavaScript | Status polling rather than live updates |

More in [Design decisions and trade-offs](docs/DESIGN.md#design-decisions-and-trade-offs) and
[At 1,000 documents](docs/DESIGN.md#at-1000-documents).

## What I'd improve next
1. **Cut candidate noise.** Treat a section heading's date as the period of a table repeated at every meeting.
   This would remove most of the board-minutes noise.
2. **Widen prose extraction** (identifiers, addresses, start dates, data locations), but only once the noise is down.
   The experiment showed that the order matters.
3. **Strengthen the spreadsheet path.** Turn plain-text cells into facts and include column headers in matching. Up
   to 6 missed rows depend on this.
4. **Scale out.** Add a queue with workers for extraction, an ordered queue per workspace for detection and accept,
   and bounded LLM concurrency.
5. **Production hardening.**
   - Single sign-on with roles, and CSRF protection on the pages.
   - Encryption at rest.
   - Masking of names and addresses.
   - Crash recovery for documents caught mid-processing.
6. **Re-check concurrent reviews on accept**, so two documents in review at the same time are compared with each
   other.

The full list is in [Limitations and improvements](docs/DESIGN.md#limitations-and-improvements).

## How it was built
I designed the architecture and made every key decision, using Claude as a thinking partner. Claude Code implemented 
much of the code from plans I wrote and approved. I reviewed every diff, ran the app and the tests, and made every commit. 
Details, including where AI output was wrong and how it was caught, are in AI usage. [AI usage](docs/DESIGN.md#ai-usage).
