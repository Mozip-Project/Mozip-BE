# 사진 WebP 변환

## 동작

단체 로고(`organizations.logo_url`), 회원 사진(`users.profile_image_url`), 공고/대표 이미지(`posting_images.url`) 중 S3 JPG/JPEG/PNG 키를 변환한다. DB에 등록되지 않은 업로드, 전체 외부 URL, 지원서 사진 및 스냅샷, 포트폴리오, 증빙은 대상이 아니다. 기존 사진도 같은 순회로 처리하므로 별도 DDL이나 데이터 일괄 수정은 필요 없다.

업로드 요청과 GraphQL 필드는 그대로다. 변환 대기 중에는 원본 URL을 반환한다. WebP 저장 후 DB 참조가 전환되면 다음 조회부터 WebP URL을 반환한다. 원본은 삭제하지 않는다. 이미지 크기는 그대로이며 썸네일은 만들지 않는다. URL 고정 및 Cache-Control 정책은 #229 범위다.

- JPEG/PNG 입력과 WebP 출력은 최대 10 MiB다. 입력은 1,600만 화소 및 가로/세로 16,383 픽셀 이내에서 변환한다. 제한 초과 시 원본을 유지한다.
- 품질 85, 알파 품질 100으로 변환하며 EXIF 방향 정보와 ICC 프로필을 보존한다. 투명 PNG는 투명도를 유지한다.
- SVG 로고, 기존 WebP, 움직이는 PNG는 그대로 제공한다. GIF/HEIC는 업로드 허용 목록에 추가하지 않는다.
- 오류는 파일 키/자격 증명을 제외한 종류만 로그에 남기고 6시간 후 재시도한다. 다음 사진 처리는 계속한다.
- 원본 내용 SHA-256과 `webp-v1` 경로를 사용하고 S3 조건부 PUT으로 같은 키를 덮어쓰지 않는다. 변환 규칙을 바꾸면 경로 버전도 올린다.
- DB 참조를 바꾸기 전에 원본 ETag를 재확인하고, DB 변경은 원래 키와 일치하는 행에만 적용한다.

## 활성화

기본값은 비활성이다. worker에 아래 환경 설정을 제공한다. 비밀값은 저장소에 기록하지 않는다.

| 설정 | 값 |
|---|---|
| `IMAGES_WEBP_ENABLED` | `true` |
| `AWS_S3_BUCKET` / `AWS_S3_REGION` | 해당 환경의 버킷과 리전 |
| AWS 자격 증명 | 기존 SDK 기본 자격 증명 체인 |
| `IMAGES_WEBP_EXECUTABLE` | 기본 `cwebp` |
| `IMAGES_WEBP_SCAN_DELAY` | 기본 `PT1M` |
| `IMAGES_WEBP_INITIAL_DELAY` | 기본 `PT2M` |

worker Docker 이미지에 배포 OS의 보안 업데이트를 받는 `webp` 패키지를 설치한다. IAM에는 세 대상 경로의 `s3:GetObject`와 `s3:PutObject`가 필요하다. 공개 읽기, 버킷 목록 조회, 삭제 권한은 필요하지 않다. SSE-KMS를 사용하는 버킷이면 해당 KMS 키의 읽기/쓰기 권한도 확인한다. 운영 S3 권한 문제(#208)는 별도로 확인해야 한다.

AWS 콘솔에서 WebP 기능을 설정하거나 이를 위해 새 콘솔 사용자를 만들 필요는 없다. 기존 worker 자격 증명에 권한이 있으면 서버 배포 설정만 바꾸면 된다. 권한이 없다면 AWS 관리자가 해당 자격 증명의 권한을 수정한다.

Kubernetes worker는 기존 ConfigMap의 `S3_BUCKET`과 `AWS_REGION`을 위 `AWS_S3_*` 설정에 연결한다. AWS 자격 증명은 기존 `mozip-secret` 참조를 사용한다. 개발 ConfigMap의 `IMAGES_WEBP_ENABLED`는 `true`, 운영은 개발 검증 전까지 `false`로 둔다. 활성화 값을 바꾸면 ConfigMap을 동기화하고 worker를 재배포한다. ConfigMap만 수정하면 이미 실행 중인 프로세스의 환경 변수가 바뀌지 않는다.

CI뿐 아니라 개발/운영 이미지 배포 워크플로도 Gradle 테스트 전에 `webp` 패키지를 설치한다. 실제 인코더를 호출하는 테스트가 배포 환경에서도 같은 방식으로 실행돼야 한다.

개발 환경에서 JPG/투명 PNG를 등록하고 worker 로그, DB의 `.webp` 참조, 응답 Content-Type, 크기와 투명도를 확인한 뒤 운영에 적용한다. 한 번에 5개 키를 처리하며 Redis의 10분 잠금으로 배치 중복을 줄인다. 변환 자체는 30초 제한이며 이미지 전용 스레드를 사용한다. 양이 많으면 활성화 전에 처리 속도와 worker CPU/메모리를 확인한다.

## 실패와 중단

`IMAGES_WEBP_ENABLED=false` 후 재배포하면 신규 변환을 중단한다. 이미 참조가 바뀐 WebP는 계속 정상 제공된다. 원본 삭제와 참조 되돌리기는 자동으로 수행하지 않는다. 변환본도 DB 반영 전 업로드가 끝나도록 처리하므로 업로드 실패가 깨진 URL로 전환되지 않는다.

원본은 지원서/이전 화면에서 참조할 수 있고 DB 변경에 실패한 변환본도 남을 수 있다. 정리 정책 도입 전 S3 수명 주기로 원본 경로를 일괄 삭제하면 안 된다. 모든 참조를 확인하는 정리 작업과 보존 기간은 별도 이슈로 정한다.

## 개발 검증

`cwebp`, `dwebp`가 PATH에 있는 환경에서 `./gradlew :worker:test --tests 'com.mozip.worker.image.*'`를 실행한다. Windows는 공식 WebP 패키지의 `bin` 폴더를 `WEBP_TEST_BIN`에 지정할 수 있다. 실제 바이너리로 JPEG/PNG를 변환한 뒤 디코딩하여 이미지 크기와 투명도를 확인한다. PostgreSQL/Redis 검증에는 Docker가 필요하다.

원본/변환본 삭제 테스트를 위해 운영 S3를 사용하지 않는다. 서비스 테스트는 S3 실패, 중복 PUT, 원본 변경과 업로드 순서를 검증하고 DB 테스트는 참조 대상 선별과 사용자 변경 보존을 검증한다.

참고: [Google cwebp 옵션](https://developers.google.com/speed/webp/docs/cwebp), [공식 WebP 바이너리](https://developers.google.com/speed/webp/download), [Spring 스케줄링](https://docs.spring.io/spring-framework/reference/integration/scheduling.html).

AWS 권한 참고: [S3 API별 필요 권한](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-with-s3-policy-actions.html).
