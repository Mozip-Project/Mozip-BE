# 성능·요청 제한·worker·배포 적용 절차 (#211)

성능 측정 자료와 요청 제한, 발송 내구성, 배포 검증의 적용·복구 절차다. 세부 이슈: #212 성능, #213 worker/장애, #214 요청 제한, #215 CI/DDL.

## 적용 순서

1. `tools/ddl/verify_upgrade.py`의 기준 커밋을 정하고 검증한다. 운영 DB는 기존 스키마와 비교 후 일치할 때만 이력을 등록하고 신규 `212_postings_title_trigram.sql`을 수동 적용한다. 자세한 명령은 `db/README.md`.
2. worker 이미지를 먼저 배포한다. `sync-wave: -1`이고 ConfigMap은 -2다. 새 worker는 기존 Pub/Sub도 전환 기간에 수신한다. API가 모두 새 버전이 될 때까지 worker 수는 1개로 유지한다.
3. API를 배포한다. 새 API는 일반 메일과 인증 메일·문자 모두 Streams로 발행한다. API/worker의 Redis 접속 대상은 환경별로 일치해야 한다.
4. 이전 API 파드가 모두 종료된 뒤 `WORKER_LEGACY_PUBSUB_ENABLED=false`로 worker를 다시 배포한다. 이후 worker 증설과 롤링을 진행한다. 이전 API로 되돌릴 때는 먼저 legacy 수신을 다시 켠다.
5. ArgoCD의 `mozip-deployment-verify` Sync Job이 기대 이미지, 전체 replica/generation/ready/available 수, HTTPS, 공개 공고 조회, 운영의 비로그인 접근 거부를 검사한다. 개발 환경은 의도적으로 인증 우회가 켜져 있어 마지막 검사는 운영 namespace에서만 한다.
6. 아래 Prometheus 설치와 대시보드 확인을 수행한다. 운영 부하는 측정 환경·시간·SLO를 정한 뒤 별도로 실행한다.

## 로그인 및 GraphQL 상한

로그인은 성공/실패 모두 5분 동안 계정 10회, IP 60회까지 허용한다. Redis Lua가 두 조건을 원자적으로 검사한다. 제한 시 `COMMON_429`, `Retry-After` 초를 반환한다. 계정 존재 여부와 무관하게 같은 기준이며, Redis 장애 때는 `AUTH_006`(503)으로 닫는다. 키에는 JWT 비밀키를 사용한 HMAC만 저장한다. 성공 시 카운터를 초기화하지 않는다.

`auth.login-limit.ip-attempts`, `account-attempts`, `window-seconds`, `trusted-proxies`로 조정한다. 기본 신뢰 프록시는 없다. 현재 K8s 설정은 확인한 Flannel Pod CIDR `10.244.0.0/16`을 신뢰하며 Tomcat의 NATIVE Forwarded 변환에도 같은 범위를 지정한다. HTTPS scheme도 보존한다. Traefik이 실제 peer를 추가한 X-Forwarded-For의 오른쪽부터 판별하며, 서블릿이 이미 클라이언트 주소로 변환했다면 헤더를 다시 신뢰하지 않는다. Pod 네트워크의 모든 워크로드를 신뢰할 수 있어야 하며, 네트워크/CNI 변경 시 두 범위를 함께 재검토한다. 임의 외부 클라이언트의 전달 헤더는 신뢰하지 않는다.

| `graphql.limits` | 기본값 |
|---|---:|
| `depth` | 12 |
| `aliases` | 30 |
| `fields` | fragment를 펼친 필드 1,000개 |
| `complexity` | 20,000 |
| `document-characters` | 65,536자 |

목록은 기본 10배, `size/first/limit`이 있으면 해당 값을 복잡도에 반영한다. fragment 순회도 상한을 둔다. 초과 시 resolver 실행 전 `COMMON_400`, `QUERY_LIMIT_*` reason으로 거부한다. 필드 가중치는 실제 반환 건수의 정확한 예측이 아니므로 무페이지 목록의 크기 제한·쿼리별 SLO는 계속 점검해야 한다. JSON 전체 전송 크기나 IP별 전체 GraphQL RPS 제한을 이 기능이 대신하지 않는다.

