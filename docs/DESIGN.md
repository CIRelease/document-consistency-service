# Design notes

A contradiction-aware document repository. When a document (.pdf, .docx or .xlsx) is uploaded, the service extracts
its facts with their exact location and checks them within the document and against the repository's current facts.
Every conflict is shown with both quotes side by side, and an analyst resolves each one before the document is
accepted; older statements become SUPERSEDED or INCORRECT and are never deleted.

**Principle: "AI gathers evidence, code decides, a human makes every final decision."**

**Quick start** (details in [Running it](#running-it)):
```bash
mysql -uroot -e "CREATE DATABASE consistency; CREATE DATABASE consistency_test"  # MySQL 8 defaults to utf8mb4
export ANTHROPIC_API_KEY=...         # or use cache-only mode with a warm llm-cache/
./gradlew bootRun                    # terminal 1: http://localhost:8080
python3 scripts/seed.py --demo       # terminal 2: needs the sample documents in samples/
# Then upload samples/06_HR_Memo_Annual_Leave_Mar2026.pdf on the Documents page and open its review page.
```

```
upload (.pdf .docx .xlsx)
  │
  ▼
text extraction ......... code    located chunks: page, paragraph, table row, sheet row
  │
  ▼
fact extraction ......... LLM     Claude Haiku 5.5, structured output, cached, personal data masked
  │                       code    checks every quote and number, parses values; spreadsheets: code only
  ▼
candidate matching ...... code    shared content words, Dice ≥ 0.30, at most 5 pairs per fact
  │
  ▼
rules ................... code    skip pairs that cannot conflict (other period, currency, same value, ...)
  │
  ▼
LLM judge ............... LLM     label + confidence; code auto-dismisses only NOT_A_CONFLICT ≥ 0.90
  │
  ▼
analyst review .......... human   resolve every open conflict
  │
  ▼
accept or reject ........ code    one transaction: facts become CURRENT, SUPERSEDED, INCORRECT or DISCARDED
```

**Evaluation** (2026-12-06, commit aa7634c, [full report](../eval/results/evaluation-2026-12-06.md)), on 25 sample
documents against a ground truth drafted with AI help and checked by hand, in the view the analyst sees:

| Measure | Result |
|---|---|
| Recall | 21 / 36 (58%) |
| Recall within a document | 3 / 3 |
| Recall across documents | 18 / 33 |
| Precision | 1.2% (a lower bound: the ground truth is not exhaustive) |

- **Why precision is low:** about 70% of the conflicts shown (2,934 of 4,196) come from four long, repetitive
  documents (03, 04, 09 and 21). In the board minutes the same tables repeat at every meeting, with the meeting date
  only in the section heading.
- **Where recall is lost:** all 15 misses happened before the judge, at fact extraction (9) or candidate selection
  (6). None was lost to a rule or to auto-dismissal ([diagnosis](../eval/results/missed-rows-2026-12-06.md)).

Contents: [Running it](#running-it) · [How it works](#how-it-works) ·
[Design decisions](#design-decisions-and-trade-offs) · [At 1,000 documents](#at-1000-documents) ·
[Security and privacy](#security-and-privacy) · [Evaluation](#evaluation) · [Shortcuts taken](#shortcuts-taken) ·
[Limitations and improvements](#limitations-and-improvements) · [AI usage](#ai-usage)

## Running it

### Prerequisites
- Java 21.
- MySQL 8.0.16 or later (CHECK constraints are enforced from 8.0.16), with two schemas:
  ```sql
  CREATE DATABASE consistency      CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
  CREATE DATABASE consistency_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
  ```
  Flyway creates the tables on start-up. The test suite **cleans and re-creates** `consistency_test` on every run.
- An Anthropic API key in the environment variable `ANTHROPIC_API_KEY` (not needed for the tests).
- Python 3.9 or later for the scripts (standard library only).

| Variable            | Default | Purpose        |
|---------------------|---------|----------------|
| `DB_USERNAME`       | `root`  | MySQL user     |
| `DB_PASSWORD`       | (empty) | MySQL password |
| `ANTHROPIC_API_KEY` | (none)  | Claude API key |

Alternatively, copy `src/main/resources/application-local.example.yaml` to `src/main/resources/application-local.yaml`
(git-ignored), fill it in and run with the `local` profile.

### Start the app
```bash
./gradlew bootRun                                          # http://localhost:8080
./gradlew bootRun --args='--spring.profiles.active=local'  # with application-local.yaml
```

| URL                                   | What             |
|---------------------------------------|------------------|
| http://localhost:8080/                | Documents page   |
| http://localhost:8080/swagger-ui.html | Swagger UI       |
| http://localhost:8080/v3/api-docs     | OpenAPI document |
| http://localhost:8080/actuator/health | Health check     |

### Demo
1. **Reset**, with the app stopped (the script refuses to run while it is up): `scripts/reset-demo.sh --yes`.
   It drops and recreates the dev schema `consistency` (never `consistency_test`) and deletes the stored files in
   `data/files`. It keeps `llm-cache/`, so replies already paid for are reused. The database password goes to the
   mysql client through `MYSQL_PWD` and is never printed.
2. **Start the app.**
3. **Seed a baseline:** `python3 scripts/seed.py --demo`. It uploads `samples/` in numeric order, except 02, 06, 07,
   09, 13, 20 and 21, which are held back. Files go strictly one at a time: each is polled every 3 s until it needs
   review, every open conflict is resolved as **both valid** with the note "Baseline import, not reviewed" (both
   facts stay CURRENT, nothing is decided), and the document is accepted. The script prints one line per file
   (counts and seconds, never document text) and stops at the first failure.
4. **Upload a held-back file** on the Documents page, for example `06_HR_Memo_Annual_Leave_Mar2026.pdf`, a memo that
   changes a policy the handbook states. Its review page shows the conflicts against the seeded repository.

Options: `--base-url` (default `http://localhost:8080`), `--samples` (default `samples`), `--workspace` (default 1).

### Evaluation run
1. Put the ground truth at `eval/ground_truth.csv`. It is git-ignored, because it quotes the sample documents.
2. Reset and start the app, then run `python3 scripts/seed.py --all`. The seed waits up to 900 s per document
   (`TIMEOUT_SECONDS`), because a large document can take more than 5 minutes on a live run.
3. Run `python3 eval/evaluate.py`. It writes `eval/results/evaluation-<date>.md` (a second run on the same day gets
   a `-2` suffix) and prints the headline numbers. Reports hold only names, locations, ids and counts.

Nothing under `src/main` reads `eval/`.

### Cache-only mode (offline demo)
Add `--args='--consistency.llm.mode=cache-only'` to replay only what `llm-cache/` already holds. A request that is
not in the cache fails its document.

| `consistency.llm.mode` | Behaviour                                                    |
|------------------------|--------------------------------------------------------------|
| `live`                 | Answer from the cache, call the API on a miss                |
| `cache-only`           | Answer from the cache only; a miss is an error               |
| `disabled`             | No LLM calls at all                                          |
| (not set)              | `live` when `ANTHROPIC_API_KEY` is set, otherwise `disabled` |

### Tests
```bash
./gradlew test                              # unit and integration tests (needs local MySQL), never calls the API
python3 -m unittest discover -s scripts     # scripts/test_seed.py
python3 -m unittest discover -s eval        # eval/test_evaluate.py
```

Optional reports over a local, git-ignored `samples/` folder (each is skipped when the folder is absent):
- `./gradlew test --tests '*SamplesExtractionTest'`: every text extractor, to `build/samples-report.txt`.
- `./gradlew test --tests '*SpreadsheetFactsReportTest'`: spreadsheet facts, to `build/spreadsheet-facts-report.txt`.
- `./gradlew test --tests '*LlmCostEstimateTest'`: extraction tokens and cost, to `build/llm-estimate.txt`.
- `DETECTION_REPORT=1 ./gradlew test --tests '*DetectionCountsReportTest'`: candidates, rule skips and judged pairs,
  with extraction replayed from `llm-cache/` and a scripted judge, to `build/detection-counts-report.txt`.
- `LLM_LIVE_TEST=true ANTHROPIC_API_KEY=... ./gradlew test --tests '*AnthropicLlmClientLiveTest'`: two tiny live
  calls (a fraction of a cent), the second checking structured output.

### Cost of a full live run
`--all` with an empty cache, at the Claude Haiku 5.5 list prices in `application.yaml` ($0.10 input and $0.50 output
per million tokens):
- **Fact extraction:** about 99 batches, 336,000 input and 101,000 output tokens: about **$0.08**
  (`LlmCostEstimateTest`).
- **Judging:** about 610 input and 85 output tokens per pair, so about $0.10 per 1,000 judged pairs. The cap of 300
  judged pairs per document bounds it at about $0.8 for 25 documents.
- **Total:** typically about **$0.2**, and under $1 in the worst case. A warm `llm-cache/` makes most of a re-run free.

### Pages and API
There is no login. Analysts **identify** themselves, which is not authentication: the pages ask for a name (2 to 60
characters, kept in the HTTP session), and every API request that changes something must send `X-Analyst-Name`
(otherwise `400`). The name is recorded as the uploader and as the actor in the audit log.

All errors are RFC 9457 ProblemDetail. Full details are in Swagger UI.

| Method and path                                           | What                                              |
|-----------------------------------------------------------|---------------------------------------------------|
| `POST /api/v1/workspaces/{workspaceId}/documents`         | Upload (multipart field `file`); `202` + Location |
| `GET  /api/v1/workspaces/{workspaceId}/documents?status=` | List documents, newest first                      |
| `GET  /api/v1/documents/{documentId}`                     | One document                                      |
| `GET  /api/v1/documents/{documentId}/chunks`              | Extracted text chunks with locations              |
| `GET  /api/v1/documents/{documentId}/facts`               | Extracted facts with location, quote and value    |
| `GET  /api/v1/documents/{documentId}/conflicts`           | Conflicts, both facts side by side, open first    |
| `POST /api/v1/conflicts/{conflictId}/resolution`          | Resolve a conflict `{resolution, factId?, note?}` |
| `POST /api/v1/documents/{documentId}/accept`              | Accept a document in review                       |
| `POST /api/v1/documents/{documentId}/reject`              | Reject a document in review `{reason}`            |
| `GET  /api/v1/workspaces/{workspaceId}/audit-events`      | Audit log, newest first (at most 200)             |

```bash
curl -i -H 'X-Analyst-Name: Jane Doe' -F file=@report.pdf http://localhost:8080/api/v1/workspaces/1/documents
```

Uploads are checked by extension **and** content signature (PDF, or ZIP for DOCX and XLSX) and stored under their
SHA-256, never their original filename. The same file cannot be a live document twice in a workspace (`409`), but
can be uploaded again once the earlier copy was rejected or failed.

## How it works

### Text extraction (code)
After the upload commits, a small background thread pool extracts the text (UPLOADED → PROCESSING, or FAILED with a
short reason such as a password-protected PDF, a corrupt file or no extractable text). Each chunk is one locatable
unit:

| Format | Chunk                                    | Location example            |
|--------|------------------------------------------|-----------------------------|
| PDF    | one page (long pages split at sentences) | `Page 3`                    |
| DOCX   | one paragraph                            | `Fees › Annual fee · ¶12`   |
| DOCX   | one table row, `Header: value \| …`      | `Fees › Table 2 · row 3`    |
| XLSX   | one row, `Header: value \| …`            | `Revenue!A5:F5`             |

No row is dropped. DOCX merged cells are resolved by cell identity, XLSX formulas are never evaluated (the cached
result is used) and dates are shown as ISO.

### LLM client
All LLM calls go through one `LlmClient` chain: **personal-data masking → response cache → Claude API**.
- **Masking.** Emails, UK phone numbers and UK National Insurance numbers become placeholders such as `[EMAIL_1]`
  before the cache or the API sees them, and the real values are put back in the reply.
- **Cache.** One JSON file per reply in `llm-cache/` (git-ignored), keyed by the SHA-256 of the model, prompt
  version, effort, max tokens, system prompt, user prompt and schema. Changing any of them never reuses an old
  answer. Prompts carry no database ids, so the cache still answers after a reset or a re-upload.
- **API.** Official Anthropic Java SDK, no tools, a 120 s timeout and the SDK's retries for 408, 409, 429 and 5xx.
  Each request sends an explicit `effort` (default `low`).

Before extraction, spreadsheet chunks are left out (code handles them), and a sentence with no digits that repeats
within a document is sent once only. The rest goes in batches of up to 12,000 characters, each chunk tagged with its
position in the batch and its location label (`<chunk id="2" location="Fees › Annual fee · ¶12">`).

### Fact extraction (LLM proposes, code checks)
- **Prose.** A generic system prompt (`src/main/resources/prompts/fact-extraction-system.txt`, version
  `fact-extraction-v2`) asks for what is officially true: figures, dates, contract terms, policy rules, roles,
  headcount and thresholds, skipping examples and routine operational metrics. Chunk text is marked as untrusted
  data. The reply is structured output whose schema is built from the Java enums. Each fact has `chunkId`,
  `category`, `entity`, `attribute`, `qualifier` (a period, as-at date or condition only), `valueText` (as written,
  with units, rate basis and bound) and `valueType`, plus a verbatim `quote`.
- **Checks in code.** A fact is kept only if its chunk id belongs to the batch, its quote occurs in that chunk's
  stored text (whitespace, quote marks and dashes folded) and every number in its value occurs in the quote. The
  stored quote is the chunk's own span, never the model's copy.
- **Unreadable reply:** evicted from the cache and asked for once more; still unreadable fails the document.
- **Truncated reply** (at `extraction-max-tokens`, default 8192): the batch is split into halves, each tagged from 1
  again, recursively down to one chunk. Truncated replies are never cached. A single chunk still truncated fails the
  document.
- **Failures.** An unavailable LLM, a failed call or an unreadable reply sends the document to FAILED with the reason
  on its page. A spreadsheet-only document needs no LLM.

All of a document's facts are stored together as PENDING. The audit log records FACTS_EXTRACTED or
FACT_EXTRACTION_FAILED, with counts only.

### Normalisation (code)
- **Values** are parsed with BigDecimal: amounts with currency (£ € $, k, m, bn, "million", pence), percentages,
  numbers, ISO dates and durations.
  - Money rates keep their basis: "45p per mile" is 0.45 GBP/mile. A basis given as the qualifier ("per day") or
    written right after the value in the quote is recovered.
  - Bounds ("up to", "within", "at least") are ignored when parsing but kept in the value text.
  - Durations get months only when the conversion is exact ("30 days" stays 30 DAYS).
  - Anything that does not parse cleanly (ranges, surrounding words, a month without a day) is kept as TEXT.
- **Spreadsheets** (no LLM). Below the header row, each number or date cell becomes a fact: entity = sheet name,
  attribute = row label, qualifier = column header.
  - Text cells count only if they parse as money with a currency, a percentage or a full date. Plain words are
    ignored.
  - A currency token such as "(£m)" in the column header, row label or a title row sets the currency and scale.
  - The row label is the leftmost text column with unique values (or two label cells, plus the row reference).
  - When most row labels are periods (Apr-25, FY2026, Q1 2026), attribute and qualifier swap.
  - A code-like label (no spaces, contains a digit) is joined to the row's next text cell.
  - Two facts of a sheet never share attribute and qualifier; any remaining clash gets the cell reference.
  - "%" cells are stored in percentage points.

### Candidate selection (code)
Related facts are often worded differently ("Business travel meal allowance | daily maximum" and "Meal allowance
(more than 5 hours away) | rate"), so candidates are found by **shared content words**, not equal keys.
- **Terms.** The content words of each fact's entity and attribute are stored in `fact_term` (folded, function
  words, numbers and single letters dropped, simple plurals folded). Category is not used: it is the least reliable
  field.
- **Score.** The Dice coefficient of the two term sets. Pairs need **≥ 0.30**.
- **Attribute path.** A cross-document prose pair below 0.30 is still a candidate if the two attributes share an
  informative term ("paid holiday | full-time entitlement" and "standard annual leave | annual leave entitlement").
  These rank below the others and only fill free slots. Not used within a document or for spreadsheet cells.
- **Common terms are ignored:** a term in more than 5% of the pool and in at least 50 facts (sheet names, the
  organisation's own name). Within a document, a term in more than 10% of its facts and in at least 5 of them is
  ignored too.
- **Bounded lookup.** One SQL query per distinct term set returns the **50** pool facts sharing the most terms,
  read from the index `ix_fact_term_lookup (workspace_id, term, fact_id)`. The pool is the workspace's CURRENT facts
  from other documents (cross-document) plus the document's own facts (within-document).
- **Top 5 per fact**, kept after the rules, so pairs the rules would skip cannot fill the slots.

### Rules (code, before any LLM call)
A pair is skipped, with the reason counted in the audit log, when:

| Rule          | Skips |
|---------------|-------|
| Same sheet    | Two cells of one sheet (the extractor never gives two the same attribute and qualifier) |
| Same sentence | Both quotes are the same sentence after folding case, whitespace and punctuation |
| Value type    | Both values parsed, into different types (MONEY against PERCENT). TEXT values go to the judge |
| Qualifier     | Both name a dated period or as-at date, and they differ (FY2025 against FY2026). Undated qualifiers ("first 10,000 miles") and "from" dates go to the judge. Two spreadsheet cells with different column headers are always skipped |
| Currency      | £100 against €117 |
| Rate basis    | £35 per day against £120 per night. An amount with no basis is still compared |
| Same value    | £12.1m against £12.10m, with the same bound ("up to £1m" and "above £1m" go to the judge) |

### Judge (LLM)
- **Batches** of 10 pairs, with a generic prompt (`src/main/resources/prompts/conflict-judge-system.txt`, version
  `conflict-judge-v2`), through the same masking → cache → API chain, as structured output.
- **Instructions.** NOT_A_CONFLICT only when the facts clearly concern different things; when unsure, AMBIGUOUS.
  Scope wording that differs only in phrasing describes the same thing. Different caps for the same item conflict,
  even if one says "up to". A body figure that differs from the same item in a summary table is a contradiction.
- **Input.** For both facts: filename, location, entity, attribute, qualifier, value as written, type, normalised
  value and quote. Pairs are numbered within the batch; database ids are never sent.
- **Output.** A category (CONTRADICTION, LEGITIMATE_UPDATE, NOT_A_CONFLICT or AMBIGUOUS), a confidence and a
  one-sentence rationale.
- **Checks in code.** A verdict is kept only if its pair id belongs to the batch and is not repeated, its category is
  known, its confidence is between 0 and 1, and every number in its rationale is a whole number found in the facts.
- **Failures never fail the document.** A missing or invalid verdict, an unreadable reply (after one retry), a failed
  call or an unavailable LLM leaves those pairs AMBIGUOUS. After a failed call no more calls are made for that
  document. At most 300 pairs per document are judged (highest similarity first); the rest are stored as AMBIGUOUS.

### Who decides what

| Step | Who | Decides |
|---|---|---|
| Fact extraction | LLM proposes, code checks | Which facts are stored: only those whose quote and numbers are verified |
| Candidates and rules | Code | Which pairs are compared; obvious non-conflicts are skipped |
| Judge | LLM | A label, a confidence and a rationale for each pair. It closes nothing on its own |
| Auto-dismiss | Code | Only NOT_A_CONFLICT with confidence ≥ 0.90 becomes AUTO_DISMISSED: collapsed on the page, re-openable, not blocking |
| Everything else | Stays OPEN | Every other label, AMBIGUOUS, failed and unjudged pairs |
| Final decision | Analyst | Every resolution, and accept or reject |

Every pair that reaches the judge is stored in `conflict` with both facts, scope, category, confidence, rationale,
similarity, how the category was reached, prompt version, model and status. A unique key on the pair (in either
order) prevents duplicates. The audit log records CONFLICTS_DETECTED with counts only. All settings are under
`consistency.detection` in `application.yaml`.

### Review workflow (analyst)
The Documents list shows each document's open conflicts. The review page shows what the decision needs:

| Status | What the page shows |
|---|---|
| UPLOADED, PROCESSING | A status line, checked every 3 seconds; the page reloads when the document is ready |
| REVIEW_REQUIRED | **Accept** (disabled while conflicts are open, with the reason: "3 conflicts still open (1 not assessed by the judge)") and **Reject…** (asks for a reason). Then the conflicts, "Against the repository" first, then "Within this document". Each open card shows category, confidence, rationale and both facts with value, normalised value, quote and location, with buttons and an optional note. A resolved card collapses to one line with a **Change** link |
| ACCEPTED, REJECTED | Who decided and when, the reject reason and every resolution |
| FAILED | The failure reason |

Three collapsed rows load only when opened: the auto-dismissed pairs, the extracted facts and the extracted text.
They are server-rendered fragments; the page never calls the JSON API, and forms use POST-redirect-GET.

**Resolving** is allowed only while the document is REVIEW_REQUIRED. A conflict can be resolved again (the latest
decision counts), each change is audited, and nothing changes in the repository until accept.

| Resolution     | Scope           | On accept: this document's fact | On accept: the other fact |
|----------------|-----------------|---------------------------------|---------------------------|
| KEEP_NEW       | repository      | CURRENT                         | SUPERSEDED, linked to its replacement |
| KEEP_EXISTING  | repository      | INCORRECT                       | unchanged                 |
| KEEP_THIS      | within document | the kept fact CURRENT           | the other fact INCORRECT  |
| BOTH_VALID     | either          | CURRENT                         | unchanged (CURRENT)       |
| NOT_A_CONFLICT | either          | CURRENT                         | unchanged (CURRENT)       |

KEEP_THIS needs the `factId` to keep. A note of up to 500 characters is optional. Resolving an auto-dismissed pair
re-opens it.

**Accepting** is one transaction, all or nothing:
1. Every conflict must be decided. An OPEN conflict blocks the accept (409), including pairs the judge never
   assessed, which are counted separately in the message.
2. The resolutions must agree: a fact that one resolution keeps and another rejects blocks the accept (409).
3. Each fact to be superseded is locked, in ascending id order, and must still be CURRENT. If another document
   changed it after this review started, the accept fails (409) and nothing changes.
4. The document's facts become CURRENT (or INCORRECT where rejected); replaced repository facts become SUPERSEDED.
5. The document becomes ACCEPTED, and DOCUMENT_ACCEPTED is audited with counts.

**Rejecting** needs a reason (1 to 500 characters, stored on the document, not in the audit log). The document's
facts become DISCARDED and its open conflicts CLOSED. A rejected file can be uploaded again.

### Fact statuses
| Status     | Meaning |
|------------|---------|
| PENDING    | Extracted from a document still in review |
| CURRENT    | Part of the repository's knowledge; the only status compared with new uploads |
| SUPERSEDED | Replaced by a newer fact (KEEP_NEW); links to its replacement |
| INCORRECT  | Rejected by a resolution when its document was accepted |
| DISCARDED  | From a rejected or failed document; kept for audit |

### Documents are never edited
Decisions change the status of facts, conflicts and documents only, and nothing is deleted. A document made out of
date by a later decision is flagged on its page ("2 facts superseded by <document>. This document is out of date.").
The audit log is append-only and holds ids, enums and counts, never document text. Logs never hold document text,
facts, prompts or replies at INFO or above.

## Design decisions and trade-offs

| Decision | Why | Cost |
|---|---|---|
| Resolve at fact level; documents are immutable | The repository's knowledge is its facts. Every change is a status change with a full trail | An out-of-date document is only flagged, never corrected |
| Unjudged pairs block acceptance | Fails safe: when the LLM is down, nothing reaches the repository unchecked | More clicks for the analyst during an outage |
| Auto-dismiss only NOT_A_CONFLICT at 0.90 or above | On an early live run the judge dismissed a planted contradiction at 0.85 (the threshold was 0.70). In the baseline, 14 detections on positive rows that the judge labelled NOT_A_CONFLICT below 0.90 stayed visible. The evaluation counts one row (RC28) as found only among auto-dismissed pairs; the diagnosis shows that pair involved a different fact and was rightly dismissed. No real contradiction was lost to auto-dismissal | More pairs left open for review |
| Lean towards recall over precision | A missed conflict can never be reviewed; a false alarm costs a click | Precision of 1.2% on the sample set |
| Guard concurrent reviews at accept | Facts to supersede are locked in ascending id order, so two accepts cannot deadlock; a clash returns 409 and changes nothing | Documents in review at the same time are not compared with each other |
| Server-rendered pages, fragments loaded on demand | Simple, fast pages with almost no JavaScript | Status polling, no live updates |
| LLM cache keyed without database ids | Re-runs after a reset are mostly served from the cache at no cost. Judge batching is not yet fully deterministic, so some judge batches are re-sent (see improvements) | The key must include every prompt input |
| Code checks every LLM output | Verbatim quotes and numbers mean the model cannot invent a fact or a figure | Some real facts are dropped |
| Ignore category when matching | It is the least reliable field across documents | More candidate pairs |

## At 1,000 documents
The design target is up to 1,000 documents of about 100 pages each. The sample is 25 documents, about 440 pages of
prose plus workbooks, so the target is about **230 times** the sample. Every figure marked *(estimate)* below is a
linear projection, not a measurement.

**Measured.**
- The baseline run gave 25 documents, 6,357 facts (4,625 from spreadsheets, 1,732 from prose), 4,196 surfaced
  conflicts and 2,479 auto-dismissed ones, at roughly 10 seconds to 5 minutes per document.
- Three ratios come from the dev database (SELECT only). It holds the reverted widened-extraction run, so I used it
  only for ratios the prompt barely affects:
  - about 4.4 `fact_term` rows per prose fact and 4.6 per spreadsheet fact;
  - about 3 facts per spreadsheet row;
  - an average of 224 chunks per document (374 per DOCX, 28 per PDF, 267 per workbook).

**Bounded per upload, whatever the repository size:**
- **Candidates:** one SQL query per distinct term set returns at most 50 facts, read from the index
  `ix_fact_term_lookup (workspace_id, term, fact_id)`. At most 5 pairs are kept per new fact.
- **Judge calls:** at most 300 pairs per document, in batches of 10, so at most 30 calls.
- **Cost:** extraction is about $0.02 per 100 pages (the baseline's $0.08 for about 440 pages), and judging is at
  most about $0.03 per document. That is about **$0.05 per document**, or about **$50 for 1,000** at list prices
  with an empty cache *(estimate)*.

**What grows:**
- **Tables** *(estimates)*:
  - about 1.5 million facts (6,357 × 230);
  - about 6.6 million `fact_term` rows;
  - about 1.3 million chunks.

  The lookup reads the index only, but each term's posting list grows with the repository, so each query reads
  more rows.
- **Noise.** A larger pool fills the 50-fact shortlist and the 5 slots per fact more easily. The common-term cutoff
  (5% of the pool) rises to about 73,000 facts *(estimate)*, so more shared words count as evidence.
- **Pairs over the judge cap.** This is already visible in the sample: document 04 had 1,009 surfaced conflicts
  against a cap of 300 judged pairs, so at least 709 were never judged. At the sample's prose ratio (1,732
  prose facts over about 440 pages), a 100-page prose document would have about 400 facts and up to about 2,000
  kept pairs at 5 per fact *(estimate)*, still far over the cap. Everything over 300 is stored as AMBIGUOUS and OPEN,
  and blocks acceptance until an analyst decides it. At this scale that, not cost, is the binding limit.

**Bulk load.**
- Strictly one at a time, as the seed does today, 1,000 documents at 1 to 5 minutes each would take about 17 to 83
  hours *(estimate)*, and 100-page documents sit at the slow end.
- Text and fact extraction do not depend on the repository, so they can run in parallel.
- Conflict detection and accept must stay ordered per workspace, because each document is compared with what was
  accepted before it.

**Design changes for scale** (options, not built):
- A queue with workers for extraction, and an ordered queue per workspace for detection and accept.
- Bounded concurrency for LLM calls, within the API's rate limits.
- Cutting candidate noise first, starting with heading dates as periods (see [improvements](#limitations-and-improvements)),
  before widening extraction. The [experiment](#experiment-widened-extraction-reverted) showed the order matters.
- Embeddings as a possible extra candidate source, to be evaluated against the same ground truth before adoption.
- Partitioning `fact` and `fact_term` by workspace. Every lookup already filters on `workspace_id` first.

## Security and privacy

**What exists:**
- **Personal-data masking** runs before the cache and the API: emails, UK phone numbers and NI numbers become
  placeholders, and the real values are put back in the reply.
- **Logging:** no document text, facts, prompts or replies in logs at INFO or above. Audit payloads hold ids, enums
  and counts only.
- **Prompt injection:** chunk and fact text is marked as untrusted data in a delimited block. The model has no
  tools, replies are structured output, and every reply is checked in code.
- **Uploads** are checked by extension and content signature, limited to 50 MB and stored under their SHA-256,
  never the original filename. XLSX zip-bomb limits apply.
- **Secrets** come only from environment variables or the git-ignored `application-local.yaml`.
- **Audit:** the audit log is append-only, and nothing is ever deleted.

**Gaps:**
- Names, addresses and other identifiers are not masked.
- Document content (chunks for extraction, the two facts for judging) is sent to an external LLM API.
- There is no authentication: an analyst only states a name.
- There is no encryption at rest for the database or the stored files.
- The pages have no CSRF protection.

**What a production version would need** (options):
- **Identity:** single sign-on with roles (uploader, reviewer, administrator), and CSRF tokens on the pages.
- **Encryption at rest** for the database and the file store, with keys in a managed key service.
- **LLM data handling:** a contract covering data retention and processing region, or a model endpoint hosted in
  the required region, plus masking of names and addresses (for example with an entity recogniser) for sensitive
  workspaces.
- **Uploads:** malware scanning, and retention and deletion rules for the stored files that respect the audit trail.
- **Secrets** in a secrets manager rather than a local file.

## Evaluation

### Method
`eval/evaluate.py` compares the stored conflicts with a ground truth drafted with AI help and checked by hand, of 53
rows: 30 real contradictions, 6 legitimate updates, 13 "not a conflict" traps and 4 ambiguous.
- **Views:** *surfaced* is what the analyst sees (all but auto-dismissed pairs); *stored* is every pair.
- **Recall** = positive rows found ÷ positive rows (real contradictions and legitimate updates).
- **Precision** = detections matched to a positive row ÷ (those + detections matched to a trap + unmatched
  detections). Detections matched to an ambiguous row are left out.
- **Matching.** A detection matches a row when both facts match its two sides, in either order: same document, and
  the location agrees (`Page 3` with `p3`, `¶167` with `para167`, a sheet row with a cell on it) or the quotes
  overlap by at least three words. A location match without supporting evidence in the quote is listed as
  "location only".

**Weaknesses:**
- The ground truth is not exhaustive, so precision is a lower bound.
- A location-only match can pick the wrong fact in a paragraph or row holding several.
- Rows that need arithmetic or more than two facts (mostly "Inferred") are out of reach of pairwise comparison.
- Category is ignored when matching: a legitimate update found as a contradiction still counts.
- Results depend on the seed order (each cross-document conflict is found from the later document), and the seed
  resolves everything as "both valid".
- Small sample: 36 positive rows, so each row is worth about 3 percentage points and recall should be read as
  approximate (roughly ±16 points); the experiment's +2 rows is within that noise.
- The ground truth was prepared by the same person who built the system, so it may share the system's blind spots.

### Results (2026-12-06, commit aa7634c)

| | Surfaced | Stored |
|---|---|---|
| Recall | 21 / 36 (58.3%) | 22 / 36 (61.1%) |
| Precision | 1.2% | 1.1% |
| Detections | 4,196 | 6,675 |
| Recall: within a document | 3 / 3 | 3 / 3 |
| Recall: across documents | 18 / 33 (54.5%) | 19 / 33 (57.6%) |
| Recall: real contradiction | 17 / 30 (56.7%) | 18 / 30 (60.0%) |
| Recall: legitimate update | 4 / 6 (66.7%) | 4 / 6 (66.7%) |
| Recall: obvious | 8 / 11 (72.7%) | 8 / 11 (72.7%) |
| Recall: subtle | 8 / 18 (44.4%) | 9 / 18 (50.0%) |
| Recall: inferred | 5 / 7 (71.4%) | 5 / 7 (71.4%) |

**Traps** (13 "not a conflict" rows): 5 surfaced (NC02, NC03, NC04, NC05, NC07), 3 auto-dismissed only (NC08, NC09,
NC10) and 5 never stored (NC01, NC06, NC11, NC12, NC13).

### Where the misses were lost
Each of the 15 surfaced misses was traced to the stage where it was lost
([diagnosis](../eval/results/missed-rows-2026-12-06.md)):

| Stage | Rows | Count |
|---|---|---|
| 1 Not extracted | RC03, RC04, RC06, RC19, RC23, RC24, RC28, RC29, LU04 | 9 |
| 2 Not selected as a candidate | RC02, RC10, RC16, RC20, RC25, LU03 | 6 |
| 3 Skipped by a rule | none | 0 |
| 4 Auto-dismissed | none | 0 |

- **Stage 1:** six prose statements were in chunks sent to the LLM but came back with no fact (identifiers, an
  address, a role start date, where data is held, a stated cause, which level is highest). Three were plain-text
  spreadsheet cells, which the spreadsheet extractor never turns into facts.
- **Stage 2** is mostly spreadsheet selection: a spreadsheet fact's terms leave out the column header, and
  spreadsheet facts cannot use the attribute path.
- **The single biggest lever is prose extraction**, followed by the spreadsheet path.

### Experiment: widened extraction (reverted)
The extraction prompt was widened to ask for those six kinds of statement (commit d2e2da4, reverted in 1f7477b;
[report](../eval/results/experiment-widened-extraction-2026-12-06.md)).
- It recovered all six targeted extraction misses, and RC16 as a side effect.
- It lost five rows the baseline caught (RC01, RC11, RC18, RC30, LU02), so within-document recall fell to 2 / 3.
- Surfaced recall rose from 21 / 36 to 23 / 36, but surfaced detections rose 79% (4,196 to 7,496) and precision
  fell from 1.2% to 0.8%.
- The likely cause of the losses, not proven, is that more facts compete for the fixed candidate limits (50-fact
  shortlist, 5 pairs per fact, 300 judged pairs). RC01 looks like judge variance.
- **Conclusion:** reduce candidate noise first, then widen extraction.

### In production
- **Analyst resolutions become live labels.** The share of conflicts resolved as NOT_A_CONFLICT is a false-positive
  signal, by document type and by detection method. KEEP_NEW and KEEP_EXISTING confirm real conflicts.
- **Track per upload:** the judge's confidence distribution, and the rate of unjudged pairs (judge failures and
  pairs over the cap).
- **Re-run the offline evaluation** on every prompt or model change, and compare it with the last committed report
  before release.

## Shortcuts taken
- No login or roles.
- A single workspace in practice: the data model and the API are per workspace, but a migration creates one and the
  pages always use it.
- The seed imports the baseline as BOTH_VALID with the note "Baseline import, not reviewed", so the seeded
  repository was never reviewed by a person.
- Polling instead of push for processing status.
- No crash recovery for documents left in processing.
- Local file storage without encryption at rest.
- Pattern-based personal-data masking only.
- No OCR.
- No testing with self-generated documents: only the 25 samples and the fixtures in the tests.
- Documents in review at the same time are not compared with each other.

Details are in [Known limitations](#known-limitations).

## Limitations and improvements

### Improvements, roughly by impact
1. **Heading dates as periods.** Use a section heading's date as the period of a table repeated at every meeting.
   This would cut most of the board-minutes noise. Trade-off: a value that silently changes between meetings would
   stop reaching the judge.
2. **Widen prose extraction** (identifiers, addresses, role start dates, data locations, rankings, stated causes),
   but only after candidate noise is reduced; see the experiment.
3. **Spreadsheet path:** turn plain-text cells into facts, include the column header in spreadsheet fact terms, and
   let spreadsheet facts use the attribute path. Up to 6 missed rows depend on this.
4. **QUALIFIER should compare normalised dates**, not wording: two wordings of the same date are treated as
   different periods today.
5. **Shortlist ties should not favour older facts** (ties are broken by fact id today).
6. **Deterministic judge batching:** sort pairs by a stable key so a re-seed replays fully from the LLM cache; today
   some judge batches are re-sent.
7. **Complementary qualifiers** ("first 10,000 miles" against "thereafter") are not recognised as distinct.
8. **General synonym matching.** Two facts that describe the same thing in entirely different words ("headcount"
   and "number of employees") are not compared.
9. **"New version of document X":** today a revision is a new document, and its facts replace the old ones only
   through KEEP_NEW, one conflict at a time.
10. **Reset script:** restrict `STORAGE_DIR` to `data/` (today any directory inside the repository except
    `llm-cache/` and `src/` is allowed).
11. **Server-Sent Events** instead of polling for processing status.
12. **Re-check concurrent reviews on accept.** Two documents in review together are not compared with each other,
    and BOTH_VALID or NOT_A_CONFLICT against a fact another document replaced meanwhile is not re-checked. Until
    then, seed one document at a time.
13. **Login and roles**, with CSRF protection on the pages.
14. **Processing time.** On a cold live run a document takes from about 10 seconds to 5 minutes, mostly LLM
    latency. Processing is asynchronous, so the analyst is not blocked. Levers: bounded concurrency for LLM calls,
    fewer judge calls through less noise, and a queue with workers for scale.

Also out of scope for this version: a React front end, embeddings or similarity search, name redaction beyond the
pattern-based masking, and relevance checks of uploads.

### Known limitations
- **Recovery:** a document left in UPLOADED or PROCESSING by a crash or restart is not picked up again.
- **Text:** scanned PDFs fail with "no extractable text" (no OCR). DOCX headers, footers, footnotes, comments and
  text boxes are not extracted. Password-protected Office files are refused at upload. XLSX files are read in
  memory, so very large sheets use a lot of it.
- **Pages:** an upload over 50 MB gets the JSON `413` rather than a page message. There is no CSRF protection.
- **Masking** is pattern-based: names, addresses and other identifiers are sent to the LLM unmasked. Only UK phone
  formats are recognised, and NI numbers only in upper case.
- **Extraction:** a single chunk whose reply alone exceeds `extraction-max-tokens` fails the document, and each
  split costs the truncated call. Structured output depends on model support (`consistency.llm.structured-output`
  can turn it off; replies are always checked in code).
- **Parsing:** durations in days or weeks are not converted to months; partial dates and hedged values ("about
  £12m") are TEXT; "$" is read as US dollars; only £, €, $, GBP, EUR and USD are currencies; rate bases are
  recovered only from "per &lt;word&gt;", not "a day" or "/day".
- **Spreadsheets:** rows are assumed to be line items and columns periods or versions, unless the row labels are
  periods. A title-row currency applies to every plain number on the sheet. Formula results are rounded to 6 decimal
  places. A code-like label may be joined to a less descriptive cell. Cells within one sheet are never compared, and
  there are no arithmetic checks.
- **Comparison:** category is unreliable across documents (display only). Pairs of different value types,
  currencies or rate bases are never compared (no exchange rates), and an amount with no basis matches a rate
  ("£35" against "£35 per day" counts as agreement). Within a document, words repeated across many of its facts are
  ignored, so two facts about the document's main subject with nothing else in common are not compared. Numbers are
  not terms, so "version 4.0 date" and "version 4.1 date" look identical. In a large workspace a pair sharing one
  word can miss the 50-fact shortlist.

## AI usage

**How it was built.** I designed the architecture and made every key decision, using Claude in chat as a design partner 
and reviewer. Claude Code implemented much of the code from plans I wrote and approved. I reviewed every diff, ran the 
app and the tests, and made every commit.

**Guardrails for the agent:**
- No secrets in the repository: the API key and database password come from environment variables or the
  git-ignored `application-local.yaml`.
- SELECT-only access to the database, and no git commands.
- No document text, facts or prompts in logs at INFO or above; audit payloads hold ids, enums and counts only.
- `src/main` never reads `eval/` or the ground truth, and prompts hold no names or values from the sample documents.

**Where AI output was wrong or incomplete, and how it was caught:**
- **The first judge prompt** dismissed a planted contradiction (two different daily caps for the same allowance) at
  confidence 0.85, because the two scope phrasings "may differ". Caught on a live run. Fixed in the prompt (wording
  differences describe the same thing; different caps conflict) and by raising the auto-dismiss threshold from 0.70
  to 0.90.
- **A missed synonym contradiction** ("paid holiday" against "annual leave") was found by manual testing. It was
  traced to three filters, each enough on its own to drop the pair: the synonym (low similarity), a value with
  trailing words (value type) and an effective date against a period (qualifier). Fixed with generic changes,
  including the attribute path, rather than a synonym list.
- **Relaxed rules overshot on spreadsheets**, sending far more cell pairs to the judge. Caught by measuring the
  counts before committing; spreadsheet cells with different column headers stay skipped, and spreadsheet facts are
  kept off the attribute path.
- **A truncated extraction reply** (a batch dense with facts hit the 8,192-token output cap) failed a whole document.
  Fixed by splitting the batch recursively.
- **Widened extraction** looked like a clear win on the six misses it targeted. Measured on the full set, it lost
  five other rows and added 79% more noise, so it was reverted.
- **The ground truth itself** was drafted with AI help, so every row was checked by hand. The miss diagnosis then
  confirmed that each of the 15 misses was a real pipeline loss rather than a labelling error.

**How the product uses an LLM.** Claude Haiku 5.5 extracts facts from prose and judges candidate pairs, both with
structured output, through a response cache and personal-data masking, with no tools. Code decides everything else:
it verifies every quote and number, parses values, chooses candidates, applies the rules, auto-dismisses only
high-confidence NOT_A_CONFLICT verdicts, and enforces that every open conflict is resolved before acceptance. The
analyst makes every final decision.
