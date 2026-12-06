#!/usr/bin/env python3
"""Evaluates detected conflicts against the ground truth, after `python3 scripts/seed.py --all`.

    python3 eval/evaluate.py [--base-url http://localhost:8080] [--workspace 1]
                             [--ground-truth eval/ground_truth.csv] [--out eval/results]

Fetches every document's conflicts from the running app's REST API, matches them to ground-truth rows and writes
eval/results/evaluation-<date>.md: precision and recall overall, by scope, by category and by difficulty, in two
views (what the analyst sees, and every stored pair including auto-dismissed ones), with every missed row and every
unmatched detection listed by document names and locations only. No document text (quotes, values, rationales)
appears in the report.

Python 3.9+ standard library only. Application code never reads this folder.

Matching: a detected conflict matches a ground-truth row when both of its sides match the row's two sides, in
either order. A side matches when the document is the same and either its location agrees with the row's location
(page, paragraph, table row or spreadsheet row) or the quotes overlap. See the README (Evaluation) for the method's
weaknesses; they are repeated at the top of every report.
"""

import argparse
import csv
import datetime
import json
import re
import subprocess
import sys
import unicodedata
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_ROOT = HERE.parent
APPLICATION_YAML = REPO_ROOT / "src" / "main" / "resources" / "application.yaml"

CATEGORY_CODES = {
    "real contradiction": "RC",
    "legitimate update": "LU",
    "not a conflict": "NC",
    "ambiguous": "AMB",
}
CATEGORY_NAMES = {"RC": "Real contradiction", "LU": "Legitimate update", "NC": "Not a conflict",
                  "AMB": "Ambiguous"}
POSITIVE = {"RC", "LU"}
SURFACED_EXCLUDED = {"AUTO_DISMISSED"}
MIN_OVERLAP_WORDS = 3

CONFIG_KEYS = [
    ("Extraction model", ("consistency", "llm", "extraction-model")),
    ("Judge model", ("consistency", "llm", "judge-model")),
    ("Effort", ("consistency", "llm", "effort")),
    ("Min similarity", ("consistency", "detection", "min-similarity")),
    ("Auto-dismiss threshold", ("consistency", "detection", "auto-dismiss-min-confidence")),
    ("Pairs kept per fact", ("consistency", "detection", "max-candidates-per-fact")),
]

WEAKNESSES = [
    "The ground truth is not exhaustive: a real conflict it does not list counts as a false positive, so precision "
    "is a lower bound. Review the unmatched detections by hand.",
    "A location-only match (the location agrees but the quote gives no supporting evidence) can pick the wrong fact "
    "in a paragraph or spreadsheet row that holds several facts. Those matches are listed separately.",
    "Rows that need arithmetic or more than two facts (mostly 'Inferred') are out of reach of pairwise comparison; "
    "the difficulty breakdown shows this.",
    "Category is ignored when matching: a legitimate update found as a contradiction still counts as found. The "
    "label table compares the two.",
    "Results depend on the seed order (numeric): each cross-document conflict is found from the later document of "
    "its pair, and the seed accepts everything as 'both valid'.",
    "The configuration shown is read from application.yaml; overrides at run time (environment variables, "
    "command-line arguments, a local profile) are not visible here.",
]


# ---------------------------------------------------------------------------------------------------------------
# Locations

def parse_gt_location(text):
    """Ground-truth locations, separated by ';': p16, p7 cl 12.9, para167, table2 r3, table3 r3-r5,
    Appendix B table6 r4, Headcount summary!B3. Returns a list of tuples:
    ("page", n), ("para", n), ("table", t, first_row, last_row), ("cell", sheet, first_row, last_row)."""
    locations = []
    for part in (text or "").split(";"):
        part = part.strip()
        if not part:
            continue
        if "!" in part:
            sheet, ref = part.rsplit("!", 1)
            rows = [int(r) for r in re.findall(r"[A-Za-z]+(\d+)", ref)]
            if rows:
                locations.append(("cell", sheet.strip(), min(rows), max(rows)))
            continue
        table = re.search(r"table\s*(\d+)\s*r\s*(\d+)(?:\s*-\s*r?\s*(\d+))?", part, re.IGNORECASE)
        if table:
            first = int(table.group(2))
            last = int(table.group(3)) if table.group(3) else first
            locations.append(("table", int(table.group(1)), first, last))
            continue
        para = re.match(r"para\s*(\d+)", part, re.IGNORECASE)
        if para:
            locations.append(("para", int(para.group(1))))
            continue
        page = re.match(r"p\s*(\d+)\b", part, re.IGNORECASE)
        if page:
            locations.append(("page", int(page.group(1))))
    return locations


