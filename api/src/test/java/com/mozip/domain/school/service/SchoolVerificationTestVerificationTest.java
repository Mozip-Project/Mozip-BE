package com.mozip.domain.school.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.mail.service.MailTaskPublisher;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.entity.SchoolEmailVerificationStatus;
import com.mozip.domain.school.repository.SchoolRepository;

// devtools.test-verification이 켜졌을 때 SchoolVerificationService가 테스트 도메인 메일과 그 외 메일을 다르게 다루는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"devtools.test-verification.enabled=true",
	"devtools.test-verification.email-domain=test.verify.fixture",
	"devtools.test-verification.code=000000"
})
@Transactional
class SchoolVerificationTestVerificationTest {

	@Autowired
	private SchoolVerificationService schoolVerificationService;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private MailTaskPublisher mailTaskPublisher;

	private School testDomainSchool;
	private School normalSchool;

	@BeforeEach
	void setUp() {
		// test.verify.fixture 학교는 TestVerificationSchoolSeeder가 앱 시작 시 이미 만들어 둠(find-or-create로 재사용)
		testDomainSchool = schoolRepository.findByEmailDomain("test.verify.fixture")
			.orElseGet(() -> schoolRepository.save(School.create(
				"테스트 도메인 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), "test.verify.fixture")));
		normalSchool = schoolRepository.save(School.create(
			"일반 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000),
			"normal" + ThreadLocalRandom.current().nextInt(1_000_000) + ".ac.kr"));
	}

	@Test
	@DisplayName("테스트 도메인 메일이면 고정 코드로 저장되고 바로 SENT로 표시되며 메일 발송 작업을 넘기지 않는다")
	void fixedCodeForTestEmailWithoutPublishing() {
		String email = "student" + ThreadLocalRandom.current().nextInt(1_000_000) + "@"
			+ testDomainSchool.getEmailDomain();

		boolean result = schoolVerificationService.requestSchoolEmailVerification(null, email);

		assertThat(result).isTrue();
		assertThat(redisTemplate.opsForValue().get("school:verify:code:" + email)).isEqualTo("000000");
		assertThat(schoolVerificationService.emailVerificationStatus(email))
			.isEqualTo(SchoolEmailVerificationStatus.SENT);
		verifyNoInteractions(mailTaskPublisher);
	}

	@Test
	@DisplayName("테스트 대상이 아닌 메일은 기존처럼 랜덤 코드로 저장되고 PENDING 표시 후 메일 발송 작업을 넘긴다")
	void randomCodeForNonTestEmailWithPublishing() {
		String email = "student" + ThreadLocalRandom.current().nextInt(1_000_000) + "@"
			+ normalSchool.getEmailDomain();

		boolean result = schoolVerificationService.requestSchoolEmailVerification(null, email);

		assertThat(result).isTrue();
		String code = redisTemplate.opsForValue().get("school:verify:code:" + email);
		assertThat(code).matches("\\d{6}");
		assertThat(code).isNotEqualTo("000000");
		assertThat(schoolVerificationService.emailVerificationStatus(email))
			.isEqualTo(SchoolEmailVerificationStatus.PENDING);
		verify(mailTaskPublisher).publishSchoolVerificationMail(any(), any(), any());
	}

}
