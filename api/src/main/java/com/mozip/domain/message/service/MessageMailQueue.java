package com.mozip.domain.message.service;

import java.util.List;

import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;

// 결과 안내/공지 메일 작업 적재. DefaultMessageMailQueue가 실제 구현 (#200, 결정 005)
public interface MessageMailQueue {

	// 발송 시작 트랜잭션 안에서 불림. {이름}/{포지션} 치환에 필요한 값은 여기서 바로 읽어 두고(트랜잭션이
	// 열려 있어야 지연 로딩이 됨), 실제 Redis 적재는 트랜잭션이 커밋된 뒤로 미룸(worker가 아직 안 보이는
	// 전달 건을 읽거나, 커밋 전 적재 뒤 롤백돼 DB에 없는 건으로 메일이 나가는 것을 막기 위함).
	// 커밋 뒤 적재가 실패하면 그 전달 건은 PENDING에 남고 자동 재시도는 없음(로그로만 남음)
	void enqueue(Message message, List<MessageDelivery> deliveries);

}
