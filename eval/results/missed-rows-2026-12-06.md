# Missed positive rows: where each was lost (2026-12-06)

The 15 missed positive rows of the surfaced view in `evaluation-2026-12-06.md`. Run: `--all` seed at commit
aa7634c, default settings (min similarity 0.30, shortlist 50 facts per term set, 5 pairs kept per fact,
auto-dismiss at 0.90).

Method: SELECT-only queries on the dev database. Candidate selection was replayed for each pair as it ran: the pool
is the facts of the documents seeded before (seed order is numeric) plus the document's own facts, with common terms
worked out over that pool. Document names and locations only: no quotes or values.

Stages:
1. **Not extracted**: no fact in the side's document at that location whose value says what the row's quote says.
2. **Not selected**: both facts extracted, but the pair was never shortlisted, scored below 0.30 with no shared
   attribute term, or was crowded out by the 5-pairs-per-fact limit.
3. **Skipped by a rule.**
4. **Judged and auto-dismissed.**

| Row | Difficulty | Stage | Reason |
|---|---|---|---|
| RC02 | Subtle | 2 | Both extracted (08 @ Table 2 · row 3; 07 @ Headcount summary!A3:D3). Similarity 0.33, but the 07 fact ranked 88th by shared terms (one shared term, ties broken by fact id), outside the 50-fact shortlist. If it had been shortlisted, QUALIFIER would have skipped it: both qualifiers give the same date, worded differently. |
| RC03 | Subtle | 1 | 07 @ Leadership!B7 not extracted. The Leadership sheet holds only plain-text cells, which the spreadsheet extractor ignores (0 facts from its 20 rows). The 01 side was extracted (Page 3, Page 26). |
| RC04 | Obvious | 1 | 02 @ Page 2 not extracted: the statement is in a chunk sent to the LLM, which returned other facts from that page but not this one. The 01 side was extracted (Page 5, Page 26). |
| RC06 | Inferred | 1 | 11 @ ¶13 not extracted: the chunk was sent and returned no facts at all. The 10 side was extracted (Page 3). |
| RC10 | Subtle | 2 | Both extracted (15 @ Approved suppliers!A4:L4; 14 @ Page 7). Similarity 0.00: a spreadsheet fact's terms are its sheet name and row label, and the column header that says what the value is isn't included. Spreadsheet facts are also excluded from the attribute-term path. |
| RC16 | Obvious | 2 | Both extracted (13 @ ¶4; 12 @ Page 2). Similarity 0.22 (one shared term), and the 12 fact ranked 123rd, outside the shortlist. The two attributes share no informative term. |
| RC19 | Subtle | 1 | Neither side extracted: both are narrative statements (01 @ Page 23; 12 @ Page 2). Their chunks were sent and gave other facts, but not these. |
| RC20 | Inferred | 2 | 23 @ Certifications!G11, a plain-text status cell, was not extracted, but the same row's expiry-date fact implies the same thing. Paired with the 01 @ Page 21 fact it scored 0.29 (one shared term), just under 0.30. It was shortlisted (rank 5), but spreadsheet facts are excluded from the attribute-term path. |
| RC23 | Subtle | 1 | Neither side extracted: the statement is an address (16 @ Page 2; 01 @ Page 1). Both chunks were sent. |
| RC24 | Subtle | 1 | Neither side extracted: the statement is an identifier (18 @ Page 1; 01 @ Page 1). Both chunks were sent. |
| RC25 | Subtle | 2 | The 14 @ Page 3 fact and a related 11 @ ¶61 fact (the split between suppliers, rather than the sentence naming them) were both extracted. The pair was shortlisted (rank 33) and passed the attribute-term path (similarity 0.17), with no rule against it, but it ranked 6th of the fact's 8 survivors and was crowded out by the 5-per-fact limit. |
| RC28 | Subtle | 1 | The 09 @ ¶15 statement was not extracted. A different fact from the same paragraph was paired with the 10 @ Page 3 fact; the judge auto-dismissed that pair as not a conflict at confidence 0.90, which is correct for those two facts. The evaluation counts it as found in the stored view. |
| RC29 | Obvious | 1 | 07 @ Leadership!C10 not extracted (plain-text sheet, as for RC03). The 09 side was extracted (¶9). |
| LU03 | Subtle | 2 | Both extracted (03 @ ¶167; 19 @ Delegation of Authority rows 5–19, where the person is named in the column header). Similarity 0.00: the header is not in a spreadsheet fact's terms, and spreadsheet facts are excluded from the attribute-term path. |
| LU04 | Subtle | 1 | 17 @ Notes!A4 not extracted: the Notes sheet is plain text (0 facts from 6 rows). The 04 side was extracted (¶74). |

## Summary

| Stage | Rows | Count |
|---|---|---|
| 1 Not extracted | RC03, RC04, RC06, RC19, RC23, RC24, RC28, RC29, LU04 | 9 |
| 2 Not selected | RC02, RC10, RC16, RC20, RC25, LU03 | 6 |
| 3 Skipped by a rule | (none as the first cause; RC02 would also have been skipped by QUALIFIER) | 0 |
| 4 Auto-dismissed | (none for the right facts; the evaluator matches RC28 here via a different fact from the same paragraph) | 0 |

- Stage 1 has two causes:
  - 6 prose statements in chunks that were sent to the LLM but returned no fact for them: RC04, RC06, RC19, RC23, RC24 and RC28. They are identifiers, an address, a start date for a role, where data is held, a narrative claim, and which level is highest.
  - 3 plain-text spreadsheet cells, which the spreadsheet extractor never turns into facts: RC03, RC29 and LU04.
- Stage 2 is mostly spreadsheet selection. A spreadsheet fact's terms leave out the column header, and spreadsheet facts can't use the attribute-term path. That accounts for RC10, LU03 and RC20 (and RC02's shortlist rank). RC16 is a prose pair below the threshold, and RC25 lost out to the 5-per-fact limit.
