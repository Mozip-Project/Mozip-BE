package com.mozip.domain.evaluation.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewEvaluationStatus;

public interface InterviewEvaluationRepository extends JpaRepository<InterviewEvaluation, Long> {

	Optional<InterviewEvaluation> findByApplicationIdAndMemberId(Long applicationId, Long memberId);

	// 한 지원서에 이 회원이 지금 소속(leftAt null)으로 쓴 면접 평가. 나갔다 다시 들어오면 Member가 새로 생기므로
	// 소속 중인 Member로만 찾아야 많아야 한 건
	@Query("select e from InterviewEvaluation e where e.application.id = :applicationId and e.member.user.id = :userId "
		+ "and e.member.leftAt is null")
	Optional<InterviewEvaluation> findByApplicationIdAndUserId(@Param("applicationId") Long applicationId,
		@Param("userId") Long userId);

	// 면접 평가 취합. 지원서 여러 건의 평가를 상태로 걸러 한 번에 조회
	List<InterviewEvaluation> findAllByApplicationInAndStatus(Collection<Application> applications,
		InterviewEvaluationStatus status);

	// 지원서 한 건의 운영진별 면접 평가. GraphQL 하위 필드가 읽는 지원서, 운영진, 회원, 단체, 팀을 함께 조회
	@Query("select e from InterviewEvaluation e join fetch e.application join fetch e.member m join fetch m.user u "
		+ "left join fetch u.school join fetch m.organization o left join fetch o.school "
		+ "left join fetch m.team t left join fetch t.organization "
		+ "where e.application = :application and e.status = :status order by m.id")
	List<InterviewEvaluation> findAllWithMemberByApplicationAndStatus(@Param("application") Application application,
		@Param("status") InterviewEvaluationStatus status);

}
