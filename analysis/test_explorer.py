import csv
import unittest

from explorer import SOURCE, build


class MemoryExplorer(unittest.TestCase):
    def setUp(self):
        with SOURCE.open(newline="") as source:
            self.rows = list(csv.DictReader(source))

    def test_corpus(self):
        page = build(self.rows)
        self.assertEqual(page.count("<option "), len(self.rows))
        self.assertEqual(page.count("fp=0.01"), 2)
        self.assertIn("0.224%", page)  # 3224 / 1441344, including workspace.
        self.assertIn("1,441,344", page)
        self.assertIn("339,848", page)
        self.assertIn("131,112", page)

    def test_bad_inputs(self):
        for key, value in [("sketch", "unknown"), ("items", "3"), ("config", ""),
                           ("sketch_size_bytes", "5000"), ("sketch_retained_bytes", "0"),
                           ("exact_retained_bytes", "1")]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                build([dict(self.rows[0], **{key: value})] + self.rows[1:])
        for rows in ([], self.rows * 2, [r for r in self.rows if r["sketch"] != "cms"]):
            with self.assertRaises(ValueError):
                build(rows)

    def test_escape(self):
        self.rows[0]["config"] = "</option><script>alert(1)</script>"
        self.assertNotIn("<script>alert", build(self.rows))
