package com.mozip.domain.evaluation.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.mozip.domain.evaluation.entity.Reviewer;
import com.mozip.domain.posting.entity.Posting;

public interface ReviewerRepository extends JpaRepository<Reviewer, Long> {

	List<Reviewer> findAllByPostingOrderById(Posting posting);

	// 공고 삭제 시 함께 지움 (fk_reviewers_posting_id)
	void deleteAllByPosting(Posting posting);

}