def parse_app_location(label):
    """The app's location label as a tuple: "Page 3", "6. Holidays · ¶82", "Appendix B · Table 5 · row 2",
    "Approved suppliers!A4:L4". None when it has none of these forms."""
    label = (label or "").strip()
    page = re.fullmatch(r"Page\s+(\d+)", label)
    if page:
        return ("page", int(page.group(1)))
    table = re.search(r"Table\s+(\d+)\s*·\s*row\s+(\d+)\s*$", label)
    if table:
        row = int(table.group(2))
        return ("table", int(table.group(1)), row, row)
    para = re.search(r"¶(\d+)\s*$", label)
    if para:
        return ("para", int(para.group(1)))
    if "!" in label:
        sheet, ref = label.rsplit("!", 1)
        rows = [int(r) for r in re.findall(r"[A-Za-z]+(\d+)", ref)]
        if rows:
            return ("cell", sheet.strip(), min(rows), max(rows))
    return None


def short_location(label):
    """The location without any heading path, which is document text: "¶82", "Table 5 · row 2", "Page 3",
    "Sheet!A4:L4"."""
    label = (label or "").strip()
    table = re.search(r"Table\s+\d+\s*·\s*row\s+\d+\s*$", label)
    if table:
        return table.group(0)
    para = re.search(r"¶\d+\s*$", label)
    if para:
        return para.group(0)
    return label


def location_agrees(app_location, gt_locations):
    """Whether the app's location is one of the ground-truth locations (a row inside a table or sheet range)."""
    if app_location is None:
        return False
    kind = app_location[0]
    for gt in gt_locations:
        if gt[0] != kind:
            continue
        if kind in ("page", "para") and gt[1] == app_location[1]:
            return True
        if kind == "table" and gt[1] == app_location[1] and gt[2] <= app_location[2] <= gt[3]:
            return True
        if kind == "cell" and fold(gt[1]) == fold(app_location[1]) \
                and app_location[2] <= gt[3] and gt[2] <= app_location[3]:
            return True
    return False


# ---------------------------------------------------------------------------------------------------------------
# Quotes

def fold(text):
    """Lower case, accents removed, every run of punctuation and whitespace a single space."""
    text = unicodedata.normalize("NFKD", text or "")
    text = "".join(c for c in text if not unicodedata.combining(c)).lower()
    return re.sub(r"[^\w]+", " ", text).replace("_", " ").strip()


def quote_overlap(a, b):
    """One quote contains the other as whole words, and the shorter has at least MIN_OVERLAP_WORDS words."""
    fa, fb = fold(a), fold(b)
    if not fa or not fb:
        return False
    short, long_ = (fa, fb) if len(fa.split()) <= len(fb.split()) else (fb, fa)
    if len(short.split()) < MIN_OVERLAP_WORDS:
        return False
    return f" {short} " in f" {long_} "


def numbers(text):
    """The numbers in a text, without thousands separators: "£4,820,000 and 8.1%" -> {"4820000", "8.1"}."""
    found = set()
    for raw in re.findall(r"\d[\d,]*(?:\.\d+)?", text or ""):
        value = raw.replace(",", "")
        if "." in value:
            value = value.rstrip("0").rstrip(".")
        found.add(value)
    return found


def has_evidence(gt_quote, app_text):
    """Whether the detected fact's text supports the ground-truth quote: every number in the GT quote appears in
    it, or, for a quote without numbers, at least half of its words do."""
    gt_numbers = numbers(gt_quote)
    if gt_numbers:
        return gt_numbers <= numbers(app_text)
    gt_words = set(fold(gt_quote).split())
    if not gt_words:
        return False
    app_words = set(fold(app_text).split())
    return len(gt_words & app_words) * 2 >= len(gt_words)


# ---------------------------------------------------------------------------------------------------------------
# Matching

