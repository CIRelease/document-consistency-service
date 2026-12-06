# Document Consistency Service

A contradiction-aware document repository. When a document (.pdf, .docx, .xlsx) is uploaded, the service extracts
facts with their exact location, checks them within the document and against the repository's current facts, and
asks the user to resolve every conflict before the document is accepted. Older statements are marked SUPERSEDED or
INCORRECT, never deleted.

> Status: documents can be uploaded; in the background their text is extracted into located chunks, then into
> checked, normalised facts (status PENDING), and then checked for conflicts within the document and against the
> repository's current facts. The document then waits in REVIEW_REQUIRED with its conflicts shown side by side.
> On the document's review page (or through the API) the analyst resolves each conflict, then accepts or rejects
> the document. Accepting applies every decision to the repository's facts in one transaction.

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

## Running the demo

The scripts need Python 3.9 or later, standard library only. They talk to the running app through its REST API.

1. **Reset** (stop the app first; the script refuses to run while it is up):
   ```bash
   scripts/reset-demo.sh --yes
   ```
   It drops and recreates the dev schema `consistency` (never `consistency_test`) and deletes the stored files in
   `data/files`. It keeps `llm-cache/`, so replies already paid for are reused. Connection details come from
   `DB_HOST`, `DB_PORT`, `DB_USERNAME` and `DB_PASSWORD`; the password goes to the mysql client through
   `MYSQL_PWD` and is never printed.
2. **Start the app**: `ANTHROPIC_API_KEY=... ./gradlew bootRun`. Alternatively, add
   `--args='--consistency.llm.mode=cache-only'` to replay only what `llm-cache/` already holds; any request not in
   the cache then fails its document.
3. **Seed a baseline**:
   ```bash
   python3 scripts/seed.py --demo
   ```
   This uploads `samples/` in numeric order, except 02, 06, 07, 09, 13 and 20, which are held back. Files go
   strictly one at a time:
   - each upload is polled every 3 s until it needs review (5-minute limit);
   - every open conflict is resolved as **both valid**, with the note "Baseline import, not reviewed", which keeps
     both facts CURRENT and decides nothing;
   - the document is then accepted.

   The script prints one line per file (facts, open and auto-dismissed conflicts, seconds) and never prints
   document text. It stops with a non-zero exit code at the first failure. A 409 on upload means the workspace was
   not reset.
4. **Upload a held-back file** on the Documents page, for example `06_HR_Memo_Annual_Leave_Mar2026.pdf`, a memo
   changing a policy the handbook states. Its review page shows the conflicts against the seeded repository.

Options: `--base-url` (default `http://localhost:8080`), `--samples` (default `samples`), `--workspace`
(default 1). Use `--all` instead of `--demo` to upload every file. The analyst header is always `seed`.

## Evaluation

`eval/evaluate.py` measures detection against a ground truth of known conflicts. Nothing under `src/main` reads
`eval/`.

1. Put the ground truth at `eval/ground_truth.csv`. It is gitignored: it quotes the sample documents, which are not
   in the repository either. Its columns are `id, category, difficulty, attribute, doc_a, location_a, quote_a,
   doc_b, location_b, quote_b, reasoning, notes`.
2. Reset, start the app, then run `python3 scripts/seed.py --all`.
3. Run `python3 eval/evaluate.py`. It writes `eval/results/evaluation-<date>.md` and prints the headline numbers.
   Commit these dated reports; they hold only names, locations, ids and counts.

**The report** starts with the run configuration: date, base URL, models, effort, min-similarity, auto-dismiss
threshold, pairs kept per fact, and the commit (from `git rev-parse`). The configuration is read from
`application.yaml`, so run-time overrides are not shown. The report then gives:
- precision and recall, overall and by scope, category and difficulty;
- the outcome of each "Not a conflict" row (surfaced, auto-dismissed only, or never stored);
- the system's labels against the ground-truth categories;
- every missed row, every unmatched detection and every location-only match, by document names and locations
  only. There are no quotes, values or rationales in the report.

**Two views:**
- **surfaced:** what the analyst sees, everything but auto-dismissed pairs;
- **stored:** every stored pair.

**Positive rows** are "Real contradiction" and "Legitimate update", since the analyst must see both.
- Recall = positive rows found ÷ positive rows.
- Precision = detections matched to a positive row ÷ (those + detections matched to a "Not a conflict" row +
  unmatched detections). Detections matched to an "Ambiguous" row are left out.