## worker 장애와 재처리

- 그룹은 `worker` 하나, consumer는 호스트명+실행 UUID. 60초 이상 pending을 그룹 전체에서 100개씩 순회해 회수한다. 최초 전달 포함 4회 뒤 DLQ로 격리한다.
- 발송 전 상태를 기록하고, 발송 성공 상태/ACK/XDEL은 Lua로 묶는다. 동일 전달 ID의 SENT/DEAD 상태는 7일 동안 재발송을 막는다.
- 외부 제공자 timeout 등으로 결과가 불확실하면 SENDING 상태를 남기고 120초 이후 `DELIVERY_UNCERTAIN`으로 격리한다. SES 429처럼 접수 전 거부가 명확할 때만 자동 재발송한다. SES SDK의 내부 자동 재시도도 끄고 요청 30초/시도 10초 상한을 둔다.
- DLQ의 `deliveryId`, `sourceId`, `failureReason`으로 제공자 기록을 대조한 뒤 재처리 여부를 결정한다. 불확실한 작업을 일괄 재발송하지 않는다. 7일이 지난 ID도 같은 원칙으로 확인한다. DLQ는 자동 삭제하지 않으므로 용량과 보존 정책을 운영자가 관리한다.
- 큐/상태 Lua는 현재 단일 Redis용이다. Redis Cluster 전환 시 같은 hash slot 설계가 필요하다. AOF, 영속 디스크, `noeviction`, 백업 상태를 적용 전에 확인해야 한다. 이 변경만으로 Redis 자체 장애에서 데이터 보존이 보장되지는 않는다.
- 병합된 #200/#216의 결과 안내 DB 상태와 SES 속도 제한을 유지한다. 결과 메일은 DB 전달 ID를 보존하고 DB SUCCESS가 기록됐으면 ACK 재처리에서도 보내지 않는다. 실패 상태를 DB에 기록한 뒤 DLQ/ACK하므로 DB 장애 시 pending에서 다시 회수한다. 불확실한 결과는 FAILED 사유에 제공자 확인 필요를 남긴다. #201 알림 생성은 별도 기능이다.

## 메트릭과 단일 노드 한계

API/worker는 관리 포트 9090으로 Prometheus를 노출한다. 서비스 Ingress는 8080만 연결한다. 관리 포트를 외부 NodePort/Ingress로 열지 않는다. CPU/JVM/GC, HTTP 히스토그램, HikariCP, worker backlog/pending/DLQ를 수집한다. 프로세스 CPU와 JVM 메모리이며 노드 전체 CPU/메모리와 같지 않다. HTTP 200 안의 GraphQL 오류는 k6 `operation_errors`와 Loki `errorCodes`로 별도 확인한다.

`k8s/infra/monitoring/prometheus.yaml`은 현재 로컬 PV 5Gi, 보존 7일/4GB, 최대 메모리 512Mi로 준비했다. worker 노드에 `/var/lib/mozip-monitoring/prometheus`를 미리 만들고 UID/GID 65534 쓰기 권한을 부여한 뒤 기존 `install.sh`를 실행한다. 이 작업은 기존 모니터링도 Helm 갱신하므로 변경 시점을 정해서 수행한다. Grafana `Mozip 성능과 작업 대기량`에서 데이터가 들어오는지 확인한다. 로컬 PV와 Grafana/Loki는 여전히 해당 노드에 의존한다.

API/worker의 특정 호스트 고정은 제거하고 hostname 기준 soft spread를 적용했다. API PDB는 자발적 중단 때 최소 1개를 유지한다. 스케줄 가능한 노드가 하나뿐이면 실제 노드 장애 격리는 생기지 않는다. PDB도 비자발적인 노드 장애를 막지 못한다.

