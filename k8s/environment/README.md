# 개발/운영 외부 설정 점검과 복구

이슈 #204에서 확인한 S3 CORS, 공유 Discord 봇의 콜백, 메일 공급자, 인증 우회, 지원 유일성 제약 차이를 다룬다. SMS 설정은 #202/#203, 결과/공지 실제 발송은 #200/#201에서 관리한다.

저장소 변경과 외부 서비스 적용은 별개다. PR을 머지해도 S3, Discord, DB는 자동으로 변경되지 않는다. 아래 외부 적용 단계와 검증이 끝나야 운영 장애가 해소된다.

## 저장소 변경 배포

- 운영 ConfigMap의 `MAIL_PROVIDER=ses`를 실제 사용 중인 값에 맞춘다.
- API와 worker의 `env.valueFrom.configMapKeyRef`로 메일 공급자를 명시한다. `env`는 `envFrom`보다 우선하므로 Secret에 남은 같은 키가 값을 바꾸지 못한다. SES 자격 증명은 기존 Secret을 사용한다.
- Deployment 템플릿이 바뀌므로 ArgoCD 동기화 후 두 Deployment의 새 파드가 준비됐는지 확인한다. 이후 공급자 값만 바꾸는 경우에는 ConfigMap의 환경변수가 기존 파드에 갱신되지 않으므로 별도 rollout이 필요하다.
- Secret의 `MAIL_PROVIDER`는 더 이상 필요하지 않다. 제거는 별도 운영 정리이며 이 도구는 Secret을 수정하지 않는다.

## 읽기 전용 확인

Python 3.10 이상, `kubectl`과 명시적인 클러스터 context가 필요하다. 저장소 루트에서 실행한다.

```bash
python3 -B k8s/environment/check.py check --environment prod --context kubernetes-admin@kubernetes
python3 -B k8s/environment/check.py check --environment dev --context kubernetes-admin@kubernetes
```

기본 동작은 S3 OPTIONS, Discord 앱 조회, ConfigMap/Deployment/파드 조회, GraphQL `me` 조회다. 파일 업로드, 단체 심사, 문자/메일 발송은 수행하지 않는다. 문제가 있거나 검사에 실패하면 종료 코드 1이다. DB는 아래 SQL로 따로 검사한다.

S3만 검사할 때는 AWS 자격 증명이나 kubectl이 필요 없다.

```bash
python3 -B k8s/environment/check.py s3 --environment prod
```

클러스터 내부에서 공개 API 도메인에 연결할 수 없는 경우 인증 검사는 외부에서 실행한다. 연결 실패도 점검 실패로 표시하며 통과로 간주하지 않는다. `auth`는 kubectl과 자격 증명 없이 실행할 수 있다.

```bash
python3 -B k8s/environment/check.py auth --environment prod
python3 -B k8s/environment/check.py auth --environment dev
```

전체 점검은 SMS 및 알림 실제 배달 성공을 검증하는 도구가 아니다. GraphQL은 HTTP 200이어도 `errors[].extensions.code`와 사용자 데이터 유무를 함께 검사한다.

## 운영 S3 CORS 적용

`s3-cors-prod.json`은 운영 사이트 두 origin에 PUT/GET/HEAD와 요청 헤더를 허용한다. 버킷의 공개 접근 차단이나 IAM 정책은 변경하지 않으며 파일 접근은 기존 presigned URL을 사용한다. localhost는 개발 버킷을 사용한다.

AWS CLI에 대상 버킷의 CORS 조회/변경 권한을 가진 자격 증명을 준비한 뒤 실제 AWS 계정 ID를 지정한다. 예시는 Bash 기준이며 백업 경로는 저장소 밖의 새 파일로 지정한다.

```bash
python3 -B k8s/environment/check.py s3 --environment prod --apply \
  --account-id "$MOZIP_AWS_ACCOUNT_ID" --backup /tmp/mozip-prod-cors-before-204.json
```

현재 CORS를 먼저 백업하고 선언 전체를 적용한 뒤 두 사이트 origin의 PUT/GET/HEAD 사전 요청을 확인한다. 기존 백업 파일이 있으면 덮어쓰지 않고 중단한다. CORS 전파 중 검사에 실패하면 `s3` 읽기 전용 명령을 다시 실행한다.

되돌릴 때는 백업 정책을 적용한다.

```bash
aws s3api put-bucket-cors --bucket mozip-prod-assets --region ap-northeast-2 \
  --expected-bucket-owner "$MOZIP_AWS_ACCOUNT_ID" \
  --cors-configuration file:///tmp/mozip-prod-cors-before-204.json
```

## 공유 Discord 봇 콜백 복구

기존 #178 설계대로 공용 심사 봇의 Interactions URL은 운영 API가 소유한다. `org-review:prod:*`는 운영에서 처리하고 `org-review:dev:*`는 환경 불일치로 거절한다. 개발 단체는 기존 `/api/dev/organizations/{id}/approve`, `/reject` API에 `X-Mock-Role: ADMIN`으로 심사한다. 신고 메시지 전송은 별도 경로라 이 변경에 영향을 받지 않는다.

