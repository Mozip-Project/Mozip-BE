package com.mozip.domain.interview.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.posting.entity.Posting;

public interface InterviewQuestionRepository extends JpaRepository<InterviewQuestion, Long> {

	List<InterviewQuestion> findAllByPostingOrderBySortOrderAscIdAsc(Posting posting);

	// GraphQL Posting.interviewQuestions 배치 조회
	List<InterviewQuestion> findAllByPostingInOrderBySortOrderAscIdAsc(Collection<Posting> postings);

	// 작성 중 공고 삭제 때 같이 지움
	void deleteAllByPosting(Posting posting);

}
