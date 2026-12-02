package com.mozip.global.redis;

// 메일 작업 메시지의 type 필드. 전달 방식이 둘로 나뉨
public enum WorkerTaskType {
	// MailTaskStream(Redis Stream)으로 보냄. 실패하면 최초 시도 포함 총 4번까지 재시도 후 DLQ로 이동
	SEND_MAIL,
	// WorkerChannel.TASKS(pub/sub)로 보냄. 재시도 없음. worker가 보낸 뒤 school:verify:status:{email}에 성공/실패만 남김
	SCHOOL_VERIFICATION_MAIL,
	// WorkerChannel.TASKS(pub/sub)로 보냄. 재시도 없음(코드가 금방 만료돼 재요청이 쉬움). 발송 실패 시 phone:verify:code:{phone}만 지움
	PHONE_VERIFICATION_SMS,
	// MailTaskStream(Redis Stream)으로 보냄. SEND_MAIL과 같은 재시도/DLQ 규칙이지만 전달 건(deliveryId)이 있어
	// 보내기 전 PENDING인지 확인하고, 보낸 뒤 MessageDelivery/Message 상태를 worker가 직접 바꿈
	MESSAGE_DELIVERY
}
