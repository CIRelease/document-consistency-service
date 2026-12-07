#!/usr/bin/env python3
"""Seeds a workspace through the running app's public REST API, one document at a time.

Each file is uploaded, its processing is polled until it needs review (or fails), every open conflict is resolved as
"both valid" with a note saying it was not reviewed, and the document is accepted. Resolving as "both valid" keeps
both facts CURRENT and decides nothing, so the seeded repository is a baseline, not a reviewed one.

    python3 scripts/seed.py --demo        # the sample set without the files held back for the demo
    python3 scripts/seed.py --all         # all sample files

Python 3.9+ standard library only. Prints one line per file with counts only, never document text. Exits 0 when
every file was accepted, 1 on any failure, 2 when the app cannot be reached.
"""

import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ANALYST = "seed"
ANALYST_HEADER = "X-Analyst-Name"
NOTE = "Baseline import, not reviewed"
EXTENSIONS = {".pdf", ".docx", ".xlsx"}
CONTENT_TYPES = {
    ".pdf": "application/pdf",
    ".docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    ".xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
}
# Held back from --demo, so they can be uploaded during the demo.
DEMO_HELD_BACK = {2, 6, 7, 9, 13, 20, 21}
POLL_SECONDS = 3
TIMEOUT_SECONDS = 900
PREFIX = re.compile(r"^(\d+)_")


class SeedError(Exception):
    """A failure that stops the run, with a message safe to print (no document text)."""


def numeric_prefix(path):
    match = PREFIX.match(path.name)
    return int(match.group(1)) if match else None


def select_files(folder, mode):
    """The sample files to upload, in numeric order: all of them, or for "demo" all but the held-back ones."""
    files = [p for p in Path(folder).iterdir()
             if p.is_file() and p.suffix.lower() in EXTENSIONS and numeric_prefix(p) is not None]
    files.sort(key=lambda p: (numeric_prefix(p), p.name))
    if mode == "demo":
        files = [p for p in files if numeric_prefix(p) not in DEMO_HELD_BACK]
    return files


def multipart_body(field, filename, content, content_type, boundary=None):
    """A multipart/form-data body with one file part; returns (body bytes, Content-Type header value)."""
    boundary = boundary or "----seed" + uuid.uuid4().hex
    safe_name = filename.replace('"', "_").replace("\r", "_").replace("\n", "_")
    head = (f"--{boundary}\r\n"
            f'Content-Disposition: form-data; name="{field}"; filename="{safe_name}"\r\n'
            f"Content-Type: {content_type}\r\n\r\n").encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("ascii")
    return head + content + tail, f"multipart/form-data; boundary={boundary}"


def summarise_conflicts(conflicts):
    """Counts of conflicts by status: (open, auto-dismissed, total)."""
    open_count = sum(1 for c in conflicts if c.get("status") == "OPEN")
    dismissed = sum(1 for c in conflicts if c.get("status") == "AUTO_DISMISSED")
    return open_count, dismissed, len(conflicts)


def problem_message(status, body):
    """A short message from an HTTP error: the ProblemDetail title and detail, which the app writes itself."""
    try:
        problem = json.loads(body.decode("utf-8"))
        parts = [problem.get("title"), problem.get("detail")]
        text = ": ".join(p for p in parts if p)
        if text:
            return f"HTTP {status} {text}"
    except (ValueError, AttributeError):
        pass
    return f"HTTP {status}"


class Api:
    """The few REST calls the seed needs."""

    def __init__(self, base_url, workspace):
        self.base_url = base_url.rstrip("/")
        self.workspace = workspace

    def _request(self, method, path, body=None, content_type=None, analyst=False):
        request = urllib.request.Request(self.base_url + path, data=body, method=method)
        request.add_header("Accept", "application/json")
        if content_type:
            request.add_header("Content-Type", content_type)
        if analyst:
            request.add_header(ANALYST_HEADER, ANALYST)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                data = response.read()
                return json.loads(data.decode("utf-8")) if data else None
        except urllib.error.HTTPError as error:
            raise SeedError(problem_message(error.code, error.read())) from None
        except urllib.error.URLError as error:
            raise SeedError(f"cannot reach {self.base_url}: {error.reason}") from None

    def health(self):
        self._request("GET", "/actuator/health")

    def upload(self, path):
        body, content_type = multipart_body("file", path.name, path.read_bytes(),
                                            CONTENT_TYPES[path.suffix.lower()])
        return self._request("POST", f"/api/v1/workspaces/{self.workspace}/documents", body, content_type,
                             analyst=True)

    def document(self, document_id):
        return self._request("GET", f"/api/v1/documents/{document_id}")

    def facts(self, document_id):
        return self._request("GET", f"/api/v1/documents/{document_id}/facts")

    def conflicts(self, document_id):
        return self._request("GET", f"/api/v1/documents/{document_id}/conflicts")

    def resolve_both_valid(self, conflict_id):
        body = json.dumps({"resolution": "BOTH_VALID", "note": NOTE}).encode("utf-8")
        self._request("POST", f"/api/v1/conflicts/{conflict_id}/resolution", body, "application/json",
                      analyst=True)

    def accept(self, document_id):
        self._request("POST", f"/api/v1/documents/{document_id}/accept", analyst=True)


