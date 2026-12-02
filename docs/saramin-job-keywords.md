# 직무 키워드 자동완성

단체 프로필의 `keywordSuggestions(prefix)`는 승인된 단체가 등록한 인기 키워드를 먼저 반환하고, 부족한 후보를 사람인 직무 키워드로 채운다. 결과는 대소문자를 무시해 중복을 제거하고 최대 10개를 반환한다. 선택한 키워드는 기존 `updateOrganization`의 `keywords`에 문자열로 저장한다.

직무 후보는 앞뒤 공백을 제거하고 대소문자를 무시해 **키워드명 접두어**로 검색하며 사전순으로 반환한다. 기존 단체 키워드는 기존 접두 검색과 사용 횟수 순서를 유지한다. 빈 접두어와 20자를 넘는 접두어는 빈 목록이다. 코드나 상위 직무명으로 검색하는 별도 API는 추가하지 않는다.

```graphql
query {
  it: keywordSuggestions(prefix: "백엔드")
  medical: keywordSuggestions(prefix: "간호")
  english: keywordSuggestions(prefix: "java")
}
```

단체에 해당 키워드를 등록한 이력이 없어도 `백엔드/서버개발`, `간호사`, `Java`, `Javascript` 같은 후보가 나온다. 기존 응답 형태인 `[String!]!`과 로그인 요구는 유지된다.

## 데이터

- 출처: [사람인 직무/직업 코드표](https://oapi.saramin.co.kr/guide/code-table5?mcode=2)
- 수집일: 2026-12-02 (UTC)
- 전체 21개 분류, 코드 매핑 2,178개, 서로 다른 키워드명 2,015개
- 수집 원본: `tools/saramin-keywords/data/saramin-job-keywords.json` (검토/재현용이며 앱에 포함하지 않음)
- 테이블 생성과 초기 적재: `db/ddl/187_job_keyword_catalog.sql`
- 원본의 `직무 상위 코드 → 직무명 → 직무 코드 → 직무 키워드명`을 각각 `categoryCode`, `categoryName`, `code`, `name`으로 보관한다.

분류가 다르면 같은 키워드명도 원본 데이터에 남겨 두고 추천할 때만 합친다. 현재 가장 긴 키워드명은 14자로 기존 20자 입력 제한 안에 들어온다. 원본 표기와 코드를 보존하므로 별도 엑셀 파일을 손으로 정리할 필요가 없다.

## DB 구조와 적용

| 테이블 | 주요 컬럼 | 제약 |
| --- | --- | --- |
| `job_categories` | `id`, `code` (직무 상위 코드), `name` (직무명) | `code` 유일 |
| `job_keywords` | `id`, `category_id`, `code` (직무 코드), `keyword` (키워드명) | 분류 FK, `(category_id, code)` 유일 |

두 테이블 모두 생성/수정 시각을 보관한다. 키워드명은 기존 입력 제한과 같은 `varchar(20)`이다. `lower(keyword) text_pattern_ops` 인덱스로 대소문자를 무시하는 접두 검색을 지원하며, 추천 쿼리는 이름으로 중복을 합친 뒤 DB에서 최대 10개만 가져온다. 이름 정렬은 `COLLATE "C"`로 고정하여 DB 로케일에 따라 한글 후보 순서가 달라지지 않게 한다.

자동완성 요청은 DB를 조회한다. DB에 적재한 변경은 앱을 재시작하지 않아도 반영된다. 검색 요청이나 앱 시작 시 사람인 서버를 호출하지 않으며, 채용 공고 API의 승인이나 access-key도 사용하지 않는다. 사용자가 선택하거나 직접 입력한 태그는 기존 `organization_keywords`에 저장하고 직무 사전과 분리한다.

**API 배포 전에** 개발 DB `mozip_dev`, 운영 DB `mozip`에 각각 새 SQL을 적용해야 한다. 이 저장소의 DDL은 서버에 자동으로 실행되지 않는다. 해당 환경에 연결한 상태에서 아래처럼 한 트랜잭션으로 실행한다. 이미 실행한 baseline이나 다른 기존 DDL은 다시 실행하지 않는다.

```bash
psql -X -v ON_ERROR_STOP=1 --single-transaction -d mozip_dev -f db/ddl/187_job_keyword_catalog.sql
psql -X -v ON_ERROR_STOP=1 --single-transaction -d mozip -f db/ddl/187_job_keyword_catalog.sql
```

적용 후 `job_categories` 21행, `job_keywords` 2,178행, `count(distinct lower(keyword))` 2,015개를 확인한다. 초기 SQL은 코드 기준 upsert이므로 다시 실행해도 중복 행을 만들지 않으며 ID와 생성 시각을 유지한다. 테스트에서는 PostgreSQL 컨테이너에 DDL과 초기 데이터를 실제로 적재하고 Hibernate 스키마 검증, 검색, 재적재를 확인한다.

## 갱신

저장소 루트에서 Python 3 표준 라이브러리만으로 실행한다.

```bash
python -X utf8 -B tools/saramin-keywords/crawl.py --sql-output db/ddl/새이슈번호_job_keyword_refresh.sql
python -X utf8 -B -m unittest discover -s tools/saramin-keywords -v
./gradlew :api:test --tests '*JobKeywordCatalogTest' --tests '*OrganizationServiceTest' --tests '*OrganizationGraphqlControllerTest'
```

시작 페이지의 모든 분류 링크를 따라가고, 코드 중복/빈 이름/분류 불일치/컬럼 길이 초과를 검증한 후에만 원본 파일을 교체하고 적재 SQL을 만든다. 페이지 구조가 바뀌거나 일부 수집이 실패하면 기존 파일을 유지한다. `--output <경로>`로 원본 파일 경로를 지정할 수 있다. `--sql-output`을 생략하면 원본 JSON만 수집하며 DB는 변경되지 않는다. SQL 생성은 기존 파일 덮어쓰기를 거부한다.

수집 후 JSON diff에서 삭제/추가/명칭 변경을 검토하고, 새 이슈 번호의 SQL을 PR로 올린다. 이미 develop에 반영된 `187_job_keyword_catalog.sql`은 수정하지 않는다. 생성 SQL은 추가/명칭 변경만 처리하며, 사라진 코드는 자동 삭제하지 않는다. 삭제나 분류 이동이 있으면 원본 diff를 확인해 새 SQL에 명시적으로 반영한다. 실제 변경에 맞춰 수집 현황과 테스트의 데이터 개수 검증도 갱신한다. 자동 주기 실행이나 DB 직접 접속은 크롤러에 포함하지 않는다.
