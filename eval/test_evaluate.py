"""Unit tests for evaluate.py's matching and metrics, on a small synthetic ground truth. No network.

    python3 -m unittest discover -s eval
"""

import csv
import datetime
import tempfile
import unittest
from pathlib import Path

import evaluate as e

HEADER = ["id", "category", "difficulty", "attribute", "doc_a", "location_a", "quote_a", "doc_b", "location_b",
          "quote_b", "reasoning", "notes"]

GROUND_TRUTH = [
    # A cross-document contradiction between a PDF page and a DOCX paragraph.
    ["RC01", "Real contradiction", "Obvious", "Notice period", "01_Terms.pdf", "p2; p3",
     "the notice period is three months", "02_Policy.docx", "para14", "notice period of one month", "", ""],
    # A within-document contradiction between a paragraph and a table row.
    ["RC02", "Real contradiction", "Subtle", "Meal allowance", "02_Policy.docx", "para40",
     "up to £35 per day", "02_Policy.docx", "Appendix B table5 r2", "£30 per day", "", ""],
    # A legitimate update between a spreadsheet cell and a paragraph.
    ["LU01", "Legitimate update", "Inferred", "Payment terms", "03_Register.xlsx", "Suppliers!G4", "30",
     "04_Agreement.pdf", "p7 cl 12.9", "payment within 45 days of invoice", "", ""],
    # A trap: two similar facts that do not conflict.
    ["NC01", "Not a conflict", "Subtle", "Headcount", "03_Register.xlsx", "Summary!B6", "412",
     "01_Terms.pdf", "p9", "average headcount of 398 during the year", "", ""],
    ["A01", "Ambiguous", "Inferred", "Cover", "04_Agreement.pdf", "p8", "cover of not less than £5 million",
     "05_Schedule.pdf", "p2", "limit of £2 million any one occurrence", "", ""],
]


def side(doc, label, quote, value=""):
    return {"documentFilename": doc, "fact": {"locationLabel": label, "quote": quote, "valueText": value}}


def conflict(cid, a, b, scope="CROSS_DOCUMENT", status="RESOLVED", category="CONTRADICTION"):
    return {"id": cid, "scope": scope, "status": status, "proposedCategory": category, "fact": a, "otherFact": b}


RC01_HIT = conflict(1, side("02_Policy.docx", "4. Leaving · ¶14", "a notice period of one month applies", "1 month"),
                    side("01_Terms.pdf", "Page 3", "The notice period is three months.", "3 months"))
RC02_HIT = conflict(2, side("02_Policy.docx", "10. Travel · ¶40", "Meals are reimbursed up to £35 per day.",
                            "up to £35 per day"),
                    side("02_Policy.docx", "Appendix B · Table 5 · row 2", "Rate: £30 per day", "£30 per day"),
                    scope="WITHIN_DOCUMENT")
LU01_HIT = conflict(3, side("04_Agreement.pdf", "Page 7", "Payment is due within 45 days of invoice.", "45 days"),
                    side("03_Register.xlsx", "Suppliers!A4:L4", "Payment terms (days): 30", "30"),
                    category="SUPERSEDED")
NC01_DISMISSED = conflict(4, side("01_Terms.pdf", "Page 9", "an average headcount of 398 during the year", "398"),
                          side("03_Register.xlsx", "Summary!A6:D6", "Headcount: 412", "412"),
                          status="AUTO_DISMISSED", category="NOT_A_CONFLICT")
A01_HIT = conflict(5, side("05_Schedule.pdf", "Page 2", "limit of £2 million any one occurrence", "£2 million"),
                   side("04_Agreement.pdf", "Page 8", "cover of not less than £5 million", "£5 million"),
                   category="AMBIGUOUS")
UNMATCHED = conflict(6, side("01_Terms.pdf", "Page 1", "The company number is 01234567.", "01234567"),
                     side("05_Schedule.pdf", "Page 1", "Company number 07654321", "07654321"))


