package com.mozip.domain.organization.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.mozip.domain.organization.entity.Organization;
import com.mozip.global.common.ReviewStatus;

import jakarta.persistence.LockModeType;

public interface OrganizationRepository extends JpaRepository<Organization, Long> {

	// school까지 같이 로딩 (GraphQL로 Organization을 돌려줄 때 open-in-view=false라 미리 로딩해야 함)
	@Query("select o from Organization o left join fetch o.school where o.id = :id")
	Optional<Organization> findWithSchoolById(@Param("id") Long id);

	// 단체 행을 select for update로 잠금 (학교는 함께 조회하지 않음)
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select o from Organization o where o.id = :id")
	Optional<Organization> lockById(@Param("id") Long id);

	// 이름 중복 확인. name은 앞뒤 공백을 지우고 소문자로 바꿔 넘김. excludedStatus(미승인) 단체와 excludedId 단체는 빼고 셈
	@Query("""
		select count(o) > 0 from Organization o
		where lower(trim(o.name)) = :name and o.reviewStatus <> :excludedStatus and o.id <> :excludedId
		""")
	boolean existsByNormalizedName(@Param("name") String name, @Param("excludedStatus") ReviewStatus excludedStatus,
		@Param("excludedId") Long excludedId);

	// 메일 중복 확인. email은 앞뒤 공백을 지우고 소문자로 바꿔 넘김. 조건은 이름 중복 확인과 같음
	@Query("""
		select count(o) > 0 from Organization o
		where lower(o.email) = :email and o.reviewStatus <> :excludedStatus and o.id <> :excludedId
		""")
	boolean existsByNormalizedEmail(@Param("email") String email, @Param("excludedStatus") ReviewStatus excludedStatus,
		@Param("excludedId") Long excludedId);

}
