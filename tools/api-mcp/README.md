# Mozip API MCP와 디스코드 개발용 봇

Swagger의 OpenAPI 명세, GraphiQL 스키마와 저장소 코드로 API를 설명하고 조회한다. Claude Messages API가 MCP 도구를 선택하고, Discord `/mozip` 명령이 질문과 답변을 연결한다. 이슈: [#134](https://github.com/Mozip-Project/Mozip-BE/issues/134).

```mermaid
flowchart LR
    D[Discord /mozip] --> B[개발용 봇]
    B <--> C[Claude Messages API]
    B <-->|MCP stdio| M[MCP 서버]
    M --> O[OpenAPI /v3/api-docs]
    M --> G[GraphQL /graphql]
    M --> R[Git 커밋의 백엔드 코드와 문서]
```

`api`, `common`, `worker`와 독립적으로 실행하는 Node.js 도구다. Spring 서버의 배포 과정에 포함되지 않는다. Swagger UI와 GraphiQL HTML 화면을 크롤링하지 않고 그 화면이 사용하는 명세와 API에 연결한다.

## 빠른 시작

Node.js 24 이상이 필요하다. 저장소 루트에서 Mozip API를 `./gradlew :api:bootRun`으로 실행한 뒤 별도 터미널에서 진행한다.

```sh
cd tools/api-mcp
npm ci
cp .env.example .env
# PowerShell에서는 Copy-Item .env.example .env
npm run check
npm test
```

`npm test`는 먼저 TypeScript를 빌드한다. API와 Claude 응답을 로컬 HTTP 서버로 대체해 실제 MCP stdio 통신과 Anthropic SDK 요청을 검증한다. Docker, API 키, Discord 연결이나 유료 Claude 호출은 필요하지 않다. 테스트에는 실제 저장소 GraphQL SDL 로딩도 포함한다.

## 환경 변수

`.env`를 로컬에서 편집한다. 이 파일은 gitignore 대상이다.

| 변수 | 설명 |
|---|---|
| `MOZIP_API_BASE_URL` | 기본 `http://localhost:8080`. 경로 없는 HTTP(S) origin |
| `MOZIP_OPENAPI_PATH` | 기본 `/v3/api-docs` |
| `MOZIP_GRAPHQL_PATH` | 기본 `/graphql` |
| `MOZIP_GRAPHQL_SCHEMA_DIR` | 기본 공백: API introspection 사용. 비활성화된 환경에서는 `../../common/src/main/resources/graphql` 또는 절대 경로 |
| `MOZIP_ACCESS_TOKEN` | 선택. 개발용 계정의 `access_token` 쿠키 값만 입력. 공백이면 공개 API만 조회 |
| `MOZIP_REPOSITORY_ROOT` | 선택. 다른 Mozip Git 체크아웃의 절대 경로. 기본은 이 도구가 있는 저장소 |
| `ANTHROPIC_API_KEY` | Discord 봇에서 사용하는 Claude API 키 |
| `ANTHROPIC_MODEL` | 계정에서 호출 가능한 모델 ID. 예시 `claude-sonnet-5-5` |
| `DISCORD_BOT_TOKEN` | 별도 개발용 Discord 앱의 봇 토큰 |
| `DISCORD_APPLICATION_ID` | 해당 Discord 앱 ID |
| `DISCORD_GUILD_ID` | 봇을 사용할 서버 ID |
| `DISCORD_ALLOWED_USER_IDS` | 쉼표로 구분한 허용 사용자 ID, 한 명 이상 필수 |
| `DISCORD_ALLOWED_CHANNEL_IDS` | 선택. 허용 채널 ID 목록. 공백이면 지정 서버의 모든 채널 |

MCP 서버만 실행할 때는 `MOZIP_*` 설정만 사용한다. Discord 명령 등록에는 `DISCORD_*` 설정만 필요하고, 봇 실행에는 Claude 설정도 필요하다. `.env` 수정 후에는 프로세스를 다시 시작한다.

설정된 Mozip 계정의 권한은 모든 허용 사용자가 공유한다. 개발 데이터와 개발용 계정을 사용한다. 질문, 조회한 API 데이터와 코드 발췌는 Claude API로 전달되며 답변은 Discord를 통해 전달된다. 토큰이 만료되면 로컬에서 새 값을 설정하고 봇을 재시작한다. 봇은 로그인, 토큰 재발급, 인증 우회를 수행하지 않는다.

## Discord 연결

이미 별도 개발용 봇 토큰이 있다면 `.env`의 `DISCORD_BOT_TOKEN`만 입력하고 `npm run build`, `npm run discord:setup`을 실행한다. Discord API에서 앱 ID, 단일 설치 서버, 앱 소유자(팀 앱은 팀 소유자)를 조회해 빈 설정을 채운다. 기존 허용 사용자 설정은 유지한다. 서버가 여러 개면 대상 서버 ID를 지정해야 하고, 아직 설치하지 않았다면 출력된 설치 링크로 테스트 서버에 추가한 후 다시 실행한다. 토큰을 발급하거나 Discord 계정으로 로그인하는 기능은 아니다.

1. [Discord Developer Portal](https://discord.com/developers/applications)에서 **개발용 앱을 별도로 생성**하고 Bot 토큰을 로컬 `.env`에 설정한다. 기존 단체 심사 앱은 `/api/discord/interactions` HTTP 콜백을 사용한다. 이번 봇은 Gateway로 명령을 받으므로 새 앱의 **Interactions Endpoint URL은 비워 둔다**.
2. Installation/OAuth2 설정에서 `bot`, `applications.commands` 범위로 테스트 서버에 설치한다. 관리자 권한이나 Message Content Intent는 필요하지 않다. 허용 사용자가 테스트 채널과 애플리케이션 명령을 사용할 수 있어야 한다.
3. Discord 개발자 모드를 켜고 서버, 본인 사용자, 필요하면 채널 ID를 복사해 `.env`에 입력한다. 앱 ID는 Developer Portal의 Application ID다.
4. `npm run build` 후 `npm run discord:register`로 해당 서버에 `/mozip`을 등록한다. 같은 이름의 명령만 생성/갱신하며 다른 명령은 유지한다. 등록 단계에서 봇 토큰과 앱 ID, 기존 HTTP 콜백 여부를 확인한다.
5. `npm run discord`를 실행하고 준비 완료 로그를 확인한다.
6. 서버에서 `/mozip question:health query로 서버 상태를 확인해 줘`를 실행한다. 응답은 실행한 사용자에게만 보인다.

질문 예시:

- `/mozip question:organization 조회에 필요한 인자와 반환 타입을 설명해 줘`
- `/mozip question:로그인 REST API의 요청과 실패 응답 명세를 알려 줘`
- `/mozip question:health query를 실행해 줘`
- `/mozip question:이 query를 실행하고 오류 code와 traceId를 설명해 줘: query { ... }`

각 질문은 독립적이다. 이전 채널 메시지나 대화 기록을 읽거나 저장하지 않는다. 서버 로그는 조회하지 않으며 명세, 코드, HTTP 상태 및 GraphQL 오류로 디버깅을 돕는다.

## 프론트 연동 질문과 코드 근거

`/mozip`의 `question`에 다음처럼 질문한다.

- `createOrganization에서 필수 입력값과 학생회/동아리별 검증 조건을 DTO와 서비스 코드로 설명해 줘`
- `savePostingDraft와 publishPosting의 검증 차이와 화면에서 표시할 오류를 알려줘`
- `organizationPostings 조회에 필요한 organizationId, 권한과 상태 필터를 알려줘`
- `submitApplication에서 제출이 막히는 조건과 프론트가 처리할 에러 코드를 알려줘`
- `로그인 후 GraphQL 요청에 인증을 어떻게 보내야 해? 쿠키 이름과 fetch 예제를 코드 근거로 알려줘`
- `GraphQL이 HTTP 200인데 errors가 있으면 어떻게 처리해야 해? code, reason, fieldErrors의 응답 예시를 알려줘`
- `DateTime 입력은 어떤 형식과 시간대를 사용해? 스키마와 변환 코드를 확인해 줘`
- `submitApplication은 누가 구현했어? 구현 기여자와 최근 수정자를 커밋 근거로 알려줘`

Claude는 관련 API 명세를 확인하고 코드 검색 → 필요한 파일의 줄 조회 순서로 근거를 확인한다. 답변에는 파일명/줄 번호와 해당 커밋의 GitHub 링크를 붙인다. 비공개 저장소 링크는 저장소 접근 권한이 있는 계정으로 열어야 한다.

특정 API 설명에는 구현 메서드의 Git 이력을 조회해 **구현 기여자(Git 이력)**, **최근 수정자**, 근거 커밋 링크도 포함한다. `git log -L`로 해당 줄의 변경을 추적하고 Git author와 `Co-authored-by` 이름을 사용한다. 같은 파일의 다른 API 작성자나 현재 담당자와 혼동하지 않는다. 최초 추적 변경은 확인 가능한 가장 오래된 변경이며 최초 구현자를 확정하는 자료는 아니다. squash/병합, 코드 이동·재작성 때문에 기여자가 누락될 수 있다. 조회는 최대 30개 변경이고, 한도를 넘거나 shallow clone이면 최초 추적 변경은 제공하지 않는다. 이메일이나 과거 패치는 반환하지 않는다.

코드 출처는 **로컬 체크아웃의 HEAD 커밋**이다. 미커밋 변경과 원격의 최신 커밋을 자동으로 읽지 않는다. 응답의 `revision`으로 어느 버전인지 확인할 수 있고, 배포 API의 명세와 다르면 두 출처를 구분한다. Git 명령을 실행할 수 있어야 하며 원격 GitHub 토큰은 필요하지 않다.

읽을 수 있는 범위는 `api/common/worker`의 Java 코드와 테스트, GraphQL SDL, `docs/agent`의 규칙/참고자료/결정 기록, DDL과 DB 설명, Gradle 빌드 파일이다. `.env`, `application-*.yml`, 인증키, `local/`, Git 내부 파일과 그 밖의 경로는 도구에서 차단한다. 커밋의 일반 파일만 읽으므로 작업 트리의 심볼릭 링크나 junction을 따라가지 않는다. 파일별 256KB, 읽기당 120줄/약 12,000자 제한을 적용한다.

## MCP 단독 사용

```sh
npm run build
npm run mcp
```

stdio 프로토콜을 사용하므로 시작 후 터미널에 채팅하는 방식은 아니다. MCP 호스트에는 다음 형태로 등록한다. 경로는 실제 저장소 위치의 **절대 경로**로 바꾼다. Windows에서는 `/` 또는 JSON의 `\\` 경로 구분자를 사용한다.

```json
{
  "mcpServers": {
    "mozip-api": {
      "command": "node",
      "args": ["/absolute/path/Mozip-BE/tools/api-mcp/dist/server.js"],
      "env": {
        "MOZIP_API_BASE_URL": "http://localhost:8080"
      }
    }
  }
}
```

호스트가 직접 `node`로 실행하면 `.env`는 자동 로드되지 않는다. 필요한 `MOZIP_*` 값을 호스트 환경 설정에 넣는다. 로컬 SDL을 사용할 때도 호스트 작업 폴더가 다를 수 있으므로 절대 경로를 지정한다. Discord 봇은 MCP 자식 프로세스에 Mozip 설정만 전달한다.

| MCP 도구 | 기능 |
|---|---|
| `list_rest_operations` | REST 작업 검색, 30개씩 `offset` 페이지 |
| `get_rest_operation` | HTTP 메서드와 경로로 요청/응답/오류/인증 명세 조회 |
| `get_openapi_reference` | `#/components/...` 참조 조회 |
| `list_graphql_fields` | Query/Mutation의 필드 검색, 20개씩 `offset` 페이지 |
| `get_graphql_type` | 입력/출력/enum 타입 SDL 조회 |
| `execute_graphql_query` | 검증한 query 하나 실행, variables와 operationName 지원 |
| `execute_rest_get` | 명세에 있는 GET 실행, 경로 인자와 쿼리 파라미터 지원 |
| `refresh_api_specs` | 배포 후 OpenAPI/GraphQL 명세 캐시 초기화 |
| `get_repository_info` | 코드 출처, 브랜치, 커밋과 조회 범위 확인 |
| `search_repository` | 코드 고정 문자열/파일명 검색, 디렉터리 필터와 20개씩 페이지 |
| `read_repository_file` | 코드/문서의 줄 조회와 커밋 고정 GitHub 링크 |
| `get_repository_authorship` | 메서드 줄 범위의 구현 기여자·최근 수정자·최초 추적 변경과 커밋 링크 |

GraphQL mutation/subscription, REST POST/PUT/PATCH/DELETE와 SSE는 실행하지 않는다. GraphQL은 HTTP 200이어도 `errors`가 있으면 MCP 오류로 전달하며 `code`, `reason`, `traceId`를 유지한다. OpenAPI 참조는 문서 내부 참조만 지원한다. 실행 요청은 고정한 API origin으로만 보내고 리다이렉트는 따르지 않는다.

## 제한과 문제 확인

- API 요청 제한 시간 15초, 원본 JSON 응답 최대 2MB, 도구 출력 약 20,000자. 출력이 잘리면 검색/필드/페이지 범위를 좁힌다.
- GraphQL query는 12,000자, 파싱 토큰 4,000개, 선택 깊이 12, 확장된 선택 300개까지 지원한다. 데이터 페이지 크기는 백엔드 검증도 적용된다.
- 질문당 Claude 요청 최대 6회, 도구 실행 최대 12회, 처리 시간 120초. 전체 동시 요청 3개, 사용자당 15초 간격이며 처리 중인 같은 사용자의 요청은 거부한다.
- Claude 응답당 최대 4,096토큰을 허용한다. 길이 제한에 도달하면 생성된 설명과 중단 안내를 함께 전달하며, 잘린 도구 요청은 실행하지 않는다.
- Discord 응답은 최대 약 9,000자이며 비공개 메시지로 나눈다. 자동 멘션은 비활성화한다.
- `COMMON_401`/`AUTH_002`/`AUTH_003`: 인증이 필요한 필드이거나 개발용 토큰이 만료됐는지 확인한다.
- introspection 실패: dev/local API 주소인지 확인한다. 운영의 introspection 제한은 해제하지 않고 필요하면 로컬 SDL을 지정한다. 이 경우 명세 응답에 저장소 출처를 표시하며 실행은 계속 설정한 API로 전송한다.
- `/mozip`이 보이지 않음: 앱 ID/서버 ID/서버 설치 및 등록 명령 실행을 확인한다.
- 명령이 응답하지 않음: 봇 프로세스 실행과 Gateway 연결, 새 앱의 Interactions Endpoint URL이 비어 있는지 확인한다.
- 로컬 테스트 통과는 실제 Discord/Claude 계정 연결 성공을 뜻하지 않는다. 실제 연결은 위 Discord 절차의 마지막 명령으로 확인한다.

구현 참고: [MCP TypeScript SDK 서버](https://ts.sdk.modelcontextprotocol.io/server), [Claude 도구 호출 처리](https://platform.claude.com/docs/en/agents-and-tools/tool-use/handle-tool-calls), [Discord 상호작용 응답](https://docs.discord.com/developers/interactions/receiving-and-responding).
