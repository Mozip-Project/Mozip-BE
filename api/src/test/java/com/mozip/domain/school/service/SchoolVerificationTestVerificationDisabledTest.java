package com.mozip.domain.school.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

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

// devtools.test-verification이 꺼져 있으면 email-domain과 같은 모양의 메일도 그대로(랜덤 코드, PENDING, 실제 발송) 동작하는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"devtools.test-verification.enabled=false",
	"devtools.test-verification.email-domain=test.verify.fixture.disabled"
})
@Transactional
class SchoolVerificationTestVerificationDisabledTest {

	@Autowired
	private SchoolVerificationService schoolVerificationService;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private MailTaskPublisher mailTaskPublisher;

	private School school;

	@BeforeEach
	void setUp() {
		school = schoolRepository.save(School.create(
			"테스트 도메인 비활성 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), "test.verify.fixture.disabled"));
	}

	@Test
	@DisplayName("설정이 꺼져 있으면 테스트 도메인 메일이어도 랜덤 코드로 저장되고 PENDING 표시 후 메일 발송 작업을 넘긴다")
	void testEmailBehavesNormallyWhenDisabled() {
		String email = "student" + ThreadLocalRandom.current().nextInt(1_000_000) + "@" + school.getEmailDomain();

		schoolVerificationService.requestSchoolEmailVerification(null, email);

		String code = redisTemplate.opsForValue().get("school:verify:code:" + email);
		assertThat(code).matches("\\d{6}");
		assertThat(schoolVerificationService.emailVerificationStatus(email))
			.isEqualTo(SchoolEmailVerificationStatus.PENDING);
		verify(mailTaskPublisher).publishSchoolVerificationMail(any(), any(), any());
	}

}