단일 노드는 추가 VM/분산 저장소 비용을 줄이는 대신 API와 관측 도구가 함께 중단될 수 있다. 허용 중단 시간/RPO는 아직 합의·복원 실측되지 않았다. 발표에서는 다중 파드와 다중 노드를 구분하고, 합의 전 RTO/RPO 수치를 보장값으로 제시하지 않는다. 외부 uptime 확인과 백업의 노드 밖 보관이 필요하다.

## DB 백업·복원 리허설

접속은 `PGSERVICE`/`PGPASSFILE` 등 서버의 기존 비밀 관리 경로를 사용한다. 암호를 명령행이나 문서에 넣지 않는다.

```shell
# 접속 서비스와 안전한 출력 경로를 운영 환경에서 지정한다.
pg_dump --format=custom --no-owner --file=/secure-backups/mozip.dump mozip
pg_restore --list /secure-backups/mozip.dump
# 별도 복원 DB에만 실행한다. 실제 운영 DB를 덮어쓰지 않는다.
createdb mozip_restore_rehearsal
pg_restore --exit-on-error --no-owner --dbname=mozip_restore_rehearsal /secure-backups/mozip.dump
```

덤프는 DB 노드 밖 암호화 저장소에 복제하고 접근 권한을 제한한다. 복원 DB에서 핵심 테이블 수·FK/unique 제약·DDL 이력 및 읽기 smoke를 확인하고 복원 소요 시간, 덤프 시각, 허용 데이터 손실 범위를 기록한다. 2026-12-03에는 개발·운영 DB의 custom-format 백업을 각각 만들고 별도 DB에 복원해 users/postings/applications 건수 일치를 확인했다. 개발 복원 0.477초, 운영 0.564초는 약 11MB DB의 단일 노드 실측이며 서비스 전체 RTO가 아니다. 백업은 DB 노드 안의 제한된 경로에 보관했고 외부 암호화 저장소 복제는 별도로 남아 있다.

## 배포 실패 대응

GitHub Release 성공은 이미지/매니페스트 게시 완료다. 해당 작업도 이제 전체 build/test 통과 후 게시한다. 배포 완료 판정은 ArgoCD Sync 검증 Job에 연결했다. Job 실패 시 자동 rollback은 하지 않는다. 로그는 실패 Job에 7일 보존된다.

현재 클러스터는 공인 IP로 되돌아오는 hairpin 경로가 동작하지 않는다. 검증 Job은 `traefik.traefik.svc.cluster.local`로 TCP 연결하되 공개 도메인의 Host/SNI와 인증서 검증을 유지한다. GitHub의 개발/운영 게시 작업도 공개 주소의 HTTPS/GraphQL을 외부에서 검사한다. 외부 검사는 공개 경로를, Argo Job은 기대 이미지의 전체 rollout과 기능을 확인한다. 지속적인 외부 uptime 감시는 별도 운영 항목이다.

`kubectl -n mozip logs job/mozip-deployment-verify`와 기존 `k8s/argocd/recover.py --context <운영-context>`로 상태를 확인한다. DDL 하위 호환을 확인하고 마지막 정상 이미지 태그로 Git 매니페스트를 되돌린 뒤 Sync 검증을 다시 통과시킨다. 호환되지 않는 DDL을 이미지 rollback으로 되돌렸다고 간주하지 않는다.

## 기존 DB 차이와 적용 기록

2026-12-03 실제 개발·운영 DB와 기존 34개 DDL로 만든 기준 스키마 사이에 기본값·제약·인덱스 차이가 확인돼 baseline 등록을 거부했다. 기존 이력을 임의로 완료 처리하지 않았고 #219에서 보정 DDL과 비교 정책을 추적한다. 신규 `212_postings_title_trigram.sql`은 백업·복원 확인 후 개발 → 운영에 트랜잭션으로 적용했고 두 인덱스의 valid/ready를 확인했다.

운영 Redis는 AOF를 활성화하고 everysec/noeviction 및 CONFIG REWRITE를 확인했다. 개발 Redis도 AOF/noeviction이며 두 환경의 AOF 기록/rewrite 상태는 정상이었다. 사용자별 최종 배포 기록 MD는 로컬 `local/reports/2026-12-03-performance-reliability/`에 보관한다.
