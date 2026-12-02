package com.mozip.devtools.testverification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.mozip.TestcontainersConfiguration;
import com.mozip.devtools.seed.SeedFixtures;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;

// auth.bypass 없이(SeedRunner가 돌지 않아도) test-verification만 켜져 있으면 테스트 도메인 학교가 만들어지는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"devtools.test-verification.enabled=true",
	"devtools.test-verification.email-domain=seeder.test.fixture"
})
class TestVerificationSchoolSeederTest {

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private TestVerificationSchoolSeeder seeder;

	@Test
	@DisplayName("앱 시작 시 email-domain에 맞는 학교가 만들어진다 (auth.bypass 꺼진 상태에서도)")
	void createsSchoolForConfiguredDomain() {
		School school = schoolRepository.findByEmailDomain("seeder.test.fixture").orElseThrow();

		assertThat(school.getName()).isEqualTo(SeedFixtures.SCHOOL_NAME);
	}

	@Test
	@DisplayName("다시 실행해도 같은 도메인의 학교를 중복으로 만들지 않는다")
	void doesNotDuplicateOnRerun() {
		seeder.run(new DefaultApplicationArguments());

		long count = schoolRepository.findAll().stream()
			.filter(school -> "seeder.test.fixture".equals(school.getEmailDomain()))
			.count();
		assertThat(count).isEqualTo(1);
	}

}
