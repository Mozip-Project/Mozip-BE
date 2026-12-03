# 성능 측정 근거 (#212)

2026-12-03 로컬에서 실제 HTTP 요청 **29,246건**, 9개 조합을 실행했다. 모든 조합에서 HTTP 실패와 GraphQL `errors` 비율은 0%였다. 운영 서버 수용량이나 장시간 안정성을 입증하는 결과는 아니다.

## 환경과 방법

- Windows / Java 21, Spring Boot 4.2.0, PostgreSQL 17(pgvector), Redis 7.4, Docker Desktop.
- API JVM 최대 힙 768MiB, `ActiveProcessorCount=2`, Hikari 최대 10개. CPU 수 옵션은 OS의 CPU 할당량 제한과 다르다.
- 공고 3,002건, 평가 공고 지원서 500건, 독립 합성 사용자 100명. 외부 메일/SMS/S3 호출 없음.
- 각 작업 5초 예열 후 VU 1/10/30, 각 30초, 순차 실행. 요청마다 100ms 대기. 세 기능을 동시에 섞은 부하는 아니다.
- 로그인 대신 합성 사용자의 정상 JWT 쿠키를 발급해 인증·인가를 거친다. 저장은 VU별 다른 계정으로 기존 초안과 답변을 갱신한다. 평가는 50페이지를 순회한다.
- 요청 시간 p95/p99는 k6 `operation_duration`, 오류는 HTTP 상태와 GraphQL 응답 본문을 함께 검사한다.
- 이 HTTP 측정은 새 trigram 인덱스 적용 전의 기준선이다. 인덱스 개선 효과는 아래 SQL 단위 비교로 별도 측정했다.

## 처리량과 지연

| 작업 | VU | 요청/초 | p95(ms) | p99(ms) | 오류율 |
|---|---:|---:|---:|---:|---:|
| 공고 검색 | 1 | 8.70 | 19.05 | 22.84 | 0% |
| 공고 검색 | 10 | 86.64 | 26.25 | 32.23 | 0% |
| 공고 검색 | 30 | 258.84 | 28.87 | 39.61 | 0% |
| 지원서 임시 저장 | 1 | 8.83 | 16.90 | 22.70 | 0% |
| 지원서 임시 저장 | 10 | 87.98 | 17.19 | 28.42 | 0% |
| 지원서 임시 저장 | 30 | 264.32 | 20.53 | 31.27 | 0% |
| 서류 평가 목록 | 1 | 8.43 | 22.87 | 25.09 | 0% |
| 서류 평가 목록 | 10 | 76.44 | 38.80 | 47.64 | 0% |
| 서류 평가 목록 | 30 | 171.88 | 88.23 | 93.18 | 0% |

평가 조회는 동시성 증가 때 지연이 가장 크게 늘었다. 30 VU에서 Hikari 사용 연결 10개와 대기 요청 최대 20개가 함께 관측됐다. 검색 30 VU에서도 대기 최대 9개가 관측됐다. 연결 풀 경쟁이 다음 분석 후보지만, 풀 크기를 바꾼 대조 실험은 아직 하지 않았다. 운영 DB의 연결 한도와 쿼리 점유 시간을 확인한 뒤 조정한다. 현재 측정만으로 캐시가 필요하다고 결론 내리지 않는다.

[원본 요약](results/2026-12-03/summary.json), [자원 샘플 요약](results/2026-12-03/resource-summary.json). 같은 폴더에 각 k6 원본 JSON과 2초 간격 Prometheus 샘플을 보관했다. 짧은 샘플 간격 사이의 순간 최고치는 놓칠 수 있다. 합성 JWT가 들어 있는 fixture 파일은 gitignore이며 보고서에 포함하지 않는다.

## 검색 실행계획

실제 `PostingSpecifications.keyword`의 `%키워드%` 조건과 `PostingSort.LATEST`의 `bumped_at desc, id desc` 정렬을 사용했다. 같은 DB 연결·데이터에서 각 1회 예열 뒤 10회 측정했다.

| SQL | 인덱스 전 중앙값 | 인덱스 후 중앙값 |
|---|---:|---:|
| 목록 20개 | 0.1835ms | 0.0505ms |
| 전체 일치 건수 | 0.1790ms | 0.0340ms |

순차 스캔이 trigram bitmap index scan으로 바뀌었다. 인덱스 크기는 180,224바이트(176KiB)였다. 절대 절감 시간은 작으며, 이것만으로 HTTP 응답이 같은 비율로 빨라진다고 주장하지 않는다. 짧거나 일치 비율이 높은 검색어는 효과가 다를 수 있다. GIN 인덱스에는 추가 저장 공간과 제목 수정 비용이 생긴다.

[EXPLAIN ANALYZE/BUFFERS 원본](results/2026-12-03/explain.json), [신규 DDL](../../db/ddl/212_postings_title_trigram.sql). 측정 도구는 일회용 Testcontainers DB만 대상으로 하고 비교용 인덱스 변경은 rollback한다.

## 재현

Docker와 Java 21, k6가 필요하다. 저장소 루트에서 다음 서버를 띄운다. 기존 환경별 설정 파일 대신 공개된 전용 합성 설정을 사용한다.

```shell
./gradlew :api:performanceServer
```

`PERFORMANCE_READY`를 확인한 뒤 다른 터미널에서:

```shell
python tools/performance/run.py
python -m pip install -r tools/ddl/requirements.txt
python tools/performance/explain.py --container <이 실행에서 생성된 PostgreSQL 컨테이너 ID>
```

`run.py --vus 1 10 30 --duration 30s`로 조건을 지정한다. 스크립트는 `127.0.0.1`만 허용한다. 종료하면 Testcontainers가 DB와 Redis를 정리한다. 새로운 실행은 DDL의 인덱스가 적용된 상태이므로 이 문서의 HTTP 기준선과 조건을 구분해서 기록한다.

## N+1 및 커버리지

`DocEvaluationQueryCountTest`는 서로 다른 연관 객체를 가진 데이터 1개/8개를 실제 HTTP로 조회해 SQL 수가 일정한지 검증한다. 기존 측정은 목록 22/22, 칩 22/22, 취합 23/23, 공고 카드 5/5였다. 정확한 이번 재실행 결과는 테스트 로그와 [검증 요약](verification.md)에 남긴다.

`./gradlew build`는 모듈별 `build/reports/jacoco/test`에 HTML/XML을 생성한다. 서비스별 커버리지를 별도로 보며 DTO/설정의 총합을 핵심 로직 커버리지로 제시하지 않는다. 메일 흐름은 실제 Redis와 가짜 발송기를 사용한 `WorkerRuntimeTest`, `WorkerDeliveryIntegrationTest`로 검증한다. 실제 SES/SOLAPI 전달 성공률은 별도 운영 자료가 필요하다.

추가 운영 검증: 배포 후 15~30분 혼합 부하, 최대 부하와 회복, DB 규모 증가, worker 롤링 중 재처리, 외부 제공자 오류, 실제 인프라의 CPU 제한·네트워크 지연. 아직 실행하지 않은 결과를 이 측정에 포함하지 않는다.