class GroundTruthFixture(unittest.TestCase):

    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        path = Path(self.folder.name, "ground_truth.csv")
        with open(path, "w", newline="", encoding="utf-8") as handle:
            writer = csv.writer(handle)
            writer.writerow(HEADER)
            writer.writerows(GROUND_TRUTH)
        self.rows = e.load_ground_truth(path)
        self.by_id = {r["id"]: r for r in self.rows}

    def tearDown(self):
        self.folder.cleanup()


class LocationParsingTest(unittest.TestCase):

    def test_every_ground_truth_format_parses(self):
        self.assertEqual(e.parse_gt_location("p16"), [("page", 16)])
        self.assertEqual(e.parse_gt_location("p2; p3"), [("page", 2), ("page", 3)])
        self.assertEqual(e.parse_gt_location("p7 cl 12.9"), [("page", 7)])
        self.assertEqual(e.parse_gt_location("p15 Schedule 1"), [("page", 15)])
        self.assertEqual(e.parse_gt_location("para167"), [("para", 167)])
        self.assertEqual(e.parse_gt_location("table2 r3"), [("table", 2, 3, 3)])
        self.assertEqual(e.parse_gt_location("table3 r3-r5"), [("table", 3, 3, 5)])
        self.assertEqual(e.parse_gt_location("Appendix B table6 r4"), [("table", 6, 4, 4)])
        self.assertEqual(e.parse_gt_location("Headcount summary!B3"), [("cell", "Headcount summary", 3, 3)])
        self.assertEqual(e.parse_gt_location(""), [])

    def test_app_labels_parse_without_their_heading_path(self):
        self.assertEqual(e.parse_app_location("Page 3"), ("page", 3))
        self.assertEqual(e.parse_app_location("6. Holidays · ¶82"), ("para", 82))
        self.assertEqual(e.parse_app_location("Appendix B · Table 5 · row 2"), ("table", 5, 2, 2))
        self.assertEqual(e.parse_app_location("Approved suppliers!A4:L4"), ("cell", "Approved suppliers", 4, 4))
        self.assertIsNone(e.parse_app_location("Somewhere"))
        self.assertEqual(e.short_location("6. Holidays · ¶82"), "¶82")
        self.assertEqual(e.short_location("Appendix B — Rates · Table 5 · row 2"), "Table 5 · row 2")

    def test_locations_agree_on_page_paragraph_table_row_and_sheet_row(self):
        self.assertTrue(e.location_agrees(("page", 3), e.parse_gt_location("p2; p3")))
        self.assertFalse(e.location_agrees(("page", 4), e.parse_gt_location("p2; p3")))
        self.assertTrue(e.location_agrees(("para", 14), e.parse_gt_location("para14")))
        self.assertFalse(e.location_agrees(("para", 15), e.parse_gt_location("para14")))
        self.assertTrue(e.location_agrees(("table", 3, 4, 4), e.parse_gt_location("table3 r3-r5")))
        self.assertFalse(e.location_agrees(("table", 2, 4, 4), e.parse_gt_location("table3 r3-r5")))
        self.assertTrue(e.location_agrees(("cell", "suppliers", 4, 4), e.parse_gt_location("Suppliers!G4")))
        self.assertFalse(e.location_agrees(("cell", "Suppliers", 5, 5), e.parse_gt_location("Suppliers!G4")))
        self.assertFalse(e.location_agrees(None, e.parse_gt_location("p1")))


class QuoteTest(unittest.TestCase):

    def test_quotes_overlap_as_whole_words_after_folding(self):
        self.assertTrue(e.quote_overlap("The notice period is three months.", "notice period is THREE months"))
        self.assertFalse(e.quote_overlap("notice period is three months", "period is three month"))

    def test_short_quotes_never_overlap_on_their_own(self):
        self.assertFalse(e.quote_overlap("30", "Payment terms (days): 30"))
        self.assertFalse(e.quote_overlap("Derby | 131", "Derby: 131 staff on site"))

    def test_numbers_are_the_evidence_for_a_location_match(self):
        self.assertEqual(e.numbers("£4,820,000 and 8.10%"), {"4820000", "8.1"})
        self.assertTrue(e.has_evidence("30", "Payment terms (days): 30 30"))
        self.assertFalse(e.has_evidence("142", "FTE at 31 Dec 2025: 134.6"))
        self.assertTrue(e.has_evidence("Eleanor Marsh", "Chief Financial Officer: Eleanor Marsh"))
        self.assertFalse(e.has_evidence("Eleanor Marsh", "Chief Financial Officer: Tomasz Wierzbicki"))