**Matching.** A detected conflict matches a ground-truth row when both of its facts match the row's two sides, in
either order. A side matches when the document is the same and either:
- the **location agrees**: `Page 3` with `p3` (or `p2; p3`, `p3 cl 12.9`), `¶167` with `para167`,
  `Table 5 · row 2` with `table5 r2` (or a row range), or a spreadsheet row `Sheet!A4:L4` with a cell on that row
  such as `Sheet!G4`. The app's paragraph and table numbering is the same as the ground truth's. Or:
- the **quotes overlap**: one contains the other after folding case and punctuation, with at least three words.

A location match counts as **strong** if every number in the ground-truth quote appears in the detected fact (or,
for a quote without numbers, at least half its words do), and as **location only** otherwise. Each detection goes
to its best row: the most strong sides, then the earliest row.

**Weaknesses** (repeated at the top of every report):
- The ground truth is not exhaustive, so precision is a lower bound. Review the unmatched list by hand.
- A location-only match can pick the wrong fact in a paragraph or spreadsheet row holding several facts; these are
  listed separately.
- Rows that need arithmetic or more than two facts (mostly "Inferred") are out of reach of pairwise comparison.
- Category is ignored when matching. A legitimate update found as a contradiction still counts as found; the label
  table shows the difference.
- Results depend on the seed order: each cross-document conflict is found from the later document of its pair.

**Expected cost of a full live run** (`--all` with an empty cache), at the Claude Haiku 5.5 list prices in
`application.yaml` ($0.10 input / $0.50 output per million tokens, for prompts under 100K tokens):
- **Fact extraction:** about 99 batches, 336,000 input and 101,000 output tokens, so about **$0.08**. This is the
  estimate from `LlmCostEstimateTest`, in `build/llm-estimate.txt`.
- **Judging:** about 610 input and 85 output tokens per pair, measured on a live 9-pair batch. That is about $0.10
  per 1,000 judged pairs. The cap of 300 judged pairs per document bounds it at about $0.8 for all 25 documents (7,500 pairs).
- **Total:** typically around $0.2, and under $1 in the worst case. A warm `llm-cache/` makes re-runs free, because
  the prompts carry no database ids.

Tests for both scripts (no network): `python3 -m unittest discover -s scripts` and
`python3 -m unittest discover -s eval`.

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
| `GET  /api/v1/documents/{documentId}/facts`              | Extracted facts with location, quote and value     |
| `GET  /api/v1/documents/{documentId}/conflicts`          | Conflicts, both facts side by side, open first     |
| `POST /api/v1/conflicts/{conflictId}/resolution`         | Resolve a conflict `{resolution, factId?, note?}`   |
| `POST /api/v1/documents/{documentId}/accept`             | Accept a document in review                        |
| `POST /api/v1/documents/{documentId}/reject`             | Reject a document in review `{reason}`             |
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
A document's chunks can be seen on its page ("Show extracted text", loaded when opened) or through the API.

`./gradlew test --tests '*SamplesExtractionTest'` runs every extractor over a local `samples/` folder (git-ignored)
and writes a report to `build/samples-report.txt`; it is skipped when the folder is absent.

## LLM client

All LLM calls go through one `LlmClient`, built as a chain: **personal-data masking → response cache → Claude API**.

- **Masking.** Emails, UK phone numbers and UK National Insurance numbers are replaced with placeholders such as
  `[EMAIL_1]` before the cache or the API sees them, and the real values are put back in the reply. Only the
  number of masked values is logged.
- **Cache.** Each reply is stored as one JSON file in `consistency.llm.cache-directory` (default `./llm-cache`,
  git-ignored). The key is the SHA-256 of the model, prompt version, effort, max tokens, system prompt and user
  prompt, so changing any of them never reuses an old answer. Files hold placeholders, never raw personal data, and
  no prompts.
- **API.** Official Anthropic Java SDK, no tools, with a timeout and the SDK's own retries for 408, 409, 429 and 5xx
  errors. Temperature is not sent: the API version used by the SDK rejects sampling parameters, and
  `claude-haiku-5-5` accepts only the default anyway. Each request sends an explicit `effort` (default `low`, since
  thinking tokens are billed as output).

`consistency.llm.mode` chooses what happens:

