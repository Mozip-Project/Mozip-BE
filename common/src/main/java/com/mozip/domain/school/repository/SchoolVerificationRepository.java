package com.mozip.domain.school.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.mozip.domain.school.entity.SchoolVerification;
import com.mozip.domain.school.entity.SchoolVerificationMethod;
import com.mozip.domain.user.entity.User;
import com.mozip.global.common.ReviewStatus;

public interface SchoolVerificationRepository extends JpaRepository<SchoolVerification, Long> {

	boolean existsByEmailAndStatus(String email, ReviewStatus status);

	// Me.schoolEmail에서 씀. 메일 인증으로 승인된 가장 최근 이력의 email을 보여줌
	Optional<SchoolVerification> findTopByUserAndMethodAndStatusOrderByCreatedAtDesc(User user,
		SchoolVerificationMethod method, ReviewStatus status);

}