def load_ground_truth(path):
    """The ground-truth rows, with a short category code and the scope."""
    rows = []
    with open(path, newline="", encoding="utf-8-sig") as handle:
        for index, raw in enumerate(csv.DictReader(handle)):
            category = CATEGORY_CODES.get((raw.get("category") or "").strip().lower())
            if category is None:
                raise ValueError(f"Unknown category in ground-truth row {raw.get('id')!r}")
            rows.append({
                "index": index,
                "id": raw["id"].strip(),
                "category": category,
                "difficulty": (raw.get("difficulty") or "").strip() or "Unknown",
                "scope": "WITHIN_DOCUMENT" if raw["doc_a"].strip() == raw["doc_b"].strip() else "CROSS_DOCUMENT",
                "sides": [
                    {"doc": raw["doc_a"].strip(), "location": raw["location_a"].strip(),
                     "locations": parse_gt_location(raw["location_a"]), "quote": raw["quote_a"]},
                    {"doc": raw["doc_b"].strip(), "location": raw["location_b"].strip(),
                     "locations": parse_gt_location(raw["location_b"]), "quote": raw["quote_b"]},
                ],
            })
    return rows


def conflict_side(side):
    """The parts of a ConflictSideResponse the matching needs."""
    fact = side.get("fact") or {}
    return {
        "doc": side.get("documentFilename") or "",
        "label": fact.get("locationLabel") or "",
        "quote": fact.get("quote") or "",
        "value": fact.get("valueText") or "",
    }


def side_match(app_side, gt_side):
    """None, "strong" or "location"."""
    if app_side["doc"] != gt_side["doc"]:
        return None
    if quote_overlap(app_side["quote"], gt_side["quote"]):
        return "strong"
    if location_agrees(parse_app_location(app_side["label"]), gt_side["locations"]):
        text = app_side["quote"] + " " + app_side["value"]
        return "strong" if has_evidence(gt_side["quote"], text) else "location"
    return None


def match_conflict(conflict, row):
    """How well a detected conflict matches a ground-truth row: None, or (strong sides, side strengths)."""
    sides = [conflict_side(conflict["fact"]), conflict_side(conflict["otherFact"])]
    best = None
    for gt_order in ((0, 1), (1, 0)):
        strengths = [side_match(sides[i], row["sides"][gt_order[i]]) for i in (0, 1)]
        if None in strengths:
            continue
        strong = strengths.count("strong")
        if best is None or strong > best[0]:
            best = (strong, strengths)
    return best


def assign(conflicts, rows):
    """Each detection's best ground-truth row: the most strong sides, then the earliest row. Returns a list of
    (conflict, row or None, side strengths or None)."""
    assignments = []
    for conflict in conflicts:
        best = None
        for row in rows:
            matched = match_conflict(conflict, row)
            if matched and (best is None or matched[0] > best[1][0]):
                best = (row, matched)
        if best:
            assignments.append((conflict, best[0], best[1][1]))
        else:
            assignments.append((conflict, None, None))
    return assignments


def ratio(numerator, denominator):
    return None if denominator == 0 else numerator / denominator


def evaluate_view(conflicts, rows):
    """Metrics for one view (a set of detected conflicts)."""
    assignments = assign(conflicts, rows)
    found = {}
    for conflict, row, _ in assignments:
        if row is not None:
            found.setdefault(row["id"], []).append(conflict)
    positives = [r for r in rows if r["category"] in POSITIVE]

    def recall(subset):
        return {"found": sum(1 for r in subset if r["id"] in found), "total": len(subset)}

    def precision(selected):
        tp = sum(1 for _, row, _ in selected if row is not None and row["category"] in POSITIVE)
        traps = sum(1 for _, row, _ in selected if row is not None and row["category"] == "NC")
        unmatched = sum(1 for _, row, _ in selected if row is None)
        ambiguous = sum(1 for _, row, _ in selected if row is not None and row["category"] == "AMB")
        return {"true_positives": tp, "traps": traps, "unmatched": unmatched, "ambiguous": ambiguous,
                "detections": len(selected)}

    by_scope_recall = {s: recall([r for r in positives if r["scope"] == s])
                       for s in ("WITHIN_DOCUMENT", "CROSS_DOCUMENT")}
    by_category_recall = {c: recall([r for r in positives if r["category"] == c]) for c in sorted(POSITIVE)}
    difficulties = sorted({r["difficulty"] for r in positives})
    by_difficulty_recall = {d: recall([r for r in positives if r["difficulty"] == d]) for d in difficulties}
    by_scope_precision = {s: precision([a for a in assignments if a[0].get("scope") == s])
                          for s in ("WITHIN_DOCUMENT", "CROSS_DOCUMENT")}

    duplicates = sum(len(hits) - 1 for row_id, hits in found.items()
                     if any(r["id"] == row_id and r["category"] in POSITIVE for r in rows))
    return {
        "assignments": assignments,
        "found": found,
        "recall": recall(positives),
        "recall_by_scope": by_scope_recall,
        "recall_by_category": by_category_recall,
        "recall_by_difficulty": by_difficulty_recall,
        "precision": precision(assignments),
        "precision_by_scope": by_scope_precision,
        "duplicates": duplicates,
        "missed": [r for r in positives if r["id"] not in found],
        "unmatched": [c for c, row, _ in assignments if row is None],
        "location_only": [(c, row, strengths) for c, row, strengths in assignments
                          if row is not None and "location" in strengths],
    }