| Mode         | Behaviour                                                           |
|--------------|---------------------------------------------------------------------|
| `live`       | Answer from the cache, call the API on a miss                       |
| `cache-only` | Answer from the cache only; a miss is an error (offline demos)      |
| `disabled`   | No LLM calls at all                                                 |
| (not set)    | `live` when `ANTHROPIC_API_KEY` is set, otherwise `disabled`        |

Before anything is sent, spreadsheet chunks are left out (code extracts their facts), and repeated boilerplate is
removed from the text sent (the stored chunks are unchanged): a sentence with no digits that repeats within the same
document is sent once, at its first occurrence, so a fact stated without digits is still extracted. Sentences with
digits are always sent. The remaining chunks are sent in batches of up to
`consistency.llm.batch-max-chars` characters. Each chunk is tagged with its position in the batch and its location
label, e.g. `<chunk id="2" location="Fees › Annual fee · ¶12">`, and code maps the position back to the chunk.
Database ids are never sent, so the same content always gives the same prompt, and the response cache still
answers after a database reset or a re-upload.

`./gradlew test --tests '*LlmCostEstimateTest'` estimates tokens and cost for the local `samples/` folder, with and
without boilerplate removal, using the prices in `consistency.llm.pricing`, and writes `build/llm-estimate.txt`.

A live smoke test (two tiny calls, a fraction of a cent) runs only when asked. Its second call checks that the
model accepts structured output:
`LLM_LIVE_TEST=true ANTHROPIC_API_KEY=... ./gradlew test --tests '*AnthropicLlmClientLiveTest'`.

## Fact extraction

After text extraction, the same background flow turns the chunks into facts. **The AI gathers evidence and code
decides:** the LLM proposes facts with a verbatim quote, and code checks them, parses the values and stores them.

- **Prose (LLM).** Each batch is sent with a generic system prompt (`src/main/resources/prompts/fact-extraction-system.txt`,
  version `fact-extraction-v3`). Chunk text is marked as untrusted data, and the model has no tools.
  - The model is asked for statements of what is officially true: figures, dates, contract terms, policy rules,
    roles, headcount and thresholds. It skips illustrative examples and routine operational metrics.
  - It is also asked for standalone statements, stored as TEXT (a single complete date stays DATE):
    - identifiers and reference numbers of organisations, contracts, policies or systems;
    - business addresses;
    - when a role, contract or arrangement starts or ends;
    - where data is stored, processed or copied to;
    - which item ranks highest or lowest;
    - a stated cause of an event.
  - Personal data about individuals (home or personal addresses, personal identification numbers) is excluded.
    Personal-data masking still runs before every call.
  - Any change to the prompt or its version changes the response-cache key, so cached replies to an earlier
    prompt are never reused.
  - Each fact has `chunkId`, `category`, `entity`, `attribute`, `qualifier`, `valueText`, `valueType` and `quote`.
  - The entity is the specific thing the fact is about (an allowance, a contract, a role), never the
    organisation's or the document's own name.
  - The qualifier is only a period, an as-at date or a condition ("FY2025", "after probation").
  - The value text keeps its units, rate basis and bound as written ("up to £40 per day").
  - The reply is requested as structured output: a JSON schema built from the Java enums
    (`consistency.llm.structured-output`).
- **Checks in code.** A fact is kept only if:
  - its chunk id belongs to the batch,
  - its quote occurs in that chunk's stored text (whitespace, quote characters and dashes are folded), and
  - every number in its value also occurs in the quote.

  The stored quote is the chunk's own text span, never the model's copy. Facts that fail a check are dropped,
  and the counts are logged at DEBUG.
- **Values.** Parsed by code with BigDecimal: amounts with currency (£ € $, k, m, bn, "million", pence),
  percentages, numbers, ISO dates and durations.
  - Money rates keep their basis in the unit: "£35 per day" is 35 GBP/day, "45p per mile" is 0.45 GBP/mile.
  - A basis written outside the value is recovered. If an amount has no basis and its qualifier is exactly
    "per &lt;word&gt;", the qualifier becomes the basis and is then left empty. Otherwise, "per &lt;word&gt;" right
    after the value in the quote is used. So "£35" with the qualifier "per day", or quoted as "up to £35 per day",
    is stored as 35 GBP/day.
  - Bounds in front of a value ("up to", "within", "at least") are ignored when parsing but kept in the value
    text. Durations get `duration_months` only when the conversion is exact (months,
  quarters, years, "annually"). "30 days" stays 30 DAYS. Anything that doesn't parse cleanly (ranges, surrounding
  words, a month without a day) is kept as TEXT.
