package com.mozip.domain.posting.exception;

// POSTING_409의 상황 구분
public enum PostingConflictReason {

	// DRAFT가 아닌 공고를 savePostingDraft로 수정하려 함, 또는 DRAFT가 아닌 공고를 deletePosting하려 함
	NOT_DRAFT,
	// 이미 게시된(DRAFT가 아닌) 공고를 다시 publishPosting하려 함
	ALREADY_PUBLISHED,
	// advancePostingStatus의 to가 정해진 다음 단계가 아님 (DRAFT·ENDED에서 호출, 순서를 건너뜀 등)
	INVALID_STATUS_TRANSITION,
	// DOC_REVIEW에서 DOC_RESULT_NOTICE로 넘기려는데 서류 결과가 아직 확정되지 않음
	DOC_RESULT_NOT_CONFIRMED,
	// FINAL_RESULT로 넘기려는데 최종 결과가 아직 확정되지 않음
	FINAL_RESULT_NOT_CONFIRMED,
	// 모집 기간(RECRUITING 상태이고 recruitStartAt~recruitEndAt 안)이 아닌데 지원서를 저장·제출하려 함
	NOT_RECRUITING,
	// updatePosting을 DRAFT(아직 게시 전) 공고에 호출 (#156)
	NOT_PUBLISHED,
	// updatePosting을 ENDED 공고에 호출 (#156)
	POSTING_ENDED,
	// updatePosting에서 hasInterview를 바꾸려 함 (#156)
	HAS_INTERVIEW_CHANGED,
	// updatePosting에서 제출된 지원서가 있는데 포지션 삭제, 문항 삭제/유형 변경, 면접 시간대 삭제/축소를 하려 함 (#156)
	HAS_SUBMITTED_APPLICATIONS

}
