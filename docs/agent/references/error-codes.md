
# 에러 코드 표

`ErrorCodeRegistry`가 기동 시 모든 `ErrorCode` enum을 스캔하므로 코드가 겹치면 앱이 뜨지 않는다. 코드를 추가하거나 바꾸면 이 표를 같은 PR에서 갱신한다. 형식 규칙은 `../rules/error.md`.

## 공통 (`CommonErrorCode`)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `COMMON_400` | 400 | `INVALID_INPUT` | `@Valid` 실패, 필드 간 규칙 위반 (`reason`으로 구분) |
| `COMMON_401` | 401 | `UNAUTHORIZED` | 로그인 필요 |
| `COMMON_403` | 403 | `FORBIDDEN` | `@PreAuthorize` 거부, 단체 소속 아님 |
| `COMMON_404` | 404 | `NOT_FOUND` | 도메인을 특정할 수 없는 자원 없음 |
| `COMMON_405` | 405 | `METHOD_NOT_ALLOWED` | |
| `COMMON_413` | 413 | `CONTENT_TOO_LARGE` | |
| `COMMON_415` | 415 | `UNSUPPORTED_MEDIA_TYPE` | |
| `COMMON_429` | 429 | `TOO_MANY_REQUESTS` | 로그인 IP/계정 시도 제한, `Retry-After` 초 단위 |
| `COMMON_500` | 500 | `INTERNAL_SERVER_ERROR` | 처리되지 않은 예외 |

## 인증 (`AuthErrorCode`, `TokenErrorCode`)

초기에 만든 번호 접미사 형식이다. 그대로 두고 새 코드는 `도메인_HTTP상태`로 만든다.

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `AUTH_001` | 401 | `INVALID_CREDENTIALS` | 휴대폰 번호 또는 비밀번호 불일치 |
| `AUTH_002` | 401 | `EXPIRED_ACCESS_TOKEN` | |
| `AUTH_003` | 401 | `INVALID_ACCESS_TOKEN` | |
| `AUTH_004` | 401 | `INVALID_REFRESH_TOKEN` | 재로그인 필요 |
| `AUTH_005` | 403 | `INACTIVE_USER` | 이용할 수 없는 계정 |
| `AUTH_006` | 503 | `TOKEN_STORE_UNAVAILABLE` | Redis 장애 |
| `AUTH_007` | 409 | `DUPLICATE_REISSUE` | 같은 refresh 토큰으로 중복 재발급 |

