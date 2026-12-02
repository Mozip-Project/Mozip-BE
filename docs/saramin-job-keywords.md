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
- 파일: `api/src/main/resources/keywords/saramin-job-keywords.json`
- 원본의 `직무 상위 코드 → 직무명 → 직무 코드 → 직무 키워드명`을 각각 `categoryCode`, `categoryName`, `code`, `name`으로 보관한다.

분류가 다르면 같은 키워드명도 원본 데이터에 남겨 두고 추천할 때만 합친다. 현재 가장 긴 키워드명은 14자로 기존 20자 입력 제한 안에 들어온다. 원본 표기와 코드를 보존하므로 별도 엑셀 파일을 손으로 정리할 필요가 없다.

API 시작 시 포함된 JSON을 한 번 읽으며, 검색 요청이나 앱 시작 시 사람인 서버를 호출하지 않는다. 채용 공고 API의 승인이나 access-key도 사용하지 않는다. DB 스키마와 기존 단체 키워드는 변경하지 않는다.

## 갱신

저장소 루트에서 Python 3 표준 라이브러리만으로 실행한다.

```bash
python -X utf8 -B tools/saramin-keywords/crawl.py
python -X utf8 -B -m unittest discover -s tools/saramin-keywords -v
./gradlew :api:test --tests '*JobKeywordCatalogTest' --tests '*OrganizationServiceTest' --tests '*OrganizationGraphqlControllerTest'
```

시작 페이지의 모든 분류 링크를 따라가고, 코드 중복/빈 이름/분류 불일치/20자 초과를 검증한 후에만 파일을 교체한다. 페이지 구조가 바뀌거나 일부 수집이 실패하면 기존 파일을 유지한다. `--output <경로>`로 다른 파일에 수집할 수도 있다.

수집 후 JSON diff에서 삭제/추가/명칭 변경을 검토하고, 실제 변경에 맞춰 이 문서의 수집 현황과 `JobKeywordCatalogTest`의 데이터 개수 검증을 갱신한다. 소스는 코드나 분류가 바뀔 수 있음을 안내하므로 갱신 결과를 검토 후 배포한다. 자동 주기 실행은 하지 않는다.
