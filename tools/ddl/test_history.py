import unittest
from manage import check_history


class HistoryTest(unittest.TestCase):
    def test_checksum_drift_rejected(self):
        with self.assertRaises(ValueError):
            check_history({"000.sql":"changed"},{"000.sql":"old"})

    def test_missing_predecessor_rejected(self):
        with self.assertRaises(ValueError):
            check_history({"000.sql":"a","001.sql":"b","002.sql":"c"},{"000.sql":"a","002.sql":"c"})

    def test_next_files_ordered(self):
        self.assertEqual(["001.sql"],check_history({"000.sql":"a","001.sql":"b"},{"000.sql":"a"}))


if __name__ == "__main__": unittest.main()