class MatchingTest(GroundTruthFixture):

    def test_ground_truth_rows_carry_category_scope_and_parsed_locations(self):
        self.assertEqual(self.by_id["RC02"]["scope"], "WITHIN_DOCUMENT")
        self.assertEqual(self.by_id["RC01"]["scope"], "CROSS_DOCUMENT")
        self.assertEqual(self.by_id["LU01"]["category"], "LU")
        self.assertEqual(self.by_id["A01"]["category"], "AMB")

    def test_sides_match_in_either_order(self):
        strong, strengths = e.match_conflict(RC01_HIT, self.by_id["RC01"])
        self.assertEqual((strong, strengths), (2, ["strong", "strong"]))

    def test_a_within_document_row_matches_two_locations_in_one_document(self):
        self.assertEqual(e.match_conflict(RC02_HIT, self.by_id["RC02"])[0], 2)
        self.assertIsNone(e.match_conflict(RC02_HIT, self.by_id["RC01"]))

    def test_a_spreadsheet_row_matches_by_sheet_row_with_the_value_as_evidence(self):
        self.assertEqual(e.match_conflict(LU01_HIT, self.by_id["LU01"]), (2, ["strong", "strong"]))

    def test_a_location_without_evidence_is_a_location_only_match(self):
        other_column = conflict(9, side("03_Register.xlsx", "Suppliers!A4:L4", "Annual spend: 4,820,000", "4,820,000"),
                                side("04_Agreement.pdf", "Page 7", "Payment is due within 45 days of invoice."))
        self.assertEqual(e.match_conflict(other_column, self.by_id["LU01"]), (1, ["location", "strong"]))

    def test_the_wrong_document_never_matches(self):
        moved = conflict(9, side("09_Other.docx", "¶14", "a notice period of one month applies"),
                         side("01_Terms.pdf", "Page 3", "The notice period is three months."))
        self.assertIsNone(e.match_conflict(moved, self.by_id["RC01"]))

    def test_each_detection_goes_to_its_best_row(self):
        assignments = e.assign([RC01_HIT, UNMATCHED], self.rows)
        self.assertEqual(assignments[0][1]["id"], "RC01")
        self.assertIsNone(assignments[1][1])


class MetricsTest(GroundTruthFixture):

    def setUp(self):
        super().setUp()
        duplicate = dict(RC01_HIT, id=7)
        self.conflicts = [RC01_HIT, RC02_HIT, NC01_DISMISSED, A01_HIT, UNMATCHED, duplicate]
        self.result = e.evaluate(self.conflicts, self.rows)

    def test_surfaced_view_leaves_out_auto_dismissed_pairs(self):
        surfaced = self.result["views"]["surfaced"]
        self.assertEqual(surfaced["recall"], {"found": 2, "total": 3})
        p = surfaced["precision"]
        self.assertEqual((p["true_positives"], p["traps"], p["unmatched"], p["ambiguous"], p["detections"]),
                         (3, 0, 1, 1, 5))
        self.assertAlmostEqual(e.precision_value(p), 3 / 4)
        self.assertEqual(surfaced["duplicates"], 1)
        self.assertEqual([r["id"] for r in surfaced["missed"]], ["LU01"])

    def test_stored_view_counts_a_dismissed_trap_as_a_false_positive(self):
        p = self.result["views"]["stored"]["precision"]
        self.assertEqual((p["true_positives"], p["traps"], p["unmatched"]), (3, 1, 1))
        self.assertAlmostEqual(e.precision_value(p), 3 / 5)

    def test_breakdowns_by_scope_category_and_difficulty(self):
        surfaced = self.result["views"]["surfaced"]
        self.assertEqual(surfaced["recall_by_scope"]["WITHIN_DOCUMENT"], {"found": 1, "total": 1})
        self.assertEqual(surfaced["recall_by_scope"]["CROSS_DOCUMENT"], {"found": 1, "total": 2})
        self.assertEqual(surfaced["recall_by_category"]["LU"], {"found": 0, "total": 1})
        self.assertEqual(surfaced["recall_by_difficulty"]["Inferred"], {"found": 0, "total": 1})
        self.assertEqual(surfaced["precision_by_scope"]["WITHIN_DOCUMENT"]["true_positives"], 1)

    def test_traps_are_surfaced_dismissed_or_never_stored(self):
        self.assertEqual([(row["id"], outcome) for row, outcome in self.result["traps"]],
                         [("NC01", "auto-dismissed only")])

    def test_labels_compare_ground_truth_and_system_categories(self):
        self.assertEqual(self.result["labels"][("RC", "CONTRADICTION")], 3)
        self.assertEqual(self.result["labels"][("NC", "NOT_A_CONFLICT")], 1)

    def test_no_detections_gives_zero_recall_and_no_precision(self):
        result = e.evaluate([], self.rows)
        self.assertEqual(result["views"]["stored"]["recall"], {"found": 0, "total": 3})
        self.assertIsNone(e.precision_value(result["views"]["stored"]["precision"]))


