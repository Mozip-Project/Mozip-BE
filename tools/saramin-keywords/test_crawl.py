import unittest
from types import SimpleNamespace

from crawl import CodeTableParser, crawl, parse_keywords


class CodeTableTest(unittest.TestCase):
    def test_parses_category_links_and_nested_text(self):
        parser = CodeTableParser()
        parser.feed('''
            <a href="/guide/code-table5?mcode=2">IT</a>
            <a href="/guide/code-table5?mcode=9">연구</a>
            <table><tr><td>다른 표</td></tr></table>
            <table class="tbl tbl_list"><thead><tr><th>코드</th></tr></thead>
            <tbody><tr><td>2</td><td>IT개발·데이터</td><td>84</td>
            <td><span>백엔드/서버개발</span></td></tr></tbody></table>
        ''')
        self.assertEqual({2, 9}, parser.categories)
        self.assertEqual([{"categoryCode": 2, "categoryName": "IT개발·데이터", "code": 84,
                           "name": "백엔드/서버개발"}], parse_keywords(2, parser.rows))

    def test_rejects_missing_or_changed_table_data(self):
        bad_rows = [[], [["2", "IT", "84"]], [["3", "회계", "84", "회계사"]],
                    [["2", "IT", "84", ""]], [["2", "IT", "84", "가" * 21]],
                    [["2", "IT", "84", "백엔드"], ["2", "IT", "84", "서버"]]]
        for rows in bad_rows:
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                parse_keywords(2, rows)

    def test_fetches_every_category_once_and_preserves_duplicate_names(self):
        calls = []
        def fetch(category):
            calls.append(category)
            return SimpleNamespace(categories=set(range(2, 23)),
                                   rows=[[str(category), f"분류{category}", "100", "공통 키워드"]])
        catalog = crawl(fetch)
        self.assertEqual(list(range(2, 23)), calls)
        self.assertEqual(21, catalog["categoryCount"])
        self.assertEqual(21, len(catalog["keywords"]))
        self.assertEqual(set(range(2, 23)), {row["categoryCode"] for row in catalog["keywords"]})

    def test_does_not_accept_partial_category_navigation(self):
        with self.assertRaises(ValueError):
            crawl(lambda category: SimpleNamespace(categories={2}, rows=[["2", "IT", "84", "서버"]]))


if __name__ == "__main__":
    unittest.main()