- **Spreadsheets (code, no LLM).** Below the header row, each number or date cell becomes a fact:
  - entity = sheet name, attribute = the row's first text cell, qualifier = column header;
  - a currency token such as "(£m)" or "€k" sets the currency and is applied as an exact scale. Precedence: a
    token in the column header beats one in the row label, which beats one in a title row above the header
    ("Profit and loss (£000)"). Percentages and dates never take a currency;
  - value cells are numbers, dates, and text cells that parse cleanly as money with a currency, a percentage or a
    full date ("≤ £500,000", "12.5%", "31 March 2026"). Plain words are ignored;
  - the row label is the leftmost text column whose values are unique within the sheet. If none is unique, it is
    the first two label cells together, plus the row reference if that is still not unique;
  - a column of month dates (or of dates as the leftmost label) is a label column, shown like "Apr-25" and treated
    as periods;
  - when most row labels are periods (Apr-25, FY2026, Q1 2026, 2025-26) and most column headers are not, the
    roles swap: attribute = column header, qualifier = period. When a label combines a subject and a month, the
    attribute is the subject plus the column header ("Wakefield Electricity (kWh)"), and the qualifier is the month;
  - a code-like row label (no spaces, contains a digit, e.g. CX-26-001) is joined to the row's next text cell,
    e.g. "CX-26-001 Five-axis machining centre";
  - two facts of a sheet never share attribute + qualifier. A header keeps its currency token if dropping it would
    make two headers equal ("List price (GBP)" and "List price (EUR)"). Any remaining clash gets the cell reference;
  - the header row is the first row whose leftmost block of adjacent cells is at least two text cells, so a side
    note after a blank column ("GBP→EUR rate | 1.17") doesn't hide it;
  - "%" cells are stored in percentage points.

  `./gradlew test --tests '*SpreadsheetFactsReportTest'` runs this over every `.xlsx` in `samples/` and writes
  `build/spreadsheet-facts-report.txt`.
- **Unreadable replies.** A reply that isn't JSON with a `facts` array is evicted from the response cache, so a
  retry can't return the same bad answer, and asked for once more. If it is still unreadable, the document goes
  to FAILED.
- **Truncated replies.** A reply cut off at `extraction-max-tokens` (a batch dense with facts) is not used: the
  batch is split into two halves, each tagged from 1 again, and each half is sent instead, recursively down to a
  single chunk. Truncated replies are never cached, and the halves' prompts are deterministic, so a re-run is
  answered from the cache. The INFO line and the FACTS_EXTRACTED audit payload count the splits.
- **Failures.** An unavailable LLM (disabled, or a cache miss in cache-only mode), a failed call, or a single
  chunk whose reply is still truncated sends the document to FAILED, with the reason shown on its page. A
  spreadsheet-only document needs no LLM.

All of a document's facts are stored together, with status PENDING. The audit log records FACTS_EXTRACTED or
FACT_EXTRACTION_FAILED, with counts only. Facts are listed on the document page ("Show extracted facts", loaded
when opened, spreadsheet facts grouped by sheet) and at `GET /api/v1/documents/{id}/facts`.

`consistency.llm.extraction-max-tokens` (default 8192) caps each batch's reply, thinking included:

- A 12,000-character batch is about 3,000 tokens.
- At most about 5,000 tokens of facts JSON, plus about 1,500 tokens of low-effort thinking, is about 6,500 tokens.
- 8192 leaves about 25% headroom.

The request timeout is 120s, because a full reply can take close to a minute to generate.

## Conflict detection

After fact extraction, the same background flow looks for facts that may disagree. **Code finds and filters the
candidates, the LLM judges the pairs code cannot settle, and the analyst makes every final decision.** Each new
fact is compared with:

- the workspace's CURRENT facts from other documents (CROSS_DOCUMENT), and
- the other facts of the same document (WITHIN_DOCUMENT).

The document then moves from PROCESSING to REVIEW_REQUIRED, even with no conflicts, because the analyst still
accepts it.

### Candidates (code)

Related facts often have different attribute keys. For example, "Business travel meal allowance | daily maximum"
and "Meal allowance (more than 5 hours away) | rate" contradict each other with nothing in common but
"meal allowance". So candidates are found by **shared content words**, not by equal keys.

- **Terms.** When facts are stored, the content words of each fact's entity and attribute are written to
  `fact_term`:
  - text folded like the attribute key;
  - generic English function words, numbers and single letters dropped;
  - simple plurals folded (hours → hour, policies → policy).

  Category is not used: it is the least reliable field, so it is for display only.
