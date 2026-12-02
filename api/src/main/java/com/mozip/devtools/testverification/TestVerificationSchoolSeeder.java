package com.mozip.devtools.testverification;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.mozip.devtools.seed.SeedFixtures;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// email-domain으로 학교 메일 인증을 테스트하려면 그 도메인의 School이 있어야 함. auth.bypass의 SeedRunner와는 별개로
// 동작해야 하므로, test-verification이 켜져 있으면 auth.bypass 상태와 상관없이 여기서 직접 만들어 둠
// (auth.bypass도 같이 켜져 있으면 SeedRunner가 같은 도메인으로 먼저 만들어 둘 수 있어 findByEmailDomain으로 먼저 확인함)
@Slf4j
@Component
@RequiredArgsConstructor
public class TestVerificationSchoolSeeder implements ApplicationRunner {

	private final TestVerificationProperties properties;
	private final SchoolRepository schoolRepository;

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		if (!properties.enabled() || !StringUtils.hasText(properties.emailDomain())) {
			return;
		}
		if (schoolRepository.findByEmailDomain(properties.emailDomain()).isPresent()) {
			return;
		}
		School school = schoolRepository.save(School.create(SeedFixtures.SCHOOL_NAME, properties.emailDomain()));
		log.warn("테스트용 학교 메일 인증 대상 학교 준비: schoolId={}, emailDomain={}", school.getId(), properties.emailDomain());
	}

}
