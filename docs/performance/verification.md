# 검증 요약

2026-12-03, `./gradlew build` 전체 성공(5분 5초).

| 모듈 | 테스트 | 실패/오류/건너뜀 |
|---|---:|---|
| api | 864 | 0/0/0 |
| common | 70 | 0/0/0 |
| worker | 22 | 0/0/0 |

합계 956개. 핵심 서비스의 JaCoCo 결과:

| 서비스 | 라인 커버리지 | 분기 커버리지 |
|---|---:|---:|
| PostingService | 97.7% (377/386) | 86.3% (252/292) |
| ApplicationService | 92.6% (237/256) | 88.4% (198/224) |
| DocEvaluationSummaryService | 99.3% (143/144) | 95.1% (58/61) |
| DocEvaluationService | 98.1% (158/161) | 98.7% (75/76) |
| AuthService | 93.0% (80/86) | 81.2% (26/32) |

[기계 판독용 수치](results/2026-12-03/verification.json). 커버리지는 실행한 분기 범위를 나타내며 정확성이나 실제 외부 제공자 성공률을 보장하지 않는다.

- N+1: 서류 목록 22/22, 칩 22/22, 취합 23/23, 공고 카드 5/5. 1개와 8개의 서로 다른 연관 데이터에서 동일.
- 실제 Redis: worker 중단 중 적재, 소비자 간 분배, 중복 전달 ID, 불확실한 발송 격리, 명시적 거부 재시도, 인증 만료, 죽은 consumer 회수.
- WorkerRuntimeTest: 실제 Spring/Redis 리스너에서 가짜 발송기까지 전달하고 관리 포트 Prometheus HTTP 200 확인.
- 로그인 HTTP 429/Retry-After, IP/계정 공유 한도, 기간 만료, 위조 forwarded 헤더 방어, GraphQL 깊이/fragment alias/변수 복잡도 검증.
- 배포/복구 Python 테스트 14개 통과. dev/prod Kustomize 렌더링 및 Job 기대 이미지 일치 확인.
- DDL Python 테스트 4개 통과: 스키마 불일치 baseline 거부, 체크섬 오류, 실제 DB에서 SQL 실패 시 DDL과 이력 rollback 확인.
- 기존 DDL 34개 불변 + 신규 1개 업그레이드: 신규 생성과 업그레이드 스키마 동일.
- Prometheus v3.5.0 promtool 구성 검사 성공. 실제 클러스터 설치와 ArgoCD hook 실행은 아직 수행하지 않음.