## 회원 (`UserErrorCode`)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `USER_001` | 409 | `DUPLICATE_PHONE` | 이미 가입된 휴대폰 번호 (`requestPhoneVerification`에서도 사용, #143. `requestPhoneChange`/`verifyPhoneChange`에서 이미 다른 회원이 쓰는 번호일 때도 사용, #146) |
| `USER_404` | 404 | `NOT_FOUND` | 회원 없음 (알림 설정 변경 시 사용, #48) |
| `USER_403` | 403 | `PHONE_NOT_VERIFIED` | `/auth/signup`에서 이 번호를 `verifyPhone`으로 확인한 적 없거나 확인 후 10분이 지남 (#143) |
| `USER_409` | 409 | `REPRESENTATIVE_ORGANIZATION_REMAINS` | `withdraw` 호출 시 대표자로 있는 단체가 남아 있음 (#142) |
| `USER_429` | 429 | `TOO_MANY_REQUESTS` | `requestPhoneVerification`을 60초 안에 다시 요청 (#143). `requestPhoneChange`도 같은 코드 사용 (#146) |

## 파일 (`FileErrorCode`)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `FILE_413` | 413 | `FILE_TOO_LARGE` | presigned URL 발급 시 신고한 size가 purpose별 허용 용량 초과 |
| `FILE_415` | 415 | `UNSUPPORTED_FILE_TYPE` | presigned URL 발급 시 contentType이 purpose가 허용하지 않는 타입 |

## 단체 (`OrganizationErrorCode`, PR #40)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `ORG_402` | 402 | `SUBSCRIPTION_REQUIRED` | 이용권 없는 단체의 유료 기능 호출 (A 이용권에서 사용, `publishPosting`에서도 사용, #65) |
| `ORG_404` | 404 | `ORGANIZATION_NOT_FOUND` | 단체 없음. 심사 전이거나 반려된 단체를 소속이 아닌 사람이 상세 조회할 때도 같음 |
| `ORG_409` | 409 | `CONFLICT` | `reason`으로 구분 (`OrganizationConflictReason`, #70) |
| `ORG_429` | 429 | `TOO_MANY_REQUESTS` | `requestOrganizationEmailVerification`을 60초 안에 다시 요청 (#161) |

## 디스코드 (`DiscordErrorCode`, #70)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `DISCORD_401` | 401 | `INVALID_SIGNATURE` | `POST /api/discord/interactions`의 Ed25519 서명 헤더가 없거나 body와 맞지 않음. 공개 키 설정이 비어 있을 때도 같음 |

## 운영진 (`MemberErrorCode`, PR #58, #60, #61)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `MEMBER_404` | 404 | `MEMBER_NOT_FOUND` | 운영진 없음, 이미 내보낸 운영진, 없는 초대 코드, 없는 초대 id, 대표자 인수 요청. 그 단체 소속이 아닌 사람이 `removeMember`를 부르면 있어도 같음 |
| `MEMBER_409` | 409 | `MEMBER_CONFLICT` | 지금 운영진 상태로는 처리할 수 없음 (`MemberReason`으로 구분) |
| `MEMBER_410` | 410 | `INVITATION_EXPIRED` | 만료된 개인 초대나 공용 링크 |

## 팀 (`TeamErrorCode`, PR #60)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `TEAM_409` | 409 | `TEAM_IN_USE` | 공고 포지션이 쓰는 팀을 삭제하려 함 |

## 알림 (`NotificationErrorCode`, #48)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `NOTIFICATION_403` | 403 | `FORBIDDEN` | `markNotificationsRead`에 본인 알림이 아닌 id가 섞여 있음 |

## 공고 (`PostingErrorCode`, #65)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `POSTING_404` | 404 | `NOT_FOUND` | 공고 없음. DRAFT인데 그 단체 운영진이 아니면 있어도 이 코드로 숨김. 스크랩·신고 대상 조회에도 똑같이 적용 (#74) |
| `POSTING_409` | 409 | `CONFLICT` | `reason`으로 구분 (`PostingConflictReason`) |
| `POSTING_400` | 400 | `INVALID_INPUT` | `publishPosting`에서 필수 단계 누락. `fieldErrors`에 어느 단계인지 담김. `updatePosting`도 저장 전에 같은 검증을 함 (#156) |

## 공고 신고 (`ReportErrorCode`, #74)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `REPORT_409` | 409 | `CONFLICT` | 같은 회원이 같은 공고를 두 번 신고. 상황이 하나뿐이라 reason 없음 |
| `COMMON_400` | 400 | `INVALID_INPUT` | `reportPosting`의 `detail`이 300자 초과 (#74) |

## 지원서 (`ApplicationErrorCode`, #69)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `APPLICATION_403` | 403 | `FORBIDDEN` | `reason`으로 구분 (`ApplicationForbiddenReason`) |
| `APPLICATION_404` | 404 | `NOT_FOUND` | 지원서 없음 |
| `APPLICATION_409` | 409 | `CONFLICT` | `reason`으로 구분 (`ApplicationConflictReason`) |
| `APPLICATION_400` | 400 | `INVALID_INPUT` | `submitApplication`에서 필수 문항 누락·글자 수·선택지·첨부 개수 위반이거나 면접 공고인데 `availableTimes`를 안 고름(필드 `availableTimes`) 또는 공고가 `profilePhotoRequired`인데 프로필 사진이 없음(필드 `profileImage`). `fieldErrors`에 questionId별 또는 위 필드명으로 메시지가 담김 (#159). 또는 `reason`으로 구분 (`ApplicationInputReason`): `saveApplicationDraft`에서 포지션별 모집인데 `positionId` 없이 저장(`POSITION_REQUIRED`, #168) |

## 학교 인증 (`SchoolErrorCode`, #76)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `SCHOOL_404` | 404 | `NOT_FOUND` | 메일 도메인이나 schoolId로 학교를 못 찾음 |
| `SCHOOL_400` | 400 | `INVALID_INPUT` | `reason`으로 구분 (`SchoolInputReason`). `verifySchoolEmail`의 인증번호 불일치/만료는 에러 대신 `false`를 반환함 |
| `SCHOOL_409` | 409 | `CONFLICT` | `reason`으로 구분 (`SchoolConflictReason`) |
| `SCHOOL_429` | 429 | `TOO_MANY_REQUESTS` | `requestSchoolEmailVerification`을 60초 안에 다시 요청 |

## 메일 (`MailErrorCode`, #76)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `MAIL_503` | 503 | `SEND_FAILED` | `MailTaskPublisher`가 worker에 발송 작업을 못 올림, 또는 worker의 `SesMailSender`가 SES 호출에 실패(이 경우는 로그로만 남고 호출자에게는 안 전달됨) |

## 문자 (`SmsErrorCode`, #143)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `SMS_503` | 503 | `SEND_FAILED` | `SmsTaskPublisher`가 worker에 발송 작업을 못 올림, 또는 worker의 `SolapiSmsSender`가 SOLAPI 호출에 실패(이 경우는 로그로만 남고 호출자에게는 안 전달됨) |

## 면접 (`InterviewErrorCode`, #106, #107)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `INTERVIEW_404` | 404 | `NOT_FOUND` | 면접 칸이 없거나 그 공고의 칸이 아님 (#107) |
| `INTERVIEW_409` | 409 | `CONFLICT` | `reason`으로 구분 (`InterviewConflictReason`) |

## 메시지 (`MessageErrorCode`, #95)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `MESSAGE_409` | 409 | `CONFLICT` | `reason`으로 구분 (`MessageConflictReason`) |
| `MESSAGE_422` | 422 | `NOT_SENDABLE` | `sendMessages`에서 발송 조건을 못 채움. `reason`으로 구분 (`MessageSendReason`) |

## 평가 (`EvaluationErrorCode`, #90, #91, #108, #109)

| 코드 | HTTP | 상수 | 언제 |
|---|---|---|---|
| `EVALUATION_404` | 404 | `APPLICATION_NOT_FOUND` | 평가할 지원서 없음. 아직 제출 전(DRAFT)인 지원서도 같음. 면접 평가도 같은 코드를 씀(#108) |
| `EVALUATION_409` | 409 | `RESULT_NOT_SELECTABLE` | `setDocResult`, `setFinalResult`에서 아직 결과를 지정할 수 없음. `reason`으로 구분 (`DocResultConflictReason` #91, `FinalResultConflictReason` #109) |
| `EVALUATION_422` | 422 | `RESULT_NOT_CONFIRMABLE` | `confirmDocResult`, `confirmFinalResult`에서 확정 조건이 안 됨. `reason`으로 구분 (`DocResultConfirmReason` #91, `FinalResultConfirmReason` #109) |
| `EVALUATION_423` | 423 | `RESULT_CONFIRMED` | 서류 결과가 확정된 공고의 평가를 저장하거나(#90) 결과를 바꾸거나 다시 확정하려 함(#91). 최종 결과 확정 뒤 최종 결과를 바꾸거나 다시 확정하려 함(#109). 최종 결과 확정 뒤 면접 평가나 면접 질문을 저장하려 함(#108). 서류 결과 확정 뒤 서류 평가자를 지정하려 함(#136) |

## reason enum

같은 코드 안에서 상황을 나누는 값. 응답의 `extensions.reason`에 enum 이름이 들어간다. `BusinessException(errorCode, reason)`
생성자와 `GraphqlExceptionResolver`의 처리는 결정 003에서 #36 몫으로 적어뒀지만 #36이 아직 안 머지돼서 #65에서 먼저 구현함

| enum | 코드 | 값 |
|---|---|---|
| `OrganizationInputReason` | `COMMON_400` | `COUNCIL_LEVEL_NOT_ALLOWED`, `SCHOOL_REQUIRED`, `SCHOOL_NOT_ALLOWED`, `SCHOOL_NOT_FOUND` (#37), `FIELDS_REQUIRED`, `FIELDS_NOT_ALLOWED`, `LINK_URL_INVALID` (#38), `EMAIL_INVALID`(단체 메일 형식이 아니거나 255자 초과), `EMAIL_NOT_VERIFIED`(단체 메일 인증 전이거나 인증한 지 10분이 지남) (#161). `COUNCIL_LEVEL_REQUIRED`는 학생회 세부 구분이 선택이 되면서 없앰 (#161) |
| `OrganizationConflictReason` | `ORG_409` | `ALREADY_REVIEWED`(심사 대기가 아닌 단체를 승인 또는 미승인하려 함, #70), `NAME_DUPLICATED`(미승인되지 않은 단체가 같은 이름을 씀), `EMAIL_ALREADY_USED`(미승인되지 않은 단체가 같은 메일을 씀), `EMAIL_ALREADY_CONFIRMED`(이미 인증을 마친 메일로 다시 확인), `NOT_APPROVED`(승인 전 단체의 개설 완료 안내 확인), `NOT_REJECTED`(미승인 상태가 아닌 단체를 재등록) (#161) |
| `MemberReason` | `MEMBER_409` | `REPRESENTATIVE` (#58), `ALREADY_MEMBER`, `ALREADY_INVITED`, `ALREADY_HANDLED` (#60), `TRANSFER_IN_PROGRESS` (#61) |
| `MemberInputReason` | `COMMON_400` | `CONTACT_INVALID`, `NO_TEAM_ORGANIZATION`, `TEAM_NOT_FOUND`, `TEAM_NAME_INVALID`, `TEAM_DUPLICATED` (#60), `TRANSFER_TO_SELF` (#61) |
| `PostingConflictReason` | `POSTING_409` | `NOT_DRAFT`(DRAFT 아닌 공고 수정 또는 삭제), `ALREADY_PUBLISHED`(이미 게시된 공고 재게시), `INVALID_STATUS_TRANSITION`(정해진 다음 단계가 아님, #66), `DOC_RESULT_NOT_CONFIRMED`(서류 결과 미확정, #66), `FINAL_RESULT_NOT_CONFIRMED`(최종 결과 미확정, #66), `NOT_RECRUITING`(모집 기간이 아님, #69), `NOT_PUBLISHED`(updatePosting을 DRAFT 공고에 호출, #156), `POSTING_ENDED`(updatePosting을 ENDED 공고에 호출, #156) |
| `ApplicationConflictReason` | `APPLICATION_409` | `ALREADY_SUBMITTED`(이미 제출된 지원서를 다시 저장·제출하려 함, #69), `CONCURRENT_SAVE`(동시 요청으로 지원서가 막 생성됨, 다시 요청하면 됨, #69) |
| `ApplicationForbiddenReason` | `APPLICATION_403` | `SCHOOL_NOT_VERIFIED`(학교 인증을 하지 않은 회원, #69) |
| `ApplicationInputReason` | `COMMON_400` | `POSITION_FROM_ANOTHER_POSTING`, `QUESTION_FROM_ANOTHER_POSTING`, `QUESTION_NOT_FOR_POSITION`, `AVAILABLE_TIME_NOT_OPEN`(면접 가능 시간이 열려 있는 블록의 시작 시각이 아님. `selectInterviewTimes`도 같은 값을 씀, #106), `ATTACHMENT_NOT_ALLOWED_FOR_QUESTION_TYPE`(FILE_LINK가 아닌 문항에 첨부를 보냄), `INVALID_ATTACHMENT_URL`(LINK가 http/https가 아니거나 FILE이 presigned 경로가 아님) (#69), `ATTACHMENT_TYPE_NOT_ALLOWED`(LINK인데 문항이 `acceptLink`를 안 받거나, FILE인데 문항이 `acceptFile`을 안 받거나 fileKey 확장자가 `fileTypes`에 없음, #167) |
| `InterviewInputReason` | `COMMON_400` | `NO_INTERVIEW`(면접 없는 공고. 면접 질문, 면접 평가, 면접 평가 취합도 같은 값을 씀, #108), `AVAILABLE_TIMES_REQUIRED`(면접 가능 시간을 하나도 안 고름) (#106), `INTERVIEW_SETTING_REQUIRED`(공고의 면접 설정이 덜 채워져 타임테이블을 만들 수 없음), `START_AT_REQUIRED`(칸을 id 없이 가리키는데 시작 시각이 없음), `SLOT_NOT_OPEN`(칸의 시작 시각이 열려 있는 블록이 아님), `TRACK_OUT_OF_RANGE`(면접실 열 번호가 범위 밖이거나 그 시각에 빈 열이 없음), `APPLICANTS_REQUIRED`(빈 칸에 처음 배정하는데 지원자가 없음), `APPLICANT_NOT_ELIGIBLE`(이 공고의 서류 합격자가 아닌 지원서를 배정하려 함), `INTERVIEWER_NOT_MEMBER`(이 단체 소속이 아닌 운영진을 면접관으로 넣으려 함) (#107) |
| `InterviewConflictReason` | `INTERVIEW_409` | `TIMETABLE_CONFIRMED`(타임테이블 확정 뒤 면접 가능 시간을 바꾸거나 타임테이블을 다시 생성하려 함, #106, #107), `ALREADY_CONFIRMED`(이미 확정했고 수정 모드도 아닌데 다시 확정하려 함), `NO_ASSIGNED_APPLICANT`(배정된 지원자가 없어 확정 불가), `UNASSIGNED_APPLICANT_REMAINS`(미배정 지원자가 남아 확정 불가), `EDIT_MODE_REQUIRED`(확정 뒤 수정 모드가 아닌데 배정, 면접관, 면접실 열을 바꾸려 함), `NOT_CONFIRMED`(확정 전인데 수정 모드에 들어가려 함), `NOT_EDITING`(수정 모드가 아닌데 수정을 취소하려 함), `INTERVIEWER_TIME_OVERLAP`(면접관이 시간이 겹치는 다른 칸에 있음) (#107) |
| `SchoolInputReason` | `SCHOOL_400` | `CODE_MISMATCH`(인증번호가 다름), `CODE_EXPIRED`(5분이 지났거나 틀린 횟수가 많아 서버가 먼저 지움, `verifySchoolEmail`은 던지지 않고 `false`만 반환), `EMAIL_NOT_VERIFIED`(`/auth/signup`에서 이 메일을 `verifySchoolEmail`로 확인한 적 없거나 확인 후 10분이 지남) (#76) |
| `SchoolConflictReason` | `SCHOOL_409` | `ALREADY_VERIFIED`(이미 학교 인증된 회원이 다시 인증 시도), `EMAIL_ALREADY_VERIFIED`(그 학교 메일이 이미 다른/같은 회원의 APPROVED 인증에 쓰임, 로그인 없이도 걸림), `EMAIL_ALREADY_CONFIRMED`(이미 `verifySchoolEmail`로 확인을 마친 메일로 다시 확인 시도, 가입 전 임시 상태) (#76) |
| `MessageConflictReason` | `MESSAGE_409` | `RESULT_NOT_CONFIRMED`(그 type의 결과 확정 전, FINAL_RESULT는 #109), `ALREADY_SENT`(이미 SENDING 또는 SENT인 메시지를 수정하거나 다시 발송하려 함), `CONCURRENT_SAVE`(같은 대상의 첫 저장이 동시에 들어옴, 다시 요청하면 됨) (#95), `POSTING_NOT_PUBLISHED`(`sendNotice`를 게시 전(DRAFT) 공고에 호출, #105) |
| `MessageSendReason` | `MESSAGE_422` | `MESSAGE_NOT_SAVED`(저장한 초안 없음), `EMPTY_MESSAGE`(제목 또는 본문이 빈 값), `NO_RECIPIENTS`(받는 사람 0명), `NO_SENDABLE_RECIPIENTS`(받는 사람 전원이 이메일 경고, 결과 안내만. `sendNotice`는 막지 않고 알림만 보냄, #192) (#95), 면접 공고의 서류 합격 안내에서 `TIMETABLE_NOT_CONFIRMED`(타임테이블 확정 전), `TIMETABLE_EDITING`(확정 후 수정 중), `INTERVIEW_LOCATION_MISSING`(장소가 빈 면접이 있음) (#165) |
| `MessageInputReason` | `COMMON_400` | `UNSUPPORTED_TYPE`(type이 DOC_RESULT, FINAL_RESULT가 아님), `INVALID_TARGET`(target이 PASS/FAIL이 아님), `SUBJECT_REQUIRED`, `SUBJECT_TOO_LONG`(제목 1~100자), `BODY_REQUIRED`, `BODY_TOO_LONG`(본문 1~1,000자), `TARGETS_REQUIRED`(발송 대상이 비어 있음), `DUPLICATE_TARGET`(같은 대상이 두 번) (#95) |
| `DocEvaluationInputReason` | `COMMON_400` | `OPINION_REQUIRED`(저장인데 의견이 없음), `SCORE_REQUIRED`(저장인데 적용 문항 점수가 빠짐), `INVALID_SCORE`(점수가 1~5가 아님), `MEMO_TOO_LONG`(메모 300자 초과), `QUESTION_NOT_IN_POSTING`(이 지원서에 적용되지 않는 문항) (#90) |
| `InterviewQuestionInputReason` | `COMMON_400` | `CONTENT_REQUIRED`(질문 내용이 빔), `CONTENT_TOO_LONG`(300자 초과), `POSITION_NOT_IN_POSTING`(이 공고의 포지션이 아님), `QUESTION_NOT_IN_POSTING`(수정하려는 질문 id가 이 공고의 질문이 아니거나 한 요청에 두 번 나옴), `POSTING_NOT_PUBLISHED`(임시저장 공고) (#108) |
| `ReviewerInputReason` | `COMMON_400` | `POSTING_NOT_PUBLISHED`(임시저장 공고), `POSITION_NOT_IN_POSTING`(이 공고의 포지션이 아님), `POSITION_DUPLICATED`(같은 포지션이나 전체 포지션이 한 요청에 두 번), `MEMBER_NOT_IN_ORGANIZATION`(이 단체에 소속 중인 운영진이 아님) (#136) |
| `InterviewEvaluationInputReason` | `COMMON_400` | `OPINION_REQUIRED`(저장 버튼인데 의견이 없음), `SCORE_REQUIRED`(저장 버튼인데 점수를 안 매긴 등록 질문이 있음), `INVALID_SCORE`(점수가 1~5가 아님), `MEMO_TOO_LONG`(종합 메모나 질문별 메모 300자 초과), `QUESTION_NOT_IN_POSTING`(이 지원서에 적용되지 않는 등록 질문), `QUESTION_REQUIRED`(질문 id와 즉석 질문 중 하나만 채워야 함), `QUESTION_TOO_LONG`(즉석 질문 300자 초과) (#108) |
| `DocResultConflictReason` | `EVALUATION_409` | `NOT_DOC_REVIEW`(공고가 서류 평가 단계가 아님), `NOT_ALL_SAVED`(운영진 전원이 평가를 저장하기 전) (#91) |
| `DocResultConfirmReason` | `EVALUATION_422` | `NOT_DOC_REVIEW`(공고가 서류 평가 단계가 아님), `NO_APPLICANTS`(제출된 지원서 없음), `NOT_ALL_EVALUATED`(평가가 덜 끝난 지원자가 있음), `RESULT_NOT_SELECTED`(결과를 안 고른 지원자가 있음), `HOLD_REMAINING`(보류가 남음). 여러 개에 걸리면 이 순서로 먼저 걸리는 것 하나 (#91) |
| `FinalResultConflictReason` | `EVALUATION_409` | `NOT_RESULT_STAGE`(최종 결과를 고르는 단계가 아님. 면접 공고는 INTERVIEW, 면접 없는 공고는 서류 결과 확정 뒤 DOC_REVIEW 또는 DOC_RESULT_NOTICE), `NOT_DOC_PASSED`(서류 합격자가 아닌 지원서가 섞임) (#109) |
| `FinalResultConfirmReason` | `EVALUATION_422` | `NOT_RESULT_STAGE`(최종 결과를 고르는 단계가 아님), `RESULT_NOT_SELECTED`(최종 결과를 안 고른 서류 합격자가 남음). 이 순서로 먼저 걸리는 것 하나 (#109) |

## fieldErrors를 응답에 담는 BusinessException

Bean Validation(`@Valid`, `ConstraintViolationException`)이 아닌 서비스 레벨 검증도 `extensions.fieldErrors`로
필드별 메시지를 보내야 할 때는 `BusinessException.withFieldErrors(List<FieldErrorResponse>)`를 쓴다 (#65에서
`FieldErrorResponse`를 api에서 common으로 옮기고 추가함). `addContext`와 달리 응답에 실제로 포함된다.
