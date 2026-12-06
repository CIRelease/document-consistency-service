"""Unit tests for seed.py's pure helpers and its flow against a fake API. No network.

    python3 -m unittest discover -s scripts
"""

import tempfile
import unittest
from pathlib import Path

import seed


class FakeApi:
    """Records calls; statuses are returned in order on each poll."""

    def __init__(self, statuses, conflicts=(), failure_reason=None):
        self.statuses = list(statuses)
        self.conflict_list = list(conflicts)
        self.failure_reason = failure_reason
        self.calls = []

    def upload(self, path):
        self.calls.append(("upload", path.name))
        return {"id": 7}

    def document(self, document_id):
        status = self.statuses.pop(0) if len(self.statuses) > 1 else self.statuses[0]
        return {"id": document_id, "status": status, "failureReason": self.failure_reason}

    def facts(self, document_id):
        return [{"id": 1}, {"id": 2}]

    def conflicts(self, document_id):
        return self.conflict_list

    def resolve_both_valid(self, conflict_id):
        self.calls.append(("resolve", conflict_id))

    def accept(self, document_id):
        self.calls.append(("accept", document_id))


class SelectFilesTest(unittest.TestCase):

    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        names = ["10_Policy.pdf", "02_Briefing.pdf", "01_Report.pdf", "06_Memo.pdf", "07_Chart.xlsx",
                 "20_Sheet.pdf", "03_Minutes.docx", "notes.txt", "README.pdf", "13_Letter.docx", "09_Policy.docx"]
        for name in names:
            Path(self.folder.name, name).write_bytes(b"x")

    def tearDown(self):
        self.folder.cleanup()

    def test_all_is_every_supported_file_with_a_prefix_in_numeric_order(self):
        names = [p.name for p in seed.select_files(self.folder.name, "all")]
        self.assertEqual(names, ["01_Report.pdf", "02_Briefing.pdf", "03_Minutes.docx", "06_Memo.pdf",
                                 "07_Chart.xlsx", "09_Policy.docx", "10_Policy.pdf", "13_Letter.docx",
                                 "20_Sheet.pdf"])

    def test_demo_leaves_out_the_held_back_files(self):
        names = [p.name for p in seed.select_files(self.folder.name, "demo")]
        self.assertEqual(names, ["01_Report.pdf", "03_Minutes.docx", "10_Policy.pdf"])


class MultipartTest(unittest.TestCase):

    def test_body_has_one_file_part_and_the_boundary_in_the_header(self):
        body, content_type = seed.multipart_body("file", "a.pdf", b"%PDF-1.4", "application/pdf", boundary="B")
        self.assertEqual(content_type, "multipart/form-data; boundary=B")
        self.assertEqual(body, b'--B\r\nContent-Disposition: form-data; name="file"; filename="a.pdf"\r\n'
                               b"Content-Type: application/pdf\r\n\r\n%PDF-1.4\r\n--B--\r\n")

    def test_quotes_and_line_breaks_in_the_filename_are_replaced(self):
        body, _ = seed.multipart_body("file", 'a"b\r\n.pdf', b"", "application/pdf", boundary="B")
        self.assertIn(b'filename="a_b__.pdf"', body)


class HelpersTest(unittest.TestCase):

    def test_conflicts_are_counted_by_status(self):
        conflicts = [{"status": "OPEN"}, {"status": "AUTO_DISMISSED"}, {"status": "OPEN"}, {"status": "RESOLVED"}]
        self.assertEqual(seed.summarise_conflicts(conflicts), (2, 1, 4))

    def test_problem_details_give_title_and_detail(self):
        body = b'{"title":"Conflict","detail":"The same file is already a live document."}'
        self.assertEqual(seed.problem_message(409, body),
                         "HTTP 409 Conflict: The same file is already a live document.")
        self.assertEqual(seed.problem_message(500, b"<html>"), "HTTP 500")


class FlowTest(unittest.TestCase):

    def test_open_conflicts_are_resolved_as_both_valid_then_the_document_is_accepted(self):
        api = FakeApi(["PROCESSING", "REVIEW_REQUIRED"],
                      conflicts=[{"id": 11, "status": "OPEN"}, {"id": 12, "status": "AUTO_DISMISSED"},
                                 {"id": 13, "status": "OPEN"}])
        self.addCleanup(setattr, seed, "POLL_SECONDS", seed.POLL_SECONDS)
        seed.POLL_SECONDS = 0
        facts, open_count, dismissed, _ = seed.seed_file(api, Path("05_Handbook.docx"))
        self.assertEqual((facts, open_count, dismissed), (2, 2, 1))
        self.assertEqual(api.calls, [("upload", "05_Handbook.docx"), ("resolve", 11), ("resolve", 13),
                                     ("accept", 7)])

    def test_a_failed_document_stops_with_its_reason(self):
        api = FakeApi(["FAILED"], failure_reason="The file is corrupt or could not be read.")
        with self.assertRaises(seed.SeedError) as raised:
            seed.seed_file(api, Path("01_Report.pdf"))
        self.assertEqual(str(raised.exception), "FAILED: The file is corrupt or could not be read.")
        self.assertNotIn(("accept", 7), api.calls)

    def test_polling_gives_up_after_the_timeout(self):
        api = FakeApi(["PROCESSING"])
        now = [0.0]

        def sleep(seconds):
            now[0] += 100

        with self.assertRaises(seed.SeedError) as raised:
            seed.wait_for_review(api, 7, sleep=sleep, clock=lambda: now[0])
        self.assertIn(f"still PROCESSING after {seed.TIMEOUT_SECONDS} s", str(raised.exception))


if __name__ == "__main__":
    unittest.main()
