# A와 B의 도메인 경계

백엔드는 두 명이 도메인을 나눠 맡는다. 다른 사람 영역의 엔티티나 테이블은 직접 바꾸지 않고, 필요한 기능은 아래 인터페이스로 요청한다. 경계가 바뀌면 이 표를 먼저 고친다.

## 담당 도메인

| 담당 | 도메인 (패키지) | 내용 |
|---|---|---|
| A | `auth`, `user`, `school` | 회원 가입과 로그인, 토큰, 학교 인증, 프로필 |
| A | `posting` | 공고 작성, 게시, 목록과 검색 |
| A | `application` | 지원서 작성, 임시 저장, 제출, 내 지원 내역 |
| A | `payment` | 이용권, 무료 체험, UP 잔여권 |
| A | 파일 업로드, 메일과 알림 발송 | S3 presigned URL, `MailSender`, `NotificationService` |
| A | `global`, `devtools`, 인프라 | 공통 설정, 인증 우회, k8s와 배포 |
| B | `organization` | 단체 생성과 프로필, 운영진(`Member`), 팀, 초대, 대표자 인수 |
| B | `discord` | 단체 생성 심사 요청 메시지, 디스코드 Interactions 콜백 (#70) |
| B | `evaluation` | 서류 평가 작성, 취합, 결과 확정 |
| B | `interview` | 면접 시간 선택, 타임테이블 생성과 배정, 면접 평가 |
| B | `message` | 결과 안내 메시지 작성, 발송, 전달 상태 |

- `application`, `posting` 엔티티는 A 소유지만 B가 쓰는 결과 컬럼과 변경 메서드가 있다. 아래 "공유하는 엔티티" 참고
- 양쪽이 다 쓰는 enum이나 공통 코드는 `global`에 두고 PR에서 상대를 리뷰어로 지정한다

## 서로 호출하는 인터페이스

쓰는 쪽이 먼저 필요하면 쓰는 쪽 PR에서 인터페이스와 임시 구현을 넣고, 만드는 쪽이 자기 순서에서 실제 구현으로 바꾼다 (결정 005). 임시 구현에는 `// TODO(A 이용권): ...`처럼 누구 몫인지 적는다. 전부 Security가 아니라 서비스에서 부르는 평범한 Spring 빈이다.

| 인터페이스 | 소유 | 호출 | 상태 |
|---|---|---|---|
| `OrganizationAccessChecker.isOperatorOf(userId, organizationId)` | B | A (공고 게시 등 운영진 권한 검사) | 구현됨 (#36) |
| `OrganizationAccessChecker.isRepresentativeOf(userId, organizationId)` | B | A, B | 구현됨 (#36) |
| `OrganizationAccessChecker.getOrganization(organizationId)` | B | A (없으면 `ORG_404`) | 구현됨 (#36) |
| `OrganizationAccessChecker.operatorOrganizationIds(userId, organizations)` | B | A (`Posting.applicationCount` 배치 조회, 운영진 소속 단체만 값) | 구현됨 (#185) |
| `SubscriptionService.hasActivePlan(organizationId)` | A | A (`publishPosting`, #65) | 임시 구현 `TemporarySubscriptionService` (#65). 항상 true. 9단계(결제)에서 실제 구현으로 교체 |
| `SubscriptionService.startFreeTrial(organizationId)` | A | B (단체 생성 직후) | 임시 구현 `TemporarySubscriptionService` (#65, 아무 것도 안 함). 9단계(결제)에서 A가 교체 |
| 이용권 검사 (`ORG_402 SUBSCRIPTION_REQUIRED`) | A | B (유료 기능 호출 시) | 구현됨. `publishPosting`에서 사용 (#65) |
| `OrganizationReviewNotifier.notifyApproved(organizationId)`, `notifyRejected(organizationId, rejectReason)` | A | B (단체 심사 결과가 커밋된 뒤 대표자에게 알림, #70) | 임시 구현 `TemporaryOrganizationReviewNotifier` (#70). 로그만 남김. A가 알림 기능(#48)을 만들면 실제 구현으로 교체 |
| `NotificationService.send(userId, type, organizationId, title, linkUrl)` (messageId를 받는 오버로드 포함) | A | B (`inviteMember`→INVITATION, `assignReviewers`→EVALUATION_REQUEST, 결과 안내→DOC_RESULT/FINAL_RESULT) | 구현됨 (#48) |
| `NotificationService.sendAll(List<NotificationRequest>)` | A | B (`DefaultMessageNotifier`가 결과 안내/공지에서 지원자 여러 명에게 한 번에, #201) | 구현됨 (#201). `send`/`send`(messageId 포함)는 내부적으로 이 메서드에 1건짜리 목록을 넘기도록 바뀜(동작은 그대로). 회원/단체 조회를 한 번에 묶어 받는 사람 수만큼 쿼리가 나가지 않게 함. `NotificationRequest`에 `applicationId`가 추가됨(아래 `Notification.applicationId` 참고) |
| `MailTaskPublisher.publishSendMail(to, subject, body)` | A | B (결과 안내 발송에서는 더 안 씀, #200부터 `publishMessageDelivery` 사용) | 구현됨 (#76). 실제 발송은 worker가 비동기로 함(결정 006), 이 메서드는 Redis에 작업을 올리기만 하고 성공 여부는 "worker에 전달됐는지"만 보장함. SES 자체 실패는 worker 로그로만 남고 호출자에게 안 돌아옴. 메일은 HTML 없이 text 전용으로만 보냄 (htmlBody/textBody 구분 없음) |
| `MailTaskPublisher.publishMessageDelivery(deliveryId, to, subject, body)` | A | B (`DefaultMessageMailQueue`가 결과 안내/공지 메일 적재, #200) | 구현됨 (#200). `MailTaskStream`에 `type=MESSAGE_DELIVERY`, `deliveryId` 필드를 같이 올림. worker가 보내기 전 그 전달 건이 PENDING인지 확인(중복 발송 방지)하고, 보낸 뒤 `MessageDelivery`/`Message` 상태를 바꿈. 재시도·DLQ 규칙은 `publishSendMail`과 같음 |
| `MessageNotifier.notifyResult(message, applications)` | B | B (`sendMessages`에서 MOZIP 알림 생성, #95) | 구현됨 `DefaultMessageNotifier` (#201, 결정 005). `TemporaryMessageNotifier`(로그만 남김)를 교체함. A의 `NotificationService.sendAll`을 부름. 메일과 달리 이메일 경고가 있어도 알림은 받게 바뀜(`sendMessages`도 `sendNotice`와 같은 기준으로 맞춤, `candidates` 전원) |
| `MessageNotifier.notifyNotice(message, applications)` | B | B (`sendNotice`에서 MOZIP 알림 생성, #105) | 구현됨 `DefaultMessageNotifier` (#201, 결정 005). applications는 받는 사람 전원(이메일 경고로 메일에서 빠진 지원자도 포함) |
| `MessageRepository.findAllById(messageIds)`, `ApplicationRepository.findAllByIdWithPosition(applicationIds)` | B, A | A (`Notification.message` 배치 조회, #201) | 구현됨 (#201). `NotificationGraphqlController.message`가 `Notification.messageId`/`applicationId`로 `Message`/`Application`을 모아 조회하고, `MessageBodySubstitution`(api, `message/service`)으로 그 지원서 기준 `{이름}`/`{포지션}` 치환. `Notification.message`의 GraphQL 타입은 `Message`가 아니라 지원자용 `NotificationMessage`(받는 사람 목록·발송자 없음)로 바뀜. #184가 썼던 "운영진 아니면 deliveries 빈 배열" 임시 처리는 `NotificationMessage`에 `deliveries` 자체가 없어져 구조적으로 대체됨. `Application.position`은 open-in-view=false에서 `@BatchMapping` 밖에서 쓰므로 `findAllById` 대신 `left join fetch`하는 `findAllByIdWithPosition`을 씀(안 그러면 `MessageBodySubstitution.substitute`에서 LazyInitializationException) |
| `MessageMailQueue.enqueue(message, deliveries)` | B | B (`sendMessages`/`sendNotice`에서 메일 작업 적재, #95) | 구현됨 `DefaultMessageMailQueue` (#200, 결정 005). `TemporaryMessageMailQueue`(로그만 남김)를 교체함. {이름}/{포지션} 치환에 쓸 값(`Application.profileSnapshot`의 `name`, `Position.name`)은 발송 시작 트랜잭션이 열려 있을 때 미리 읽어 두고, 실제 Redis 적재(`publishMessageDelivery`)는 `TransactionSynchronizationManager`로 커밋 뒤로 미룸. 커밋 뒤 적재가 실패하면 그 전달 건은 PENDING에 남고 자동 재시도는 없음(로그만 남김) |
| `User.contactEmail` | A | B (결과 안내 수신 주소) | 컬럼 존재. #95가 `resultMessages`와 `sendMessages`에서 현재 값을 읽음. 제출 시점 값으로 고정할지는 미정 |
| `ApplicationRepository.findAllByPostingAndStatus(posting, status)` | A | B (결과 안내 받는 사람 조회, #95) | 구현됨 (#69). #95는 SUBMITTED를 읽어 서류 결과 PASS/FAIL만 메모리에서 거름 |
| `InterviewApplicantRepository.findAllWithInterviewByApplicationIn(applications)` | B | A (`Application.interview` 배치 조회, #184) | 구현됨 (#184) |
| `PostingResultChecker.isDocResultConfirmed(postingId)` | B | A (`advancePostingStatus`의 DOC_REVIEW -> DOC_RESULT_NOTICE 조건, #66) | 구현됨 `DefaultPostingResultChecker` (#91). `postings.doc_result_confirmed_at`이 채워졌으면 true, 공고가 없으면 false |
| `PostingResultChecker.isFinalResultConfirmed(postingId)` | B | A (`advancePostingStatus`의 FINAL_RESULT 전환 조건, #66) | 구현됨 `DefaultPostingResultChecker` (#109). `postings.final_result_confirmed_at`이 채워졌으면 true, 공고가 없으면 false |
| `PostingService.getPostingStatus(postingId)` | A | B (평가·면접 화면을 열어도 되는 단계인지 확인) | 구현됨 (#66). B가 아직 안 씀 |
| `InterviewAvailabilityService.save(applicationId, availableTimes)` | B | A (`saveApplicationDraft`에서 면접 가능 시간 저장, #69) | 구현됨 (#106). 열려 있는 블록의 시작 시각인지 확인하고 `Application.availableTimes`를 통째로 교체. 이 검증은 `ApplicationService`에서 옮겨 옴. 제출 뒤 재선택은 `reselect`(`selectInterviewTimes`) |
| `ApplicationService.getSubmittedApplications(postingId)` | A | B (서류 평가 대상 조회, #69) | 구현됨 (#69). 서류 평가 목록에서 씀 (#90). 저장 응답의 남은 수와 다음 지원서 ID는 `DocEvaluationRepository`의 전용 조회를 씀 (#129). 지원자 관리 목록에서도 씀 (#135) |
| `User.isSchoolVerified()` | A | A (`ApplicationService.submit`에서 학교 인증 확인, #76) | 구현됨 (#76). school, application이 둘 다 A 영역이라 별도 인터페이스 없이 엔티티 메서드로 바로 씀 |

## 공유하는 엔티티

| 엔티티 | 소유 | B가 쓰는 부분 | 상태 |
|---|---|---|---|
| `Application` | A | `doc_result`, `final_result` 컬럼과 변경 메서드 `decideDocResult`, `decideFinalResult`. `available_times` 컬럼과 `changeAvailableTimes` | 컬럼 존재 (#69). `decideDocResult`는 B가 추가함 (#91, `setDocResult`에서 호출). `decideFinalResult`는 B가 추가함 (#109, `setFinalResult`에서 호출, 서류 합격자만). `changeAvailableTimes`는 B가 추가함 (#106) |
| `Posting` | A | `doc_result_confirmed_at`, `final_result_confirmed_at`, `timetable_confirmed_at`, 면접 설정 컬럼 5개(`interviewMinutes`, `breakMinutes`, `assignRule`, `maxApplicantsPerInterview`, `maxParallelInterviews`) | 컬럼 추가됨 (#65). `doc_result_confirmed_at`은 B가 `isDocResultConfirmed`와 `PostingRepository.confirmDocResult`(조건부 UPDATE), `findByIdWithOrganizationForUpdate`(행 잠금), `findByIdForShare`(공유 잠금)를 추가함 (#91). `final_result_confirmed_at`은 B가 `isFinalResultConfirmed`와 `PostingRepository.confirmFinalResult`(조건부 UPDATE)를 추가함 (#109). `interview_score_per_question`은 B가 `changeInterviewScorePerQuestion`을 추가해 면접 질문 저장에서 바꿈 (#108). `timetable_confirmed_at`은 `InterviewRepository.confirmTimetable`로 채우고 수정 모드에서 다시 확정하면 `reconfirmTimetable`로 새로 씀 (#107). `interviewMethod`(온라인/오프라인 구분)는 안 쓰기로 해서 제거됨 (#99). `assignRule`은 값만 저장하고 타임테이블 생성에서는 안 씀 (#77) |
| `Posting.doc_score_per_question`, `Question.short_title` | A | B가 평가 화면에서 읽음 | 컬럼 추가됨 (#65). `short_title`은 아직 입력 경로 없어 항상 null |
| `Notification` | A | `application_id` 컬럼(`applications` FK), `Notification.create(user, type, organization, messageId, applicationId, title, linkUrl)` 오버로드 | 컬럼 추가됨 (#201, `217_notification_application.sql`. develop에 #212가 먼저 들어가 파일 순서상 #217로 다시 번호 매김). B의 `DefaultMessageNotifier`가 결과 안내/공지 알림을 만들 때 그 알림이 가리키는 지원서 id를 채움. `messageId`와 달리 FK가 있음(지원서 테이블은 이미 있어서) |

- `updatePosting`(게시 후 수정, #156)은 1단계(기본 정보)와 2단계(모집 일정, 발표 예정일 포함)만 바꿀 수 있고
  positions/hasInterview/questions는 반영하지 않음(입력에 들어 있어도 무시). Position/Question/InterviewTimeRange id는
  건드리지 않으니 B가 면접 질문·평가·타임테이블에서 들고 있는 id도 영향 없음

## 아직 결정 안 된 것

- #201(결과 안내/공지 MOZIP 알림 생성)에서 "기획 확인"으로 남긴 것
  - 공지(`sendNotice`) 알림 title은 #245에서 기획 확정: "{단체명} 새로운 공지가 도착했어요" 고정 문구를 유지하고,
    단체명 자리는 `posting.getOrganization().getName()`으로 채움. 운영진이 입력한 `subject`는 알림 title에 쓰지 않음
    (이메일 제목에만 씀)
  - `DefaultMessageNotifier`의 DOC_RESULT/FINAL_RESULT 알림 title은 아직 "서류 결과가 발표됐어요"/"최종 결과가 발표됐어요"로
    고정 문구. 기획 미확정 상태라 임시값 그대로 두고, 확정되면 `DefaultMessageNotifier`의 상수만 바꾸면 됨
  - 알림의 `linkUrl`은 화면이 아직 없어 null로 둠

- `SchoolVerification.certificateUrl`의 presigned GET 읽기, 본인/관리자 권한 확인은 #104에서 빠짐. 그 엔티티가 아직
  `develop`에 없어서(#76이 별도 브랜치) `FilePurpose`에 재학증명서용 값도 아직 없음. #76이 머지된 뒤 같은 패턴
  (결정 009)으로 이어서 연결해야 함

- #184(`Notification.message`)에서 발견, A·B 둘 다 확인 필요: `Notification.message`로 지원자 본인도 `Message`에 닿을 수 있게
  되면서, `Message.sender: User!`도 같이 열림. `deliveries`는 운영진이 아니면 빈 배열로 막았지만(위 행), `sender`는 그대로라
  지원자가 `message.sender.phone`/`contactEmail` 등으로 그 메시지를 보낸 운영진의 연락처를 볼 수 있음. `sender`가
  `User!`(non-null)라 운영진이 아닐 때 null을 주면 GraphQL이 부모 `Message`째로 null 처리해 버려(subject/body도 같이
  사라짐) 단순히 가릴 수 없음. 고치려면 `sender`를 nullable로 바꾸거나 이름만 주는 별도 타입을 만들어야 해서 스키마
  변경이 필요함 — 이번 PR에는 넣지 않고 이슈로만 남김

- #168(같은 공고의 여러 포지션 지원)에서 정한 것. B 확인 필요
  - `applications`의 `unique(posting_id, user_id)`를 없애고, 포지션별 모집은 `(posting_id, position_id, user_id)`,
    통합 모집(position_id is null)은 `(posting_id, user_id)` 부분 unique index로 바꿈(`168_application_position_unique.sql`).
    같은 공고의 다른 포지션에는 지원서를 따로 낼 수 있음. `saveApplicationDraft`는 (공고, 포지션, 회원)으로 지원서를 찾고,
    포지션별 모집인데 positionId가 없으면 APPLICATION_400(reason: POSITION_REQUIRED)
  - 학과·학년·프로필 사진은 지원서마다 독립. 같은 회원의 다른 포지션 지원서끼리 공유하지 않음
  - 한 공고에 지원할 수 있는 포지션 수는 제한 없음
  - 서류 평가, 면접 배정은 원래부터 지원서(application) 단위라 포지션별로 따로 처리됨(변경 없음)
  - `MessageService.sendNotice`(B 소유, `message`)는 원래 제출된 지원서 단위로 순회해서, 한 회원이 같은 공고에
    지원서를 2장 제출하면 공지 메일이 2통 나갈 수 있었음. `findNoticeCandidates`에서 같은 회원의 지원서를 지원서
    id가 가장 작은 것 하나로 묶어 지원자당 한 통만 보내게 고침. `sendMessages`(결과 안내, `findCandidates`)는 그대로
    지원서 단위임 — 포지션마다 서류/최종 결과가 다를 수 있어 의도적으로 안 합침
  - 같은 지원자가 같은 공고의 두 포지션 면접에 같은 시각으로 배정되는 것을 막을지는 이번 PR에서 보류함.
    `InterviewAvailabilityService`/타임테이블 배정(B 소유, `interview`)은 그대로 둠. 필요하면 별도 이슈로
  - `myApplications`는 원래부터 리스트를 반환해서 스키마 변경 없이 공고당 여러 지원서를 돌려줄 수 있음

- 위 표에서 "제안", "미정"인 항목은 A와 합의되면 "결정"으로 바꾸고 날짜를 적는다
- 운영 DB `ddl-auto`를 `validate`로 바꿀지 (`db/README.md`)
- 결정 006의 "Redis 리스너는 worker"는 비동기 작업 기준이고, 알림 SSE용 Redis 구독(`NotificationRedisListener`, #48)은
  연결이 각 api 파드에 로컬로 있어 api에 둠. worker로 옮길지, 이런 "파드 로컬 상태가 필요한 리스너"를 예외로 문서화할지
  확인 필요
- `postings` 필터의 `fields`(활동 분야)는 기준 데이터(Organization 쪽 분류)가 아직 없어서 인자는 받지만 적용하지 않음 (#65).
  B가 단체 쪽에 분야 데이터를 만들면 같이 연결 필요
- `savePostingDraft`의 `PostingDraftInput`은 필드가 null이면 "그 값 유지"로 해석함 (명시적으로 비우는 것과 구분 안 됨).
  실제로 필드를 null로 비워야 하는 경우가 생기면 다른 방식(예: 필드별 Optional 래핑)으로 바꿔야 함
- `advancePostingStatus`/`deletePosting`은 `publishPosting`과 같은 방식으로 posting에서 organizationId를 꺼내 `isOperatorOf`로
  검사함. "현재 단체" 쿠키(결정 007)는 아직 구현된 곳이 없어서(#66) 안 씀 — 쿠키 메커니즘이 생기면 다시 볼지 확인 필요
- 게시된 공고를 중간 단계에서 바로 ENDED로 종료(조기 취소)할 수 있는지는 #66에서 결정 안 함.
  `advancePostingStatus`는 "정해진 순서로만 전환"만 구현했고, FINAL_RESULT 다음에만 ENDED로 갈 수 있음. 조기 취소가 필요하면 별도 이슈
- 단계 전환 시 알림(SCRAP_OPEN, POSTING_NOTICE 등) 발송은 #66 범위에 안 넣음. 알림 발송은 #48/#67(알림 기능)에서
- #69(지원서) 이슈 원안과 다르게 구현한 부분
  - `profileSnapshot`과 서류/최종 결과는 운영진에게만 보여야 한다고 적혀 있었는데, 지금은 지원자 본인도 그대로 봄.
    별도 viewer 인지 리졸버가 필요해서 이번엔 생략함
  - `docResult`/`finalResult`는 "결과 안내 발송 전에는 지원자에게 안 보여줌"만 구현했고(Posting 상태가 DOC_RESULT_NOTICE/FINAL_RESULT
    이상이어야 실제 값, 그 전엔 PENDING), 운영진이라고 먼저 보여주는 구분은 안 함
  - `getResultOf(applicationId)`를 B 임시 구현(항상 null)으로 두는 대신, 위 Posting 상태 기준 게이팅을 A가 직접 구현함.
    `doc_result`/`final_result`가 이미 A 소유 `Application`의 컬럼이라 B 연결 없이도 구현 가능해서 그렇게 함
  - `profileSnapshot`에 이름/연락처/학교만 담음. 학과·학년·활동 경험은 `User`에 아직 그 필드가 없어서 뺌 (회원 프로필 기능 필요)
  - 지원 자격 검사는 학교 인증 여부만 함. 대학생·휴학생 허용 여부는 `User`에 재학 상태를 나타내는 필드가 없어서 검사 안 함
  - DRAFT 지원서를 지원자가 지우는 기능은 안 만듦 (할 일/API 목록에 없었음)
  - `Attachment.url`은 그냥 문자열로 저장만 함. #34(presigned URL)가 아직 안 머지돼서 실제 S3 발급/검증과는 연동 안 함
    (#104에서 연동 완료. FILE 타입은 fileKey를 저장하고 조회 시 presigned GET URL로 변환)
- 단체 로고(`Organization.logoUrl`) 저장 값이 전체 URL에서 S3 fileKey로 바뀜 (#104, 결정 009). 컬럼/필드 이름은 그대로지만
  더 이상 바로 열리는 주소가 아니라서, B가 이 값을 직접 조합해서 쓰는 곳이 있으면 GraphQL `Organization.logoUrl`/
  `OrganizationSummary.logoUrl` 조회로 바꿔야 함 (리졸버가 presigned GET URL로 변환해서 응답)
- #76(학교 인증)에서 바꾼 것, B 확인 필요
  - `ReviewStatus`(PENDING/APPROVED/REJECTED)를 `organization.entity`에서 `global.common`으로 옮김 (결정 010, proposed).
    `organization` 패키지 파일 import가 바뀌었으니 B가 확인하고 합의되면 결정 상태를 accepted로
  - B가 결과 안내 메일을 보낼 때는 `MailSender.send(...)`를 직접 부르지 않고 `MailTaskPublisher.publishSendMail(to, subject, body)`를 부른다.
    실제 발송(`MailSender`/`SesMailSender`)은 worker에만 있고 api에서는 안 보임(결정 006). 메일은 HTML 없이 text 전용으로만 보냄
  - `publishSendMail`은 `mozip:worker:mail-tasks` Redis Stream에 `{"type": "SEND_MAIL", "to", "subject", "body"}` 필드로 들어감.
    worker가 실패하면 최초 시도 포함 총 4번(전달 횟수 기준) 시도하고, 다 소진하면 `mozip:worker:mail-tasks:dlq`로 옮김(`MailTaskRetrySweeper`).
    학교 인증 메일만 예외로 재시도 없이 `mozip:worker:tasks`(pub/sub)를 그대로 씀 — 코드가 금방 만료돼서 재시도보다 재요청이 더 빠름
  - 재학증명서 인증(`submitEnrollmentCertificate`)은 제거됨. 학교 인증은 메일 인증(`requestSchoolEmailVerification`/`verifySchoolEmail`)만 지원
  - `requestSchoolEmailVerification`(인증번호 발송), `verifySchoolEmail`(인증번호 확인) 둘 다 `@public`. 로그인 불필요
  - `verifySchoolEmail(email, code)`는 코드가 맞는지 확인하고 `Boolean!`을 반환함. 코드 불일치/만료/모르는 메일
    도메인은 에러 없이 `false`로만 응답함. 성공하면 코드를 지우고 `school:verify:confirmed:{email}`을 10분간
    남김(`SchoolEmailVerificationCodeRepository.CONFIRMED_TTL`) — 회원이나 학교 인증 레코드는 아직 안 만듦
  - confirmed 상태인 메일로 `verifySchoolEmail`을 또 호출하면 SCHOOL_409(reason: EMAIL_ALREADY_CONFIRMED)를 던짐.
    `requestSchoolEmailVerification`으로 새 코드를 받으면 이전 confirmed 상태는 지워짐(`saveCode`가 같이 지움)
  - 인증번호 TTL은 5분(`SchoolEmailVerificationCodeRepository.CODE_TTL`), 6자리 랜덤 숫자
  - `POST /auth/signup`은 `schoolEmail`만 받음(코드는 안 받음). 가입 전에 `verifySchoolEmail`로 그 메일의 confirmed
    상태를 만들어 둬야 하고, 없거나 10분이 지났으면 SCHOOL_400(reason: EMAIL_NOT_VERIFIED)으로 막혀서 가입 자체가
    학교 인증을 끝낸 상태로만 끝난다(결정 011). confirmed 확인과 소비, `SchoolVerification` 레코드 생성,
    `user.school` 채움은 `SchoolVerificationService.verifyForSignup`/`completeSignupVerification`이 처리하고
    `AuthService`는 결과만 씀
  - 인증번호 요청/검증/confirmed 상태 로직은 `common/.../global/email/EmailVerificationCodeStore`(인터페이스)와
    `RedisEmailVerificationCodeStore`(namespace로 키를 나누는 범용 구현)로 공통화돼 있음. `SchoolEmailVerificationCodeRepository`는
    `namespace="school"`로 위임만 함. 단체 메일 인증처럼 같은 "메일 발송 → 코드 확인" 패턴이 필요하면 이 인터페이스를
    다른 namespace로 재사용하면 됨(실제 메일 발송과 발송 상태 추적은 도메인마다 달라서 포함 안 함)
  - 단체 메일 인증(#161)이 이 인터페이스를 `namespace="organization"`으로 재사용함
    (`OrganizationEmailVerificationCodeRepository`). 메일은 A의 `MailTaskPublisher.publishSendMail`(Stream, 재시도 있음)로 보냄.
    학교 인증처럼 발송 상태를 따로 추적하지는 않음
- #200(결과 안내/공지 메일 실제 발송)에서 정한 것. A 확인 필요
  - B 소유 코드에 추가한 것: `MessageDelivery.markSuccess`/`markFailed`, `MessageRepository.markSentIfNoPendingDeliveries`(조건부 UPDATE,
    `@Transactional`을 메서드에 직접 붙임 — worker는 서비스 계층의 트랜잭션 경계가 없어서 호출하는 쪽에 열린 트랜잭션을 기대할 수 없음)
  - worker `MailTaskProcessor`가 `type=MESSAGE_DELIVERY`인 작업을 처리할 때 `MessageDeliveryRepository`/`MessageRepository`(둘 다 common, A 소유 모듈 경계 안)를
    직접 쓴다. 보내기 전 전달 건이 PENDING인지 확인(중복 발송 방지), 보낸 뒤 SUCCESS로 바꾸고 그 메시지의 PENDING이 0건이면 SENT로 바꿈.
    `MailTaskRetrySweeper.moveToDeadLetter`도 같은 식으로 MESSAGE_DELIVERY면 FAILED(`failReason`)로 남기고 SENT 전환을 시도함
  - A 소유 `SesMailSender`에 초당 발송 속도 제한을 추가함(`SesProperties.maxSendsPerSecond`, 기본 10, `aws.ses.max-sends-per-second`).
    지원자 수백 명에게 한 번에 보내는 공지/결과 안내가 SES 계정의 초당 한도를 넘지 않게 호출 사이에 최소 간격을 둠.
    worker가 스트림을 한 건씩 순서대로 처리하므로 이 지연이 곧 전체 발송 속도가 됨(워커 인스턴스가 여러 개로 늘면 재검토 필요)
  - `{이름}`/`{포지션}`만 치환 대상. 면접 일시·장소(`{면접 일시}`, `{면접 장소}`)는 범위 밖(이 이슈에서는 안 바꿈)
  - 발송 결과 조회(`messageDeliveries`)와 재발송은 범위 밖(#110에 남김)
- #91(서류 평가 취합, 결과 확정)에서 정한 것. A 확인 필요
  - A 소유 코드에 추가한 것: `Application.decideDocResult`, `Posting.isDocResultConfirmed`,
    `PostingRepository.confirmDocResult`, `findByIdWithOrganizationForUpdate`, `findByIdForShare`
  - A 소유 코드에서 바꾼 것: `ApplicationService.submit`은 공고를 공유 잠금으로, `PostingService.advanceStatus`는 행 잠금으로 읽음.
    단계 전환이나 서류 결과 확정 도중에 제출이 끼어들지 않게 하려는 것. 제출끼리는 서로 안 막음
  - `isDocResultConfirmed`가 실제 값을 보게 되면서 DOC_RESULT_NOTICE로 넘어가는 A 테스트 3곳에 확정 시각을 채우는 줄을 넣음
  - 평가 완료 기준인 "운영진 전원"은 공고 단체의 `Member` 전원임. `Reviewer` 지정은 #136에서 저장과 알림만 만들었고 완료 기준은 아직 안 바꿈
  - 서류 결과 지정과 확정은 공고가 DOC_REVIEW일 때만 됨. 취합 조회와 평가 저장은 공고 상태를 안 봄 (모집 중에도 평가 저장 가능)
  - 평가 저장, 결과 지정, 확정, 단계 전환은 모두 같은 공고 행을 잠그고 시작함
- #109(최종 결과 지정, 확정)에서 정한 것. A 확인 필요
  - A 소유 코드에 추가한 것: `Application.decideFinalResult`, `Posting.isFinalResultConfirmed`, `PostingRepository.confirmFinalResult`
  - `isFinalResultConfirmed`가 실제 값을 보게 되면서 FINAL_RESULT로 넘어가는 A 테스트 1곳에 확정 시각을 채우는 줄을 넣음
  - 최종 결과는 서류 합격자에게만 정함. 서류 불합격자의 `final_result`는 PENDING으로 남고 최종 결과 안내도 받지 않음
  - 면접 공고는 INTERVIEW 단계에서, 면접 없는 공고는 서류 결과 확정 뒤 DOC_REVIEW 또는 DOC_RESULT_NOTICE 단계에서 고름
  - 최종 결과 확정에서 면접 평가를 다 했는지는 아직 보지 않음. #108에서 면접 평가가 생겼지만 확정 조건에 넣을지는 따로 정함
- #108(면접 질문, 면접 평가, 면접 평가 취합)에서 정한 것. A 확인 필요
  - A 소유 코드에 추가한 것: `Posting.changeInterviewScorePerQuestion`, `PostingService.delete`에서 그 공고의 면접 질문을 먼저 지움(`InterviewQuestionRepository` 주입)
  - 면접 평가는 그 지원자가 배정된 면접 칸의 면접관만 저장할 수 있음. 취합도 그 면접관의 저장된(SAVED) 평가만 셈
  - `posting.interviewQuestions`는 그 단체 운영진에게만 채워지고 나머지는 빈 목록
  - 면접 질문은 게시한 공고에서만 저장함. 임시저장 공고의 `replacePositions`가 포지션을 지우고 다시 만들면 FK `on delete set null`로 포지션 질문이 공통 질문이 되기 때문
- #136(서류 평가자 지정)에서 정한 것. A 확인 필요
  - A 소유 코드에 추가한 것: `PostingService.delete`에서 그 공고의 서류 평가자를 먼저 지움(`ReviewerRepository` 주입)
  - `fk_reviewers_position_id`를 `on delete cascade`로 바꿈(`136_reviewer.sql`). DRAFT로 되돌린 공고의 `replacePositions`가 포지션을 지울 때 그 포지션 지정도 같이 지워짐
  - 평가자 지정은 게시한 공고에서 서류 결과 확정 전까지만 됨. 새로 지정된 운영진에게 `EVALUATION_REQUEST` 알림을 보내고 링크는 비워 둠
