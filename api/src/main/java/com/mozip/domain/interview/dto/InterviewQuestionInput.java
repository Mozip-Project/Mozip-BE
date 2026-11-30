package com.mozip.domain.interview.dto;

// 면접 질문 한 개. id가 있으면 기존 질문 수정, 없으면 새 질문. 내용 검사는 reason을 알려야 해서 서비스에서 함
public record InterviewQuestionInput(
	Long id,
	// null = 공통 질문
	Long positionId,
	String content
) {
}
