# 공고 신고 Discord 알림

`reportPosting`으로 신고가 저장되고 트랜잭션이 커밋되면 가입승인봇이 `#신고-알림`에 접수 알림을 보낸다. 메시지는 `[DEV]` 또는 `[PROD]`로 환경을 표시하고 신고 ID, 공고 ID와 제목, 단체 ID와 이름, 신고자 회원 ID, 신고 사유, 상세 내용, 접수 시각을 담는다. 신고자의 이름, 전화번호, 이메일을 추가로 조회하거나 표시하지 않는다.

## 설정

| 설정 | 용도 |
| --- | --- |
| `DISCORD_ENABLED` | 단체 심사와 신고 알림 공통 사용 여부 |
| `DISCORD_BOT_TOKEN` | 기존 가입승인봇 토큰. 각 네임스페이스의 `mozip-secret`에 보관 |
| `DISCORD_REVIEW_CHANNEL_ID` | 기존 단체 심사 채널 |
| `DISCORD_REPORT_CHANNEL_ID` | 신고 알림 채널. 현재 `1577688268743512085` |
| `DISCORD_ENVIRONMENT` | 메시지의 환경 표시 (`dev`, `prod`) |

개발과 운영 ConfigMap에 신고 채널을 각각 지정한다. 신고 채널을 비우면 신고 알림만 생략하며 단체 심사는 기존 채널을 사용한다. 신고 채널만 지정해도 알림을 보낼 수 있다. 봇에는 새 채널의 **채널 보기**, **메시지 보내기**, **링크 임베드** 권한이 필요하다.

신고 알림은 메시지만 보내므로 Interactions Endpoint URL을 변경할 필요가 없다. 이 기능을 포함한 API 이미지를 배포한 뒤 확인한다. 채널 환경변수만 변경한 경우에도 실행 중인 API 파드를 다시 띄워야 새 값이 반영된다.

## 확인과 장애 대응

개발 환경의 게시된 테스트 공고를 아직 신고하지 않은 테스트 회원으로 아래처럼 신고한다.

```graphql
mutation ReportPosting($postingId: ID!) {
  reportPosting(postingId: $postingId, reason: ETC, detail: "Discord 신고 알림 테스트")
}
```

`true` 응답 후 채널에 `[DEV] 공고 신고 접수` 메시지가 도착하고 신고 ID와 공고 ID가 맞는지 확인한다. 같은 회원이 같은 공고를 다시 신고하면 `REPORT_409`이며 알림을 추가로 보내지 않는다. 저장이 롤백된 신고도 보내지 않는다.

`true`는 신고 접수 성공을 뜻하며 Discord 전달 성공을 보장하지 않는다. 전송 실패는 `공고 신고 디스코드 발송 실패` 로그에 `reportId`, `postingId`와 함께 남고, 신고는 DB에 유지된다. 자동 재시도와 재전송 기능은 없으므로 장애 중 접수된 신고는 해당 ID로 확인한다. 채널 미설정은 `신고 채널 미설정으로 디스코드 발송 생략` 로그로 구분한다.

사용자 입력으로 전체/역할/사용자 멘션이 발생하지 않도록 `allowed_mentions.parse`를 비워 전송한다. 긴 문자열은 DB 원문을 보존하면서 알림 필드만 축약한다. 제한은 [Discord 메시지 문서](https://docs.discord.com/developers/resources/message#embed-limits)를 따른다.

현재 범위는 신고 접수 알림이다. 신고 처리 상태 변경, 공고 숨김/제재, Discord 처리 버튼은 포함하지 않는다. DB 스키마 변경은 없다.
