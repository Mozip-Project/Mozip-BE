import argparse
import datetime
import json
import re
import urllib.request
from html.parser import HTMLParser
from pathlib import Path


SOURCE = "https://oapi.saramin.co.kr/guide/code-table5"
DEFAULT_OUTPUT = Path(__file__).resolve().parent / "data/saramin-job-keywords.json"


class CodeTableParser(HTMLParser):
    def __init__(self):
        super().__init__()
        self.categories = set()
        self.rows = []
        self.in_table = False
        self.row = None
        self.cell = None

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "a":
            match = re.search(r"code-table5\?mcode=(\d+)(?:&|$)", attrs.get("href", ""))
            if match:
                self.categories.add(int(match[1]))
        if tag == "table" and "tbl_list" in attrs.get("class", "").split():
            self.in_table = True
        if self.in_table and tag == "tr":
            self.row = []
        if self.row is not None and tag == "td":
            self.cell = []

    def handle_data(self, data):
        if self.cell is not None:
            self.cell.append(data)

    def handle_endtag(self, tag):
        if tag == "td" and self.cell is not None:
            self.row.append("".join(self.cell).strip())
            self.cell = None
        if tag == "tr" and self.row is not None:
            if self.row:
                self.rows.append(self.row)
            self.row = None
        if tag == "table":
            self.in_table = False


def fetch_category(category):
    request = urllib.request.Request(
        f"{SOURCE}?mcode={category}", headers={"User-Agent": "Mozip-Keyword-Catalog/1.0"}
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        html = response.read().decode("utf-8")
    parser = CodeTableParser()
    parser.feed(html)
    return parser


def parse_keywords(category, rows):
    if not rows:
        raise ValueError(f"분류 {category}: 코드표가 비어 있습니다")
    keywords = []
    seen_codes = set()
    category_names = set()
    for row in rows:
        if len(row) != 4 or not row[0].isdigit() or not row[2].isdigit():
            raise ValueError(f"분류 {category}: 코드표 열 구조가 변경됐습니다")
        category_code, category_name, code, name = row
        if int(category_code) != category or not category_name.strip() or not name.strip():
            raise ValueError(f"분류 {category}: 잘못된 분류 또는 빈 이름입니다")
        if len(category_name) > 50 or "\x00" in category_name or "\x00" in name:
            raise ValueError(f"분류 {category}: DB에 저장할 수 없는 이름입니다")
        if len(name) > 20:
            raise ValueError(f"분류 {category}, 코드 {code}: 키워드 입력 제한 20자를 넘습니다")
        if int(code) in seen_codes:
            raise ValueError(f"분류 {category}: 직무 코드 {code}가 중복됐습니다")
        seen_codes.add(int(code))
        category_names.add(category_name)
        keywords.append({
            "categoryCode": category,
            "categoryName": category_name,
            "code": int(code),
            "name": name,
        })
    if len(category_names) != 1:
        raise ValueError(f"분류 {category}: 직무명이 일치하지 않습니다")
    return keywords


def crawl(fetch=fetch_category):
    first = fetch(2)
    if len(first.categories) < 21 or 2 not in first.categories:
        raise ValueError("전체 분류 링크를 찾지 못했습니다. 기존 데이터는 유지합니다")
    keywords = []
    for category in sorted(first.categories):
        table = first if category == 2 else fetch(category)
        keywords.extend(parse_keywords(category, table.rows))
    keywords.sort(key=lambda keyword: (keyword["categoryCode"], keyword["code"]))
    return {
        "source": SOURCE,
        "retrievedAt": datetime.datetime.now(datetime.timezone.utc).date().isoformat(),
        "categoryCount": len(first.categories),
        "keywords": keywords,
    }


def write_catalog(path, catalog):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def render_seed_sql(catalog):
    # 코드로 upsert하여 재적재해도 ID와 기존 단체의 자유 입력 키워드를 유지함
    def literal(value):
        return "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'"

    categories = {row["categoryCode"]: row["categoryName"] for row in catalog["keywords"]}
    category_values = ",\n".join(
        f"    ({code}, {literal(name)}, now(), now())" for code, name in sorted(categories.items())
    )
    keyword_values = ",\n".join(
        f"    ({row['categoryCode']}, {row['code']}, {literal(row['name'])})"
        for row in sorted(catalog["keywords"], key=lambda row: (row["categoryCode"], row["code"]))
    )
    return f"""-- Source: {SOURCE}
-- Retrieved: {catalog['retrievedAt']}; categories: {len(categories)}; mappings: {len(catalog['keywords'])}
insert into job_categories (code, name, created_at, updated_at) values
{category_values}
on conflict (code) do update set name = excluded.name, updated_at = now()
where job_categories.name is distinct from excluded.name;

insert into job_keywords (category_id, code, keyword, created_at, updated_at)
select c.id, v.code, v.keyword, now(), now()
from (values
{keyword_values}
) as v(category_code, code, keyword)
join job_categories c on c.code = v.category_code
on conflict (category_id, code) do update set keyword = excluded.keyword, updated_at = now()
where job_keywords.keyword is distinct from excluded.keyword;
"""


def write_seed_sql(path, catalog):
    content = f"-- {path.name}\n-- 사람인 직무 코드표의 추가/명칭 변경을 반영한다.\n\n" + render_seed_sql(catalog)
    path.parent.mkdir(parents=True, exist_ok=True)
    # 적용된 DDL을 덮어쓰지 않도록 항상 새 파일만 생성함
    with path.open("x", encoding="utf-8", newline="\n") as output:
        output.write(content)


def main():
    parser = argparse.ArgumentParser(description="사람인 전체 직무 코드표를 자동완성 데이터로 수집")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--sql-output", type=Path, help="새 이슈 번호의 적재 SQL 경로 (기존 파일 덮어쓰기 금지)")
    args = parser.parse_args()
    if args.sql_output and args.sql_output.exists():
        parser.error("SQL 파일이 이미 있습니다. 새 이슈 번호의 경로를 사용하세요")
    catalog = crawl()
    # 모든 분류 수집과 검증을 마친 뒤에만 이전 파일을 교체함
    if args.sql_output:
        write_seed_sql(args.sql_output, catalog)
    write_catalog(args.output, catalog)
    unique_names = {keyword["name"].lower() for keyword in catalog["keywords"]}
    print(f"{catalog['categoryCount']} categories, {len(catalog['keywords'])} mappings, "
          f"{len(unique_names)} unique keywords -> {args.output}")


if __name__ == "__main__":
    main()