def precision_value(p):
    """True positives over true positives plus false positives (traps and unmatched); ambiguous rows left out."""
    return ratio(p["true_positives"], p["true_positives"] + p["traps"] + p["unmatched"])


def evaluate(conflicts, rows):
    """Both views, the trap outcomes and the label table."""
    surfaced = [c for c in conflicts if c.get("status") not in SURFACED_EXCLUDED]
    views = {"surfaced": evaluate_view(surfaced, rows), "stored": evaluate_view(conflicts, rows)}
    traps = []
    for row in rows:
        if row["category"] != "NC":
            continue
        if row["id"] in views["surfaced"]["found"]:
            outcome = "surfaced"
        elif row["id"] in views["stored"]["found"]:
            outcome = "auto-dismissed only"
        else:
            outcome = "never stored"
        traps.append((row, outcome))
    labels = {}
    for conflict, row, _ in views["stored"]["assignments"]:
        if row is not None:
            key = (row["category"], conflict.get("proposedCategory") or "UNKNOWN")
            labels[key] = labels.get(key, 0) + 1
    return {"views": views, "traps": traps, "labels": labels, "detections": len(conflicts),
            "rows": rows}


# ---------------------------------------------------------------------------------------------------------------
# Configuration and report

def read_yaml_values(path, keys):
    """Values of simple `key: value` entries from a YAML file, by nested key path. Enough for application.yaml's
    plain scalars; lists, anchors and multi-line values are not supported (and not needed here)."""
    wanted = {tuple(k) for k in keys}
    values = {}
    stack = []
    try:
        lines = Path(path).read_text(encoding="utf-8").splitlines()
    except OSError:
        return values
    for line in lines:
        stripped = line.split(" #", 1)[0].rstrip() if not line.lstrip().startswith("#") else ""
        if not stripped.strip() or stripped.lstrip().startswith("-"):
            continue
        indent = len(stripped) - len(stripped.lstrip())
        key, sep, value = stripped.strip().partition(":")
        if not sep:
            continue
        while stack and stack[-1][0] >= indent:
            stack.pop()
        path_ = tuple(k for _, k in stack) + (key.strip(),)
        value = value.strip().strip('"').strip("'")
        if value:
            if path_ in wanted:
                values[path_] = value
        else:
            stack.append((indent, key.strip()))
    return values


def commit_hash():
    """The current commit, from git rev-parse, or "unknown" when git or the repository is not available."""
    try:
        result = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=REPO_ROOT, capture_output=True,
                                text=True, timeout=10, check=False)
    except (OSError, subprocess.SubprocessError):
        return "unknown"
    return result.stdout.strip() if result.returncode == 0 and result.stdout.strip() else "unknown"


def run_configuration(base_url, today, yaml_path=APPLICATION_YAML, commit=None):
    """The rows of the report's configuration table."""
    values = read_yaml_values(yaml_path, [k for _, k in CONFIG_KEYS])
    rows = [("Date", today.isoformat()), ("Base URL", base_url)]
    rows += [(label, values.get(key, "not set")) for label, key in CONFIG_KEYS]
    rows.append(("Commit", commit if commit is not None else commit_hash()))
    return rows


