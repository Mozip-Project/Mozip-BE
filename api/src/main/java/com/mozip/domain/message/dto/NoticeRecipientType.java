package com.mozip.domain.message.dto;

import com.mozip.domain.message.entity.MessageTarget;

// 공지 모달 전용 입력. 값은 MessageTarget(ALL, PASS, FAIL)과 같고 저장할 때 MessageTarget으로 바꿈 (#105)
public enum NoticeRecipientType {

	ALL,
	PASS,
	FAIL;

	public MessageTarget toMessageTarget() {
		return MessageTarget.valueOf(name());
	}

}