```bash
python3 -B k8s/environment/check.py discord --environment prod \
  --context kubernetes-admin@kubernetes --apply --backup /tmp/mozip-discord-before-204.json
```

도구는 운영 Secret의 봇 토큰을 메모리에서만 사용하며 출력하지 않는다. 앱 ID와 공개키가 기존 심사 봇과 일치하는지 확인한 뒤 이전 URL을 백업하고 `https://api.mo-zip.com/api/discord/interactions`로 변경한다. Discord가 운영 서버의 서명 검증/PING 응답을 확인한 뒤 변경을 수락하며, 도구가 다시 조회해 확인한다. 개발 namespace에서는 적용할 수 없다.

실제 승인/미승인과 증빙 보기 완료는 운영 테스트 단체로 별도 확인한다. 콜백 복구 도구 자체는 단체 상태나 디스코드 메시지를 변경하지 않는다. 복구 실패 시 백업 URL을 Developer Portal의 Interactions Endpoint URL에 되돌린다. 공유 봇을 개발 API로 되돌리면 운영 버튼을 사용할 수 없다는 점을 함께 확인한다.

## 인증 우회에서 가려졌던 실패 확인

- 기본 개발 역할과 `X-Mock-Role: APPLICANT/OPERATOR/ADMIN`은 유지한다.
- 잘못되거나 만료된 `access_token` 쿠키가 있으면 목 계정으로 대체하지 않는다. 보호된 REST/GraphQL은 `AUTH_003`/`AUTH_002`를 반환한다. 기존 잘못된 쿠키 때문에 목 테스트가 막히면 해당 쿠키를 지운다.
- `X-Mock-Role: NONE`은 해당 요청의 목 인증만 생략한다. 쿠키가 없으면 보호된 요청은 `COMMON_401`, 정상 JWT가 있으면 그 사용자를 인증한다. 공개 API는 계속 호출할 수 있다.
- **NONE은 운영과 동일한 권한 검사 모드가 아니다.** 개발 우회가 켜진 동안 메서드 권한 검사는 비활성화되어 있다. 관리자 권한, 회원가입/로그인/재발급/로그아웃 전체 흐름은 별도 로컬 실행 또는 격리된 검증 환경에서 `AUTH_BYPASS_ENABLED=false`로 확인한다. 공유 개발 서버의 우회 설정은 유지한다.

```bash
curl -sS https://api-dev.mo-zip.com/graphql \
  -H 'Content-Type: application/json' -H 'X-Mock-Role: NONE' \
  --data '{"query":"{ me { id } }"}'
```

## 지원 포지션 DDL 검사와 적용

개발과 운영 모두 기존 `unique(posting_id,user_id)`가 남으면 같은 공고의 다른 포지션에 지원할 수 없다. Hibernate 스키마 검증이나 새 Testcontainers DB만으로는 기존 DB에 168번 SQL이 누락됐는지 알 수 없다.

연결 자격 증명은 로컬 PostgreSQL connection service(`mozip-dev`, `mozip-prod`)에 준비한다. 비밀번호를 명령줄이나 PR에 넣지 않는다. 먼저 각 환경에 읽기 전용 검사를 실행한다.

```bash
PGSERVICE=mozip-prod psql -X -v ON_ERROR_STOP=1 \
  -c 'BEGIN READ ONLY' -f db/checks/application_position_unique.sql -c COMMIT
```

검사는 제약 이름이 달라도 기존 컬럼 조합을 검출하고, 두 부분 unique index의 실제 컬럼/조건 및 유효성까지 확인한다. 실패하면 먼저 대상 DB와 현재 제약을 확인한 뒤 **기존 168번 파일**과 사후 검사를 한 트랜잭션으로 적용한다. 새 DDL을 중복 작성하거나 기존 DDL을 수정하지 않는다.

```bash
PGSERVICE=mozip-prod PGOPTIONS='-c lock_timeout=5s -c statement_timeout=60s' \
  psql -X -v ON_ERROR_STOP=1 --single-transaction \
  -f db/ddl/168_application_position_unique.sql \
  -f db/checks/application_position_unique.sql
```

개발은 `PGSERVICE=mozip-dev`로 같은 절차를 수행한다. 잠금 시간 초과, 인덱스 생성 실패 또는 사후 검사 실패 시 전체 트랜잭션이 롤백된다. 같은 이름의 잘못된 인덱스가 이미 있으면 임의로 지우지 않고 실제 정의를 확인한다. 복수 포지션 지원 데이터가 생긴 이후에는 이전 유일성 제약을 그대로 복구할 수 없으므로 기존 제약 재생성을 롤백 절차로 사용하지 않는다.

## 근거

- [AWS S3 CORS 설정](https://docs.aws.amazon.com/cli/latest/reference/s3api/put-bucket-cors.html)
- [Discord 애플리케이션 수정 API](https://docs.discord.com/developers/resources/application#edit-current-application)
- [Kubernetes 환경변수 설정](https://kubernetes.io/docs/tasks/inject-data-application/define-environment-variable-container/)
