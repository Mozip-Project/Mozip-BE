package com.mozip.domain.interview.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewApplicant;
import com.mozip.domain.posting.entity.Posting;

public interface InterviewApplicantRepository extends JpaRepository<InterviewApplicant, Long> {

	@Query("select ia from InterviewApplicant ia join fetch ia.application "
		+ "where ia.interview in :interviews order by ia.id")
	List<InterviewApplicant> findAllWithApplicationByInterviewIn(
		@Param("interviews") Collection<Interview> interviews);

	// 이 지원서가 배정된 면접 칸. 면접 평가 작성 권한을 그 칸의 면접관으로 좁힐 때 씀
	@Query("select ia.interview from InterviewApplicant ia where ia.application = :application")
	List<Interview> findInterviewsByApplication(@Param("application") Application application);

	// 공고의 배정 전부와 그 면접 칸. 서류 결과 안내에서 받는 사람마다 면접 일시와 장소를 붙일 때 씀
	@Query("select ia from InterviewApplicant ia join fetch ia.interview i where i.posting = :posting order by ia.id")
	List<InterviewApplicant> findAllWithInterviewByPosting(@Param("posting") Posting posting);

	// Application.interview 배치 조회(A -> B, ab-boundary.md). 한 지원서는 한 칸에만 배정됨
	@Query("select ia from InterviewApplicant ia join fetch ia.interview where ia.application in :applications")
	List<InterviewApplicant> findAllWithInterviewByApplicationIn(
		@Param("applications") Collection<Application> applications);

	@Query("select ia.application.id from InterviewApplicant ia where ia.interview.posting = :posting")
	List<Long> findApplicationIdsByPosting(@Param("posting") Posting posting);

	@Modifying(flushAutomatically = true)
	@Query("delete from InterviewApplicant ia where ia.interview = :interview")
	void deleteAllByInterview(@Param("interview") Interview interview);

	// 다른 칸으로 옮길 때 이 공고의 기존 배정을 먼저 지움
	@Modifying(flushAutomatically = true)
	@Query("delete from InterviewApplicant ia where ia.application.id in :applicationIds "
		+ "and ia.interview.id in (select i.id from Interview i where i.posting = :posting)")
	void deleteAllByPostingAndApplicationIdIn(@Param("posting") Posting posting,
		@Param("applicationIds") Collection<Long> applicationIds);

	@Modifying(flushAutomatically = true)
	@Query("delete from InterviewApplicant ia "
		+ "where ia.interview.id in (select i.id from Interview i where i.posting = :posting)")
	void deleteAllByPosting(@Param("posting") Posting posting);

}