- **Score.** The Dice coefficient of the two term sets (twice the shared terms over the total). Pairs need
  **≥ 0.30**. The meal allowance pair above scores 4/11 = 0.36.
- **Attribute path (cross-document prose facts).** A pair below 0.30 is still a candidate when the two attributes
  share an informative term. The attribute says what is stated, while the entity is often worded differently across
  documents: "paid holiday | full-time entitlement" and "standard annual leave | annual leave entitlement" share
  only "entitlement" (Dice 2/9 = 0.22). Such pairs rank below the others, so they only fill free slots. Not used
  within a document or for spreadsheet cells, whose "attribute" is a row label (often a name, such as a
  supplier's), where a shared word says little.
- **Common terms are ignored.** A term found in more than 5% of the comparison pool **and** in at least 50 facts is
  not evidence that two facts are about the same thing (sheet names, the organisation's own name). Without this,
  "Debtors | Acme Ltd" and "Debtors | Beta Ltd" would look alike. The floor of 50 keeps small workspaces from losing
  ordinary words.
- **Within a document, its own common terms are ignored too.** For within-document pairs, a term found in more
  than 10% of the document's facts **and** in at least 5 of them is also ignored. This covers the document's
  subject or the organisation's name given as the entity of many facts. Without it, "Employee Handbook | owner"
  and "Employee Handbook | review date" pair up, as does every other such fact. On one live handbook run (54 facts)
  this cut the judged pairs from 54 to 21, and the planted meal allowance contradiction was kept. Cross-document
  pairs are scored with the workspace cutoff only.
- **Bounded lookup.** Candidates come from SQL, never from loading every fact.
  - For each distinct set of terms (a spreadsheet row across twelve months has one), a single query returns the
    50 pool facts that share the most terms with it.
  - `fact_term` has primary key `(fact_id, term)`, which also loads a fact's terms. It also has
    `ix_fact_term_lookup (workspace_id, term, fact_id)`, so the lookup and its `GROUP BY fact_id` are read from the
    index alone.
  - With common terms removed, every term's posting list is short.
- **Top 5 per fact**, kept after the rules below, so pairs the rules would skip anyway can't fill the slots.

### Rules (code, before any LLM call)

A pair is skipped, with the reason counted in the audit log, when:

| Rule          | Example                                                                                   |
|---------------|-------------------------------------------------------------------------------------------|
| Same sheet    | Two cells of one spreadsheet sheet: the extractor never gives two cells the same attribute and qualifier |
| Same sentence | Both quotes are the same sentence once case, whitespace and punctuation are ignored: a sentence repeated in another document, or two facts taken from one sentence, cannot contradict each other |
| Value type    | Both values were parsed, into different types: MONEY against PERCENT. A TEXT value (one that did not parse, such as "£30 to £35" or "27 days plus bank holidays") goes to the judge |
| Qualifier     | Both name a dated period or as-at date, and they differ: FY2025 against FY2026, Sep-25 against "as at 31 Dec 2025". A qualifier without a date ("first 10,000 miles", "each holiday year") or one saying when a value takes effect ("from 1 April 2026") goes to the judge. Two spreadsheet cells with different column headers are always skipped, since the header is part of what each cell is |
| Currency      | £100 against €117                                                                         |
| Rate basis    | Both are rates with different bases: £35 per day against £120 per night. An amount with no basis is still compared, like an amount with no currency |
| Same value    | £12.1m against £12.10m: they agree                                                        |

"Same value" also requires the **same bound**. "Up to £1m" and "above £1m" have the same number but opposite
meanings, so they go to the judge. Bounds ("up to", "within", "at least", "above", "below", "exceeding", ≤, >, …)
are read from the value as written. Everything else goes to the judge.

`DETECTION_REPORT=1 ./gradlew test --tests '*DetectionCountsReportTest'` measures candidates, rule skips and judged
pairs over the local `samples/` folder. It uploads each document in filename order and accepts it, so each is
compared with the earlier ones. Fact extraction replies are replayed from `llm-cache/` with no API call, and the
judge is scripted. A document with no cached replies has only its spreadsheet facts. It writes
`build/detection-counts-report.txt`, and is skipped without the variable or either folder.

### Judge (LLM)

- **Batches.** Pairs are sent in batches of 10 with a generic prompt (`src/main/resources/prompts/conflict-judge-system.txt`,
  version `conflict-judge-v2`), through the same masking → cache → API chain, as structured output.
- **How it is told to judge.**
  - NOT_A_CONFLICT only when the facts clearly concern different things. If it is unsure whether they are about
    the same thing, it answers AMBIGUOUS, so a person reviews the pair.
  - Scope wording that differs only in phrasing describes the same thing.
  - Different caps or rates for the same item conflict, even if one is worded "up to".
  - A figure in body text that differs from the figure for the same item in a summary table or appendix of the
    same document is a contradiction.
- **What it sees.** For each pair, both facts:
  - document filename, location, entity, attribute and qualifier;
  - value as written, type and normalised value (bounds shown as ≤ / ≥);
  - quote.

  Pairs are numbered within the batch; database ids are never sent. Fact text is marked as untrusted data, and the
  model has no tools.
- **What it returns.** For each pair: a category (CONTRADICTION, LEGITIMATE_UPDATE, NOT_A_CONFLICT or AMBIGUOUS),
  a confidence and a one-sentence rationale. It is told never to calculate differences or write numbers that are
  not in the facts.
- **Checks in code.** A verdict is kept only if:
  - its pair id belongs to the batch and is not repeated;
  - its category is known;
  - its confidence is between 0 and 1;
  - every number in its rationale is a whole number found in the two facts, so a rationale cannot introduce a new
    fact or a calculation.
- **Failures never fail the document.**
  - An unreadable reply is evicted from the cache and asked for once more.
  - A missing or invalid verdict, a reply that stays unreadable, a failed call or an unavailable LLM leaves those
    pairs **AMBIGUOUS** for a person.
  - After a failed call no more calls are made for that document.
  - At most 300 pairs per document are judged (highest similarity first); any beyond that are stored as AMBIGUOUS too.

### Stored conflicts

Every pair that reaches the judge is stored in `conflict`. Each row holds:
- both facts and the scope;
- the proposed category, confidence and rationale;
- the similarity, how the category was reached, the prompt version and the model;
- a status, and columns for the analyst's decision.

A unique key on the pair (in either order) prevents duplicates.

- **NOT_A_CONFLICT with confidence ≥ 0.90** is AUTO_DISMISSED: visible (collapsed on the page), re-openable, and not
  blocking acceptance. Everything else is OPEN.
- **Confidence is the model's own estimate, not a calibrated probability.** The 0.90 threshold
  (`consistency.detection.auto-dismiss-min-confidence`) is a configurable starting point, not a measured error rate.
  It was raised from 0.70 after a live run. In that run the judge dismissed a planted contradiction (two different
  daily caps for the same allowance) at 0.85, because the two scope phrasings "may differ". A wrong dismissal hides
  a contradiction, while a wrong OPEN only costs the analyst a click, so the threshold leans towards OPEN.

The audit log records CONFLICTS_DETECTED with counts only:
- candidates;
- skipped by rule, by reason;
- judged, judge failures and not judged;
- open, dismissed, cross-document and within-document;
- tokens and cache hits.

An unexpected error (for example a database failure) records CONFLICT_DETECTION_FAILED. The document goes to FAILED,
and its pending facts become DISCARDED.

All settings are under `consistency.detection` in `application.yaml`.

## Review: resolving conflicts and deciding documents

**AI gathers evidence, code decides, the analyst makes every final decision.** Stored files are never edited:
decisions change the status of facts, conflicts and documents only, and nothing is deleted. A document made out
of date by a later decision is flagged on its page ("2 facts superseded by <document>. This document is out of
date."), never changed.

### The review page
Open a document from the Documents list (its "Open conflicts" column counts what is left to decide). The page
shows only what the decision needs, depending on the status:

| Status            | What the page shows |
|-------------------|---------------------|
| UPLOADED, PROCESSING | A status line. The page checks the status every 3 seconds and reloads when the document is ready. Processing rows on the Documents list are refreshed the same way. |
| REVIEW_REQUIRED   | A decision bar: **Accept**, disabled while conflicts are open (with the reason beneath it: "3 conflicts still open (1 not assessed by the judge)"), and **Reject…**, which asks for a reason. Below it, the conflicts: "Against the repository" first, then "Within this document". Each open card shows the category, confidence, rationale and both facts (value, normalised value, entity · attribute · qualifier, quote and location; for the repository side, the accepted document with a link and its accepted date), with buttons and an optional note. A resolved card collapses to one line (decision, who, when) with a **Change** link. |
| ACCEPTED, REJECTED | Who decided and when, the reject reason, and every resolution as a one-line row. |
| FAILED            | The failure reason. |

Three collapsed rows at the bottom load their content only when opened: the pairs dismissed automatically (still
open to a decision while in review), the extracted facts (spreadsheet facts grouped by sheet) and the extracted
text. They are server-rendered fragments from `/documents/{id}/dismissed`, `/facts` and `/chunks`. The page never
calls the JSON API. Forms use POST-redirect-GET. The only JavaScript is the status polling and the loading of
the collapsed rows.

### Resolving a conflict
Allowed only while the document is REVIEW_REQUIRED. A conflict can be resolved again (the latest decision counts),
and each change is audited as CONFLICT_RESOLVED. Resolving changes no fact; the effects apply on accept.

| Resolution     | Scope           | On accept: this document's fact | On accept: the other fact |
|----------------|-----------------|---------------------------------|---------------------------|
| KEEP_NEW       | repository      | CURRENT                         | CURRENT → SUPERSEDED, linked to the fact that replaced it |
| KEEP_EXISTING  | repository      | INCORRECT                       | unchanged                 |
| KEEP_THIS      | within document | the kept fact CURRENT           | the other fact INCORRECT  |
| BOTH_VALID     | either          | CURRENT                         | unchanged (CURRENT)       |
| NOT_A_CONFLICT | either          | CURRENT                         | unchanged (CURRENT)       |

- KEEP_THIS needs the `factId` of the fact to keep.
- A note of up to 500 characters is optional.
- Pairs dismissed automatically can be resolved too, which re-opens them.

### Accepting a document (one transaction: all or nothing)
1. Every conflict must be decided. A conflict still OPEN blocks the accept (409), including pairs the judge never
   assessed: those are counted separately in the message ("2 conflicts are still open (1 not assessed by the
   judge)"). Letting them through would let the repository contradict itself whenever the LLM is unavailable.
2. The resolutions must agree. A fact that one resolution keeps and another rejects blocks the accept (409),
   naming the conflicts.
3. **Concurrency guard:** each fact to be superseded is locked and must still be CURRENT. If another document
   changed it after this review started, the accept fails (409) and nothing changes. Locks are taken in
   ascending id order, so two concurrent accepts cannot deadlock.
4. The document's facts become CURRENT, or INCORRECT where a resolution rejected them. Replaced repository facts
   become SUPERSEDED. If two of the new facts replace the same fact, it links to the one with the lower id.
5. The document becomes ACCEPTED with who and when, and DOCUMENT_ACCEPTED is audited with counts.

### Rejecting a document
Needs a reason (1–500 characters, stored on the document and not in the audit log). The document's facts become
DISCARDED and its open conflicts CLOSED. Repository facts are untouched. DOCUMENT_REJECTED is audited with counts.
A rejected file can be uploaded again.

### Fact statuses
| Status     | Meaning |
|------------|---------|
| PENDING    | extracted from a document still in review |
| CURRENT    | part of the repository's knowledge (from an accepted document); the only status compared with new uploads |
| SUPERSEDED | replaced by a newer fact (KEEP_NEW); links to its replacement |
| INCORRECT  | rejected by a resolution when its document was accepted |
| DISCARDED  | from a rejected or failed document; kept for audit |

## Known limitations

- A document left in UPLOADED or PROCESSING by a crash or restart is not picked up again (no recovery job yet).
- Scanned PDFs fail with "no extractable text" (no OCR).
- DOCX headers, footers, footnotes, comments and text boxes are not extracted.
- XLSX files are read with POI's in-memory model; zip-bomb limits apply, but very large sheets use a lot of memory.
- Password-protected Office files are refused at upload (they are not ZIP containers, so the content check fails).
- A page upload larger than 50 MB gets the JSON `413` ProblemDetail rather than a message on the page,
  because the size limit is enforced before the page controller runs.
- The pages have no CSRF protection, because there is no login yet.
- Personal-data masking is pattern-based: names, addresses and other identifiers are sent to the LLM unmasked.
  Only UK phone formats are recognised, and NI numbers only in upper case.
- A single chunk whose reply alone exceeds `extraction-max-tokens` fails the document. Splitting a batch costs
  the truncated call (up to the full output cap) plus the calls for its halves.
- Durations in days or weeks are not converted to months; partial dates ("March 2026") and hedged values
  ("about £12m") are stored as TEXT. "$" is read as US dollars. Only £, €, $, GBP, EUR and USD are recognised as
  currencies.
- Category is unreliable across documents: LLM labels vary, and spreadsheet facts are only FINANCIAL, DATE_DEADLINE
  or OTHER (from the cell format). So candidate lookup ignores it, and it is for display and a soft signal only.
- Spreadsheet facts assume rows are line items and columns are periods or versions, unless the row labels are
  periods. A title-row currency applies to every plain number on the sheet, including counts such as headcount
  if they share it. A date column counts as a period label only if it holds first-of-month dates or is the leftmost
  label column. Text cells are read only as money, percentages or dates (not durations or bare numbers).
- Formula results are rounded half-up to 6 decimal places (a ratio cached as 0.586776859504132 is stored as
  0.586777), because their display is already rounded. Typed values are never rounded: one with more than 6
  decimal places, or too large for `DECIMAL(20,6)`, is skipped.
- With a code-like label, the "next text cell" may not be the most descriptive one (e.g. a certificate number
  joined to the certifying body rather than the standard).
- Structured output depends on model support. If the API rejects the schema, set
  `consistency.llm.structured-output=false`; replies are always checked in code anyway.
- **Documents under review at the same time are not compared with each other.** Only CURRENT facts are in the
  pool, so two documents in REVIEW_REQUIRED together can both be accepted without being checked against each other.
  Re-checking on accept is a next step. Until then, **seed the workspace one document at a time**, accepting each
  before uploading the next. Concurrent reviews are guarded only at accept, and only for facts a KEEP_NEW
  resolution supersedes. BOTH_VALID or NOT_A_CONFLICT against a fact that another document replaced meanwhile is
  not re-checked.
- **No "new version of document X".** A revised document is uploaded as a new document. Its facts replace the old
  ones only through KEEP_NEW resolutions, one conflict at a time, and the old document is then flagged as out of
  date. Declaring an upload to be the replacement of an earlier document, and carrying over everything it does not
  restate, is future work.
- The pages have no live updates while a document is in review. If another analyst changes it meanwhile, the next
  action reports the change and the page shows the current state again.
- **Cells within the same sheet are not compared with each other.** There are no arithmetic checks (a total that
  does not add up) and no consistency checks between rows of one sheet. Different sheets of a workbook are compared.
- **Some pairs are not compared at all:** two parsed values of different types (money against a percentage),
  different currencies (no exchange rates) and different rate bases (per day against per night). An amount whose
  basis is not stated is compared with a rate, so "£35" against "£35 per day" counts as agreement. Two facts quoting
  the same sentence are never compared; the check is exact after folding case, whitespace and punctuation, so two
  facts from overlapping parts of one sentence still go to the judge.
- **Synonyms are still not matched in general.** Candidate lookup relies on shared words. The attribute path covers
  the common case of a synonym in the entity with a shared word in the attribute ("paid holiday | full-time
  entitlement" and "annual leave | entitlement"). Two facts that describe the same thing in entirely different
  words ("headcount" and "number of employees") are still not compared. In a large workspace a pair sharing only
  one word can also miss the 50-fact shortlist.
- Treating TEXT values and undated qualifiers as comparable sends more pairs to the judge. On the sample documents
  available offline this raised the judged pairs from 34 to 49, mostly within the handbook. The judge decides those
  pairs.
- Within a document, words repeated across many of its facts are ignored. Two facts about a subject the document
  covers at length, with nothing else in common, are therefore not compared. For example, if "annual leave" is the
  entity of many facts, "annual leave | entitlement" and "annual leave | days per year" are not compared. Pairs that
  share a distinguishing word are still found.
- Numbers are not terms, so facts that differ only by a number in their attribute ("version 4.0 date" and
  "version 4.1 date") look identical and go to the judge.
- Rate bases are recovered only from "per &lt;word&gt;", not from forms such as "a day", "/day" or "daily".
- Documents processed before conflict detection existed have no fact terms, and documents left in PROCESSING are
  not picked up again. Recreate the development schema after upgrading.

## Next steps (out of scope for the first version)

Login and roles, a React front end, an async queue (e.g. Kafka), embeddings / similarity search, redaction of
names (beyond the pattern-based masking of emails, phone numbers and NI numbers), relevance checks of uploads,
re-checking concurrent uploads on accept, and uploading a document as a new version of an earlier one.