def wait_for_review(api, document_id, sleep=time.sleep, clock=time.monotonic):
    """Polls until REVIEW_REQUIRED (returned) or FAILED (raised), or the timeout passes (raised)."""
    deadline = clock() + TIMEOUT_SECONDS
    while True:
        document = api.document(document_id)
        status = document.get("status")
        if status == "REVIEW_REQUIRED":
            return document
        if status == "FAILED":
            raise SeedError("FAILED: " + (document.get("failureReason") or "no reason given"))
        if status not in ("UPLOADED", "PROCESSING"):
            raise SeedError(f"unexpected status {status}")
        if clock() >= deadline:
            raise SeedError(f"still {status} after {TIMEOUT_SECONDS} s")
        sleep(POLL_SECONDS)


def seed_file(api, path):
    """Uploads, waits, resolves open conflicts as both valid and accepts.

    Returns (facts, open conflicts, auto-dismissed conflicts, seconds).
    """
    started = time.monotonic()
    try:
        document = api.upload(path)
    except SeedError as error:
        if str(error).startswith("HTTP 409"):
            raise SeedError(f"{error} (already in the workspace: run scripts/reset-demo.sh first)") from None
        raise
    document_id = document["id"]
    wait_for_review(api, document_id)
    fact_count = len(api.facts(document_id))
    conflicts = api.conflicts(document_id)
    open_count, dismissed, _ = summarise_conflicts(conflicts)
    for conflict in conflicts:
        if conflict.get("status") == "OPEN":
            api.resolve_both_valid(conflict["id"])
    api.accept(document_id)
    seconds = time.monotonic() - started
    return fact_count, open_count, dismissed, seconds


def main(argv=None):
    parser = argparse.ArgumentParser(description="Seed a workspace through the REST API, one file at a time.")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--demo", action="store_const", const="demo", dest="mode",
                      help="all samples except those held back for the demo (02, 06, 07, 09, 13, 20, 21)")
    mode.add_argument("--all", action="store_const", const="all", dest="mode", help="all samples")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--samples", default="samples", help="folder of sample files (default: samples)")
    parser.add_argument("--workspace", type=int, default=1, help="workspace id (default: 1)")
    args = parser.parse_args(argv)

    if not Path(args.samples).is_dir():
        print(f"No samples folder at {args.samples}", file=sys.stderr)
        return 1
    files = select_files(args.samples, args.mode)
    if not files:
        print(f"No .pdf, .docx or .xlsx files with a numeric prefix in {args.samples}", file=sys.stderr)
        return 1

    api = Api(args.base_url, args.workspace)
    try:
        api.health()
    except SeedError as error:
        print(f"App not reachable: {error}", file=sys.stderr)
        return 2

    width = max(len(p.name) for p in files)
    totals = [0, 0, 0, 0.0]
    for path in files:
        try:
            facts, open_count, dismissed, seconds = seed_file(api, path)
        except SeedError as error:
            print(f"{path.name:<{width}}  {error}", file=sys.stderr)
            print(f"Stopped after a failure; {files.index(path)} of {len(files)} files were accepted.",
                  file=sys.stderr)
            return 1
        print(f"{path.name:<{width}}  facts {facts:>5}  conflicts {open_count:>3} open / {dismissed:>3} "
              f"auto-dismissed  {seconds:6.1f} s", flush=True)
        for i, value in enumerate((facts, open_count, dismissed, seconds)):
            totals[i] += value
    print(f"{'TOTAL (' + str(len(files)) + ' files)':<{width}}  facts {totals[0]:>5}  conflicts {totals[1]:>3} "
          f"open / {totals[2]:>3} auto-dismissed  {totals[3]:6.1f} s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
