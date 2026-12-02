package com.mozip.global.redis;

// 메일 작업 메시지의 type 필드. 전달 방식이 둘로 나뉨
public enum WorkerTaskType {
	// MailTaskStream(Redis Stream)으로 보냄. 실패하면 최초 시도 포함 총 4번까지 재시도 후 DLQ로 이동
	SEND_MAIL,
	// Streams로 전달하며 현재 코드와 만료를 확인한다. 전환 기간에는 레거시 Pub/Sub도 수신한다.
	SCHOOL_VERIFICATION_MAIL,
	// Streams로 전달하며 현재 코드와 만료를 확인한다. 불확실한 발송은 자동 재발송하지 않는다.
	PHONE_VERIFICATION_SMS,
	// MailTaskStream(Redis Stream)으로 보냄. SEND_MAIL과 같은 재시도/DLQ 규칙이지만 전달 건(deliveryId)이 있어
	// 보내기 전 PENDING인지 확인하고, 보낸 뒤 MessageDelivery/Message 상태를 worker가 직접 바꿈
	MESSAGE_DELIVERY
}
