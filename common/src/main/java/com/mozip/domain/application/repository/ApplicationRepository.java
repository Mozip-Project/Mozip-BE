package com.mozip.domain.application.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.User;

public interface ApplicationRepository extends JpaRepository<Application, Long> {

	// 포지션별 모집. 같은 공고·포지션·회원 지원서는 한 장 (168_application_position_unique.sql)
	Optional<Application> findByPostingAndPositionAndUser(Posting posting, Position position, User user);

	// 통합 모집(position 없음). 같은 공고·회원 지원서는 한 장
	Optional<Application> findByPostingAndPositionIsNullAndUser(Posting posting, User user);

	List<Application> findAllByUserOrderByCreatedAtDesc(User user);

	List<Application> findAllByUserAndStatusOrderByCreatedAtDesc(User user, ApplicationStatus status);

	// B의 서류 평가 대상 조회용 연결 함수(getSubmittedApplications)에서 씀
	List<Application> findAllByPostingAndStatus(Posting posting, ApplicationStatus status);

	// Notification.message 배치 조회(#201)에서 {포지션} 치환에 씀. open-in-view=false라 position까지 같이 당겨와야
	// @BatchMapping에서 Application.getPosition()이 LazyInitializationException 없이 바로 쓰임
	@Query("select a from Application a left join fetch a.position where a.id in :ids")
	List<Application> findAllByIdWithPosition(@Param("ids") Collection<Long> ids);

	// Posting.applicationCount 배치 조회. 공고 id 목록으로 한 번에 group by 해서 N+1을 막음.
	// 같은 지원자가 여러 포지션에 지원해도 1명으로 셈(distinct user), 탈퇴로 철회된 지원서는 제외.
	// 결과는 [postingId, count] 배열. 지원자가 0명인 공고는 행이 없어 호출 쪽에서 0으로 채워야 함
	@Query("select a.posting.id, count(distinct a.user.id) from Application a "
		+ "where a.posting in :postings and a.status = com.mozip.domain.application.entity.ApplicationStatus.SUBMITTED "
		+ "and a.withdrawnAt is null group by a.posting.id")
	List<Object[]> countDistinctApplicantsByPostingIn(@Param("postings") Collection<Posting> postings);

}