class ReportTest(GroundTruthFixture):

    def test_report_has_the_configuration_and_no_document_text(self):
        with_heading = conflict(8, side("02_Policy.docx", "4. Leaving · ¶99", "Exit interviews are optional."),
                                side("01_Terms.pdf", "Page 5", "Exit interviews are required."))
        conflicts = [RC01_HIT, RC02_HIT, NC01_DISMISSED, A01_HIT, UNMATCHED, with_heading]
        result = e.evaluate(conflicts, self.rows)
        configuration = e.run_configuration("http://localhost:8080", datetime.date(2026, 12, 6), commit="abc1234")
        report = e.render_report(result, configuration)

        self.assertIn("| Date | 2026-12-06 |", report)
        self.assertIn("| Commit | abc1234 |", report)
        self.assertIn("| Min similarity | 0.30 |", report)
        self.assertIn("| Auto-dismiss threshold | 0.90 |", report)
        self.assertIn("| Pairs kept per fact | 5 |", report)
        # The missed row (LU01), the trap and the unmatched detections, by names and locations only.
        self.assertIn("| LU01 | Legitimate update | Inferred | CROSS_DOCUMENT | 03_Register.xlsx @ Suppliers!G4 | "
                      "04_Agreement.pdf @ p7 cl 12.9 |", report)
        self.assertIn("| NC01 | auto-dismissed only |", report)
        self.assertIn("| 6 | CROSS_DOCUMENT | RESOLVED | CONTRADICTION | 01_Terms.pdf @ Page 1 ↔ 05_Schedule.pdf @ "
                      "Page 1 |", report)
        self.assertIn("02_Policy.docx @ ¶99 ↔ 01_Terms.pdf @ Page 5", report)
        # Texts of a few characters ("30") occur inside other numbers in the report, so only longer ones are checked.
        for row in GROUND_TRUTH:
            for text in (row[3], row[6], row[9]):
                if len(text) >= 6:
                    self.assertNotIn(text, report)
        for c in conflicts:
            for s in (c["fact"], c["otherFact"]):
                self.assertNotIn(s["fact"]["quote"], report)
        self.assertNotIn("Leaving", report, "heading paths are document text")

    def test_the_yaml_reader_takes_nested_scalars_and_ignores_comments(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder, "application.yaml")
            path.write_text("a:\n  b:\n    # c: commented\n    c: 0.5  # trailing\n  d: x\ne: 1\n", encoding="utf-8")
            self.assertEqual(e.read_yaml_values(path, [("a", "b", "c"), ("a", "d"), ("e",), ("a", "z")]),
                             {("a", "b", "c"): "0.5", ("a", "d"): "x", ("e",): "1"})

    def test_a_second_report_on_the_same_day_gets_a_suffix(self):
        with tempfile.TemporaryDirectory() as folder:
            day = datetime.date(2026, 12, 6)
            first = e.report_path(folder, day)
            first.write_text("x", encoding="utf-8")
            self.assertEqual(e.report_path(folder, day).name, "evaluation-2026-12-06-2.md")


if __name__ == "__main__":
    unittest.main()
