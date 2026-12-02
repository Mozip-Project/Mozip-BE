package com.mozip.domain.message.service;

import com.mozip.domain.message.dto.MessageTemplate;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.entity.MessageType;

// 결과 안내 기본 문구. 운영진이 고치기 전 초안과 초기화에 쓰이며 {이름} 같은 변수는 발송 때 지원자별로 치환됨
public final class ResultMessageTemplates {

	private static final String DOC_RESULT_SUBJECT = "%s 서류 전형 결과 안내";
	private static final String DOC_RESULT_PASS_BODY = "{이름}님, %s 서류 전형에 합격하셨습니다. "
		+ "이후 일정은 추후 안내드리겠습니다. 궁금한 점은 언제든 문의해 주세요.";
	// 면접이 있는 공고의 서류 합격 문구. 면접 일시와 장소는 타임테이블 배정에서 채움
	private static final String DOC_RESULT_PASS_INTERVIEW_BODY = "{이름}님, %s 서류 전형에 합격하셨습니다.\n"
		+ "면접은 {면접 일시}, {면접 장소}에서 진행됩니다.\n\n궁금한 점은 언제든 문의해 주세요.";
	private static final String DOC_RESULT_FAIL_BODY = "{이름}님, %s에 관심을 갖고 지원해 주셔서 감사합니다. "
		+ "아쉽게도 이번 서류 전형에서는 함께하지 못하게 되었습니다. 다음 기회에 다시 만나길 바랍니다.";

	private static final String FINAL_RESULT_SUBJECT = "%s 최종 결과 안내";
	private static final String FINAL_RESULT_PASS_BODY = "{이름}님, %s에 최종 합격하셨습니다. "
		+ "함께하게 되어 기쁩니다. 이후 활동 일정은 추후 안내드리겠습니다.";
	private static final String FINAL_RESULT_FAIL_BODY = "{이름}님, %s에 관심을 갖고 지원해 주셔서 감사합니다. "
		+ "아쉽게도 이번에는 함께하지 못하게 되었습니다. 다음 기회에 다시 만나길 바랍니다.";

	private ResultMessageTemplates() {
	}

	// type은 DOC_RESULT 또는 FINAL_RESULT. 다른 type은 MessageService에서 먼저 막힘
	public static MessageTemplate of(MessageType type, MessageTarget target, String organizationName,
		boolean hasInterview) {
		boolean pass = target == MessageTarget.PASS;
		if (type == MessageType.FINAL_RESULT) {
			String body = pass ? FINAL_RESULT_PASS_BODY : FINAL_RESULT_FAIL_BODY;
			return new MessageTemplate(FINAL_RESULT_SUBJECT.formatted(organizationName),
				body.formatted(organizationName));
		}
		String passBody = hasInterview ? DOC_RESULT_PASS_INTERVIEW_BODY : DOC_RESULT_PASS_BODY;
		String body = pass ? passBody : DOC_RESULT_FAIL_BODY;
		return new MessageTemplate(DOC_RESULT_SUBJECT.formatted(organizationName), body.formatted(organizationName));
	}

}
