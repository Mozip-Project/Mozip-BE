import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

from crawl import DEFAULT_OUTPUT, CodeTableParser, crawl, parse_keywords, render_seed_sql, write_seed_sql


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

    def test_seed_sql_escapes_names_and_does_not_delete_existing_tags(self):
        catalog = {"retrievedAt": "2026-12-02", "keywords": [
            {"categoryCode": 2, "categoryName": "IT's", "code": 84, "name": "a\\b'c"}]}
        sql = render_seed_sql(catalog)
        self.assertIn("(2, E'IT''s', now(), now())", sql)
        self.assertIn("(2, 84, E'a\\\\b''c')", sql)
        self.assertIn("on conflict (category_id, code) do update", sql)
        self.assertNotIn("delete", sql.lower())
        self.assertNotIn("organization_keywords", sql)

    def test_seed_sql_refuses_to_overwrite_migrations(self):
        catalog = {"retrievedAt": "2026-12-02", "keywords": [
            {"categoryCode": 2, "categoryName": "IT", "code": 84, "name": "서버"}]}
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "187_job_keyword_catalog.sql"
            write_seed_sql(path, catalog)
            original = path.read_bytes()
            with self.assertRaises(FileExistsError):
                write_seed_sql(path, catalog)
            self.assertEqual(original, path.read_bytes())

    def test_initial_migration_preserves_every_crawled_mapping(self):
        catalog = json.loads(DEFAULT_OUTPUT.read_text(encoding="utf-8"))
        self.assertEqual(21, catalog["categoryCount"])
        self.assertEqual(2178, len(catalog["keywords"]))
        codes = {(row["categoryCode"], row["code"]) for row in catalog["keywords"]}
        self.assertEqual(2178, len(codes))
        self.assertEqual(2015, len({row["name"].lower() for row in catalog["keywords"]}))
        migration = Path(__file__).resolve().parents[2] / "db/ddl/187_job_keyword_catalog.sql"
        self.assertTrue(migration.read_text(encoding="utf-8").endswith(render_seed_sql(catalog)))


if __name__ == "__main__":
    unittest.main()