def percent(value):
    return "n/a" if value is None else f"{value * 100:.1f}%"


def fraction(counts):
    return f"{counts['found']} / {counts['total']} ({percent(ratio(counts['found'], counts['total']))})"


def side_text(side):
    return f"{side['doc']} @ {side['location']}"


def conflict_text(conflict):
    a, b = conflict_side(conflict["fact"]), conflict_side(conflict["otherFact"])
    return f"{a['doc']} @ {short_location(a['label'])} ↔ {b['doc']} @ {short_location(b['label'])}"


def render_report(result, configuration):
    """The Markdown report. Only names, locations, ids, statuses, categories and counts; no document text."""
    out = ["# Conflict detection evaluation", "", "## Run configuration", "", "| Setting | Value |", "|---|---|"]
    out += [f"| {label} | {value} |" for label, value in configuration]
    out += ["", "## How to read this", ""]
    out += [
        "- **Positive rows** are 'Real contradiction' and 'Legitimate update': the analyst must see both.",
        "- **Recall** = positive rows found ÷ positive rows.",
        "- **Precision** = detections matched to a positive row ÷ (those + detections matched to a 'Not a "
        "conflict' row + unmatched detections). Detections matched to an 'Ambiguous' row are left out.",
        "- **Surfaced** = every stored conflict except those dismissed automatically. **Stored** = all of them.",
        "",
        "Weaknesses of the method:",
        "",
    ]
    out += [f"- {w}" for w in WEAKNESSES]
    rows = result["rows"]
    counts = {c: sum(1 for r in rows if r["category"] == c) for c in CATEGORY_NAMES}
    out += ["", f"Ground truth: {len(rows)} rows (" + ", ".join(f"{CATEGORY_NAMES[c]} {n}"
                                                              for c, n in counts.items()) + "). "
            f"Detected conflicts: {result['detections']}.", ""]

    out += ["## Headline", "", "| View | Recall | Precision | Detections | Matched positive | Matched trap | "
            "Matched ambiguous | Unmatched | Duplicates |", "|---|---|---|---|---|---|---|---|---|"]
    for name, title in (("surfaced", "Surfaced"), ("stored", "Stored")):
        view = result["views"][name]
        p = view["precision"]
        out.append(f"| {title} | {fraction(view['recall'])} | {percent(precision_value(p))} | {p['detections']} | "
                   f"{p['true_positives']} | {p['traps']} | {p['ambiguous']} | {p['unmatched']} | "
                   f"{view['duplicates']} |")

    out += ["", "## Breakdown", "", "| | Surfaced | Stored |", "|---|---|---|"]
    surfaced, stored = result["views"]["surfaced"], result["views"]["stored"]
    for scope, title in (("WITHIN_DOCUMENT", "Within a document"), ("CROSS_DOCUMENT", "Across documents")):
        out.append(f"| Recall: {title} | {fraction(surfaced['recall_by_scope'][scope])} | "
                   f"{fraction(stored['recall_by_scope'][scope])} |")
    for code, counts_ in surfaced["recall_by_category"].items():
        out.append(f"| Recall: {CATEGORY_NAMES[code]} | {fraction(counts_)} | "
                   f"{fraction(stored['recall_by_category'][code])} |")
    for difficulty, counts_ in surfaced["recall_by_difficulty"].items():
        out.append(f"| Recall: {difficulty} | {fraction(counts_)} | "
                   f"{fraction(stored['recall_by_difficulty'][difficulty])} |")
    for scope, title in (("WITHIN_DOCUMENT", "Within a document"), ("CROSS_DOCUMENT", "Across documents")):
        ps, pt = surfaced["precision_by_scope"][scope], stored["precision_by_scope"][scope]
        out.append(f"| Precision: {title} | {percent(precision_value(ps))} ({ps['detections']} detections) | "
                   f"{percent(precision_value(pt))} ({pt['detections']} detections) |")

    out += ["", "## 'Not a conflict' rows (traps)", "", "| Row | Outcome | Documents |", "|---|---|---|"]
    for row, outcome in result["traps"]:
        out.append(f"| {row['id']} | {outcome} | {side_text(row['sides'][0])} ↔ {side_text(row['sides'][1])} |")

    out += ["", "## Labels of matched detections (stored view)", "",
            "| Ground-truth category | System label | Detections |", "|---|---|---|"]
    for (gt_category, label), n in sorted(result["labels"].items()):
        out.append(f"| {CATEGORY_NAMES[gt_category]} | {label} | {n} |")

    for name, title in (("surfaced", "Surfaced"), ("stored", "Stored")):
        view = result["views"][name]
        out += ["", f"## Missed positive rows ({title.lower()} view): {len(view['missed'])}", "",
                "| Row | Category | Difficulty | Scope | Side A | Side B |", "|---|---|---|---|---|---|"]
        for row in view["missed"]:
            out.append(f"| {row['id']} | {CATEGORY_NAMES[row['category']]} | {row['difficulty']} | "
                       f"{row['scope']} | {side_text(row['sides'][0])} | {side_text(row['sides'][1])} |")

    out += ["", f"## Unmatched detections (stored view): {len(stored['unmatched'])}", "",
            "| Conflict | Scope | Status | System label | Sides |", "|---|---|---|---|---|"]
    for conflict in stored["unmatched"]:
        out.append(f"| {conflict['id']} | {conflict.get('scope')} | {conflict.get('status')} | "
                   f"{conflict.get('proposedCategory')} | {conflict_text(conflict)} |")

    out += ["", f"## Location-only matches (stored view): {len(stored['location_only'])}", "",
            "| Conflict | Row | Side strengths | Sides |", "|---|---|---|---|"]
    for conflict, row, strengths in stored["location_only"]:
        out.append(f"| {conflict['id']} | {row['id']} | {' / '.join(strengths)} | {conflict_text(conflict)} |")
    out.append("")
    return "\n".join(out)


