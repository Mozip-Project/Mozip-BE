package com.mozip.domain.evaluation.dto;

// 질문 하나의 점수와 메모. 등록된 질문이면 questionId, 즉석 질문이면 questionText 중 하나만 채움
// 점수 범위와 길이는 reason으로 알려야 해서 어노테이션 대신 서비스에서 검사한다
public record InterviewScoreInput(
	Long questionId,
	String questionText,
	Integer score,
	String memo
) {
}
