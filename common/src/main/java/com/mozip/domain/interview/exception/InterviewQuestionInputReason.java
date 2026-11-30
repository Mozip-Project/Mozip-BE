package com.mozip.domain.interview.exception;

// 면접 질문 저장 입력 위반 (COMMON_400의 reason)
public enum InterviewQuestionInputReason {

	// 질문 내용이 비었음
	CONTENT_REQUIRED,
	// 질문 내용이 300자를 넘음
	CONTENT_TOO_LONG,
	// 이 공고의 포지션이 아님
	POSITION_NOT_IN_POSTING,
	// 수정하려는 질문 id가 이 공고의 질문이 아니거나 한 요청에 두 번 나옴
	QUESTION_NOT_IN_POSTING,
	// 아직 게시 전(DRAFT)인 공고
	POSTING_NOT_PUBLISHED

}
