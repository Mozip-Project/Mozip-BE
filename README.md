# Mozip-BE

대학 동아리, 학회, 학생회 모집 플랫폼 **Mozip**의 백엔드 저장소입니다.

- 서비스: https://mo-zip.com
- API: https://api.mo-zip.com (개발 서버 https://api-dev.mo-zip.com)

## 서비스 소개

Mozip은 대학 동아리, 학회, 학생회의 모집 공고를 한곳에 모으고, 운영진이 서류 접수부터 면접과 결과 안내까지 Mozip 안에서 처리할 수 있게 만든 서비스입니다.

**지원자**
- 학교 인증 후 공고를 검색하고 스크랩합니다
- 공고별 질문에 답하고 임시 저장하며 지원서를 제출합니다
- 서류와 최종 결과, 공지를 앱 안의 알림과 메일로 받습니다

**운영진**
- 단체를 만들고 팀과 멤버, 초대, 대표 위임으로 운영진을 관리합니다
- 포지션, 질문, 면접 가능 시간을 넣어 모집 공고를 만들고 지난 공고를 복사해 다시 씁니다
- 평가자를 배정해 서류와 면접을 점수와 의견으로 평가합니다
- 면접 시간표를 자동으로 짜고 고친 뒤 확정합니다
- 합격, 불합격 안내와 공지를 지원자에게 한 번에 보냅니다

<!-- TODO: 보고서의 문제 정의, 핵심 가치 문단으로 보강 -->

## 기술 스택

| 분류 | 사용 기술 |
|---|---|
| Language / Framework | Java 21, Spring Boot 4.2, Spring Data JPA, Spring Security |
| API | GraphQL (Spring for GraphQL), REST (인증, 헬스 체크), SSE |
| Database | PostgreSQL + pgvector, Redis (캐시, 인증, Pub/Sub, Streams) |
| Infra | Kubernetes v1.34 (kubeadm, VM 3대), Traefik, cert-manager, AWS S3, AWS SES |
| CI / CD | GitHub Actions, GHCR, Kustomize, Argo CD |
| Monitoring | Grafana Alloy, Loki, Prometheus, Grafana, Discord 알림 |
| Test | JUnit 5, Testcontainers, k6 |

## 아키텍처

![Mozip 시스템 아키텍처](docs/images/architecture.png)

- **멀티 모듈** `common`(엔티티, 리포지토리, GraphQL 스키마), `api`(컨트롤러, 서비스, 인증), `worker`(메일, 이미지 변환 같은 비동기 작업)로 나눴습니다. api와 worker는 각각의 이미지로 배포합니다
- **GraphQL + REST** 화면마다 필요한 필드가 다른 조회는 GraphQL로, 쿠키를 다루는 인증과 헬스 체크는 REST로 제공합니다
- **비동기 발송** api가 Redis Streams에 작업을 넣고 worker가 처리합니다. 실패하면 재시도하고, 네 번 실패하면 DLQ로 옮깁니다. 같은 메일이 두 번 나가지 않도록 발송 상태를 기록합니다
- **Kubernetes** 컨트롤 플레인과 워커 노드를 VM에 직접 구성했습니다. 운영(`mozip`)과 개발(`mozip-dev`) namespace를 나누고 HPA로 api 파드 수를 조절합니다. DB와 Redis는 클러스터 밖 VM에 두고 운영과 개발 DB를 분리합니다
- **GitOps** `develop`에 머지하면 GitHub Actions가 이미지를 빌드해 GHCR에 올리고 Kustomize 이미지 태그를 갱신합니다. Argo CD가 이를 감지해 클러스터에 반영하고, 배포 후 검증 Job이 HTTPS와 공개 API 응답을 확인합니다

## ERD

![Mozip ERD](docs/images/erd.png)

JPA 엔티티 36개를 도메인별로 묶었습니다. 사용자·학교·결제, 단체, 모집 공고, 지원·평가, 면접, 메시지·알림 여섯 묶음이고, 주황색 테두리가 각 도메인의 중심 테이블입니다.

## 성능과 안정성

- 로컬 k6 측정에서 공고 검색, 지원서 임시 저장, 서류 평가 목록을 VU 30까지 요청 29,246건 보냈고 오류는 0건이었습니다. 공고 검색 p95는 28.87ms입니다 ([측정 근거](docs/performance/README.md))
- 공고 제목 검색에 trigram 인덱스를 추가해 순차 스캔을 인덱스 스캔으로 바꿨습니다
- 로그인 시도 횟수 제한(Redis Lua)과 GraphQL 쿼리 깊이·복잡도 상한을 두었습니다 ([운영 절차](docs/operations/reliability.md))

## 실행

Docker Desktop을 켠 뒤 실행합니다. `compose.yaml`의 PostgreSQL과 Redis가 같이 뜹니다.

```shell
./gradlew :api:bootRun
```

- Swagger `http://localhost:8080/swagger-ui.html`
- GraphiQL `http://localhost:8080/graphiql`

테스트는 Testcontainers를 쓰므로 Docker가 켜져 있어야 합니다.

```shell
./gradlew build
```

## 문서

- [`AGENTS.md`](AGENTS.md) 모듈 구조, 빌드와 테스트 명령, 규칙 읽기 순서. 사람과 AI 코딩 도구가 같이 읽는 진입점
- [`docs/agent/rules/`](docs/agent/rules/) 코드, 에러, GraphQL, DB, Git, 테스트 규칙
- [`docs/agent/references/`](docs/agent/references/) A/B 도메인 경계, 에러 코드 표
- [`docs/agent/decisions/`](docs/agent/decisions/) 구조와 규칙을 그렇게 정한 이유
- [`db/README.md`](db/README.md) DDL 파일 관리
- [`tools/api-mcp/README.md`](tools/api-mcp/README.md) Swagger/GraphQL MCP와 Claude 기반 디스코드 개발용 봇
