import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("discovery", Path(__file__).parents[1] / "bipplay_server/discovery.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class DiscoveryTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = str(Path(self.tmp.name) / "search.sqlite")
        self.history = module.SearchHistory(self.path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_history_survives_restart_and_deduplicates(self):
        self.history.record("Science")
        self.history.record("science")
        self.assertEqual([x["query"] for x in module.SearchHistory(self.path).list()], ["science"])

    def test_history_is_bounded_and_can_be_cleared(self):
        for n in range(105):
            self.history.record(f"query {n}")
        self.assertEqual(len(self.history.list()), 100)
        self.history.clear()
        self.assertEqual(self.history.list(), [])

    def test_cached_hints_merge_history_case_insensitively(self):
        self.history.record("Science for kids")
        calls = []
        def fetch(q):
            calls.append(q)
            return ["science for kids", "science experiments"]
        hints = module.Suggestions(self.history, fetch)
        self.assertEqual(hints.suggest("science"), ["Science for kids", "science experiments"])
        hints.suggest("science")
        self.assertEqual(len(calls), 1)

    def test_upstream_failure_preserves_history(self):
        self.history.record("France news")
        def fail(q):
            raise OSError("offline")
        self.assertEqual(module.Suggestions(self.history, fail).suggest("France"), ["France news"])

    def test_rejects_empty_or_oversized_queries(self):
        for query in ["", " " , "a" * 201]:
            with self.assertRaises(ValueError):
                self.history.record(query)


if __name__ == "__main__":
    unittest.main()