# ---------------------------------------------------------------------------------------------------------------
# Fetching and main

def get_json(url):
    request = urllib.request.Request(url, headers={"Accept": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.loads(response.read().decode("utf-8"))


def fetch_conflicts(base_url, workspace):
    """Every conflict of every document in the workspace (each conflict belongs to the document it was found on)."""
    base = base_url.rstrip("/")
    documents = get_json(f"{base}/api/v1/workspaces/{workspace}/documents")
    conflicts = []
    for document in documents:
        conflicts.extend(get_json(f"{base}/api/v1/documents/{document['id']}/conflicts"))
    return documents, conflicts


def report_path(folder, today):
    """eval/results/evaluation-<date>.md, or -2, -3, ... when that day's report already exists."""
    folder = Path(folder)
    path = folder / f"evaluation-{today.isoformat()}.md"
    n = 2
    while path.exists():
        path = folder / f"evaluation-{today.isoformat()}-{n}.md"
        n += 1
    return path


def main(argv=None):
    parser = argparse.ArgumentParser(description="Evaluate detected conflicts against the ground truth.")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--workspace", type=int, default=1)
    parser.add_argument("--ground-truth", default=str(HERE / "ground_truth.csv"))
    parser.add_argument("--out", default=str(HERE / "results"))
    args = parser.parse_args(argv)

    if not Path(args.ground_truth).is_file():
        print(f"No ground truth at {args.ground_truth} (see README, Evaluation).", file=sys.stderr)
        return 1
    rows = load_ground_truth(args.ground_truth)
    try:
        documents, conflicts = fetch_conflicts(args.base_url, args.workspace)
    except (urllib.error.URLError, OSError, ValueError) as error:
        print(f"Could not read conflicts from {args.base_url}: {error}", file=sys.stderr)
        return 2
    not_accepted = [d for d in documents if d.get("status") != "ACCEPTED"]
    if not_accepted:
        print(f"Note: {len(not_accepted)} of {len(documents)} documents are not ACCEPTED; was the seed complete?",
              file=sys.stderr)

    today = datetime.date.today()
    result = evaluate(conflicts, rows)
    report = render_report(result, run_configuration(args.base_url, today))
    Path(args.out).mkdir(parents=True, exist_ok=True)
    path = report_path(args.out, today)
    path.write_text(report, encoding="utf-8")

    for name, title in (("surfaced", "Surfaced"), ("stored", "Stored")):
        view = result["views"][name]
        print(f"{title:<9} recall {fraction(view['recall'])}, precision {percent(precision_value(view['precision']))}"
              f" over {view['precision']['detections']} detections")
    print(f"Report written to {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
