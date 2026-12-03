# db

운영 DB 스키마는 이 폴더의 SQL 파일로 관리한다. 엔티티만 바꾸고 SQL을 빠뜨리면 테스트가 컨텍스트 로딩에서 실패한다.

## 파일 이름

`db/ddl/이슈번호_설명.sql`

- `이슈번호`는 그 변경이 나온 GitHub 이슈 번호. 세 자리로 0을 채운다 (`#37`이면 `037`). `#`은 붙이지 않는다
- 순번은 따로 매기지 않는다. 이슈 번호는 PR마다 달라 머지 순서가 바뀌어도 이름이 겹치지 않는다
- 파일 이름 순이 실행 순서다. 0을 채우지 않으면 `100`이 `37`보다 먼저 실행된다
- `설명`은 영어 소문자와 밑줄로 짧게
- baseline만 예외로 `000_baseline.sql`. 어떤 이슈 번호보다 먼저 실행돼야 해서 000을 쓴다

예시

```
000_baseline.sql              develop 7dee48d 시점 전체 스키마 (#36에서 추가)
037_organization_create.sql   단체 생성에 필요한 컬럼과 인덱스
038_organization_profile.sql  단체 프로필 컬럼과 키워드, 활동 분야, 링크 테이블
```

파일 첫 줄에는 파일 이름, 둘째 줄부터 무엇을 왜 바꾸는지 한두 줄 적는다.

## 규칙

- 한 PR에서 엔티티를 바꿨으면 같은 PR에 SQL 파일을 하나 추가한다. 여러 변경이어도 PR 하나면 파일 하나
- 이미 develop에 들어간 파일은 고치지 않는다. 되돌리거나 더 바꿀 때도 새 이슈 번호로 파일을 추가한다
- 번호가 더 큰 이슈의 테이블에 기대는 SQL은 그 이슈가 머지된 뒤 새 이슈 번호로 추가한다. 이름 순으로 실행돼서 작은 번호가 먼저 돈다
- 한 이슈에서 파일이 둘이 되면 이름 순이 실행 순서가 되게 설명을 짓는다
- JPA로 표현할 수 없는 제약(부분 unique index 등)도 여기에 넣는다. 그런 경우 SQL 파일 주석에 "JPA로 표현할 수 없어 DDL에만" 같은 식으로 적어 둔다
- 컬럼 타입과 길이는 엔티티 어노테이션과 맞춘다. 테스트의 `ddl-auto: validate`는 테이블과 컬럼이 있는지, 타입이 맞는지만 본다. varchar 길이, nullable, check 제약은 비교하지 않으므로 리뷰에서 직접 확인한다
- 이미 있을 수 있는 것을 만드는 문장은 `add column if not exists`, `create index if not exists`로 쓴다. dev/prod는 `ddl-auto: update`라 배포가 먼저 되면 Hibernate가 컬럼을 먼저 만들어 둔다. 부분 unique index처럼 JPA로 표현할 수 없는 것은 Hibernate가 만들지 않으니 SQL을 꼭 실행한다

## 사용처

- 테스트: `TestcontainersConfiguration`이 이 폴더를 PostgreSQL 컨테이너의 `/docker-entrypoint-initdb.d/`에 복사한다. 컨테이너가 처음 뜰 때 파일 이름 순으로 실행되고, 그 위에서 `ddl-auto: validate`가 엔티티와 테이블을 대조한다
- 운영과 개발 서버: 자동 적용하지 않는다. 아래 도구로 적용 이력과 체크섬을 확인하고 파일 하나씩 수동 실행한다. 배포 체크리스트에도 적용 결과를 적는다

## 이미 돌고 있는 DB에는 어떻게 적용하나?

- `000_baseline.sql`은 실행하지 않음
  - develop 7dee48d 시점 스키마를 그대로 옮긴 파일이라 기존 DB에는 이미 같은 테이블이 있음
  - `create table`이라 실행하면 첫 문장에서 실패함
- 그 뒤 파일부터 이름 순으로 실행함
- 적용 전에 `\d members`처럼 대상 테이블을 보고, 파일이 가정한 제약 이름과 실제 이름이 같은지 확인함
  - Hibernate가 만든 제약은 이름이 `UK...` 해시라 SQL의 `drop constraint 이름`이 맞지 않을 수 있음
- 새 DB(테스트 컨테이너, 새 환경)는 000부터 전부 실행함

## 적용 이력과 업그레이드 검증 (#215)

```shell
python -m pip install -r tools/ddl/requirements.txt
python tools/ddl/verify_upgrade.py --base-ref <현재 DB에 적용된 마지막 버전 커밋>
# 접속은 PGSERVICE/PGPASSFILE 또는 MOZIP_DDL_DSN 환경변수로 설정한다. 값을 출력하지 않는다.
python tools/ddl/manage.py status
python tools/ddl/manage.py baseline --snapshot build/ddl-upgrade.json
python tools/ddl/manage.py apply --file 212_postings_title_trigram.sql
python tools/ddl/manage.py status
```

`verify_upgrade.py`는 외부 포트를 열지 않는 일회용 PostgreSQL을 띄워 기준 커밋 DB→새 DDL과 신규 생성 DB의 컬럼/nullable/길이/default/제약/인덱스를 비교한다. 기존 DDL 변경·삭제와 과거 번호의 새 파일은 실패한다. SQL 적용 실패도 즉시 실패한다.

`status`는 읽기만 수행하며, 미적용 파일이 있으면 종료 코드 1, 체크섬 불일치/순서 누락이면 2를 반환한다. `baseline`은 이력이 없는 기존 DB의 실제 스키마가 검증 보고서의 기준 스키마와 정확히 같을 때만 이력을 등록한다. **기존 DB에 000을 다시 실행하는 명령이 아니다.** Hibernate가 임의로 만든 제약 이름 등으로 다르면 실제 차이를 조사하고 새 DDL로 맞춘다.

`apply --file`은 다음 미적용 파일 하나만 허용한다. advisory lock과 트랜잭션으로 SQL 실행과 `mozip_ddl_history` 기록을 함께 처리한다. lock timeout 5초, statement timeout 5분이며 실패하면 이력도 rollback한다. 동시에 실행할 수 없는 DDL(`CREATE INDEX CONCURRENTLY` 등)은 이 도구의 트랜잭션 적용 대상이 아니다. 이 경우 별도 운영 절차와 이력 반영 방식을 먼저 설계한다.

체크섬은 UTF-8 텍스트의 줄바꿈을 LF로 정규화하여 Windows/Linux에서 같게 계산한다. 운영 DB 접속 권한과 `CREATE EXTENSION pg_trgm` 가능 여부를 사전 확인한다. 이력 DB가 생겼다고 백업이나 SQL 리뷰가 대체되지는 않는다.
