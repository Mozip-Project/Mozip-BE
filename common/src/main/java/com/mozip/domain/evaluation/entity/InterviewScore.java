package com.mozip.domain.evaluation.entity;

// 질문 하나에 남긴 점수와 메모. interview_evaluations.scores(jsonb) 배열의 원소
// 등록된 질문이면 questionId, 면접 중 즉석으로 한 질문이면 customQuestion 중 하나만 채움
public record InterviewScore(Long questionId, String customQuestion, Integer score, String memo) {

	public static final int MIN_SCORE = 1;
	public static final int MAX_SCORE = 5;
	public static final int CUSTOM_QUESTION_MAX_LENGTH = 300;
	public static final int MEMO_MAX_LENGTH = 300;

	public InterviewScore {
		boolean registered = questionId != null;
		boolean custom = customQuestion != null && !customQuestion.isBlank();
		if (registered == custom) {
			throw new IllegalArgumentException("등록된 질문과 즉석 질문 중 하나만 있어야 합니다.");
		}
		if (custom && customQuestion.length() > CUSTOM_QUESTION_MAX_LENGTH) {
			throw new IllegalArgumentException("즉석 질문은 300자를 넘을 수 없습니다.");
		}
		if (score != null && (score < MIN_SCORE || score > MAX_SCORE)) {
			throw new IllegalArgumentException("점수는 1~5점이어야 합니다.");
		}
		if (memo != null && memo.length() > MEMO_MAX_LENGTH) {
			throw new IllegalArgumentException("질문별 메모는 300자를 넘을 수 없습니다.");
		}
		if (!custom) {
			customQuestion = null;
		}
	}

	// 점수를 안 쓰는 공고에 저장할 때 점수만 지움
	public InterviewScore withoutScore() {
		return new InterviewScore(questionId, customQuestion, null, memo);
	}

}
