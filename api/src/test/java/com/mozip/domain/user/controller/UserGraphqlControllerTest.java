package com.mozip.domain.user.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.entity.SchoolVerification;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.school.repository.SchoolVerificationRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 것: 인증 미들웨어가 로그인 안 한 요청을 막는지, withdraw 이후 같은 토큰으로 조회가 막히는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class UserGraphqlControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private SchoolVerificationRepository schoolVerificationRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@Test
	@DisplayName("로그인 없이 updateProfile을 부르면 COMMON_401이다")
	void updateProfileRequiresLogin() {
		graphQlTester.document("""
			mutation { updateProfile(input: {}) { id } }
			""")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("updateProfile로 넘긴 필드만 바뀌어 Me에 반영된다")
	void updateProfileAppliesGivenFields() {
		User user = createUser();

		asUser(user).document("""
			mutation {
				updateProfile(input: { name: "새이름", department: "컴퓨터공학과", grade: THIRD, contactEmail: "new@test.com" }) {
					name
					department
					grade
					contactEmail
				}
			}
			""")
			.execute()
			.path("updateProfile.name").entity(String.class).isEqualTo("새이름")
			.path("updateProfile.department").entity(String.class).isEqualTo("컴퓨터공학과")
			.path("updateProfile.grade").entity(String.class).isEqualTo("THIRD")
			.path("updateProfile.contactEmail").entity(String.class).isEqualTo("new@test.com");
	}

	@Test
	@DisplayName("me의 schoolEmail은 학교 메일 인증(SCHOOL_EMAIL, APPROVED) 이력이 있으면 그 메일이고, 없으면 null이다")
	void meSchoolEmailReflectsEmailVerificationHistory() {
		User verifiedUser = createUser();
		School school = schoolRepository.save(
			School.create("이메일 인증 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		schoolVerificationRepository.save(SchoolVerification.createApprovedEmail(verifiedUser, school,
			"student@skku.edu"));

		asUser(verifiedUser).document("query { me { schoolEmail } }")
			.execute()
			.path("me.schoolEmail").entity(String.class).isEqualTo("student@skku.edu");

		User unverifiedUser = createUser();
		asUser(unverifiedUser).document("query { me { schoolEmail } }")
			.execute()
			.path("me.schoolEmail").valueIsNull();
	}

	@Test
	@DisplayName("로그인 없이 withdraw를 부르면 COMMON_401이다")
	void withdrawRequiresLogin() {
		graphQlTester.document("mutation { withdraw }")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("탈퇴하면 true를 반환하고, 같은 토큰으로 다시 me를 조회하면 AUTH_005로 막힌다")
	void withdrawDeactivatesAccount() {
		User user = createUser();
		HttpGraphQlTester asUser = asUser(user);

		asUser.document("mutation { withdraw }")
			.execute()
			.path("withdraw").entity(Boolean.class).isEqualTo(true);

		asUser.document("query { me { id } }")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "AUTH_005"));
	}

	@Test
	@DisplayName("로그인 없이 requestPhoneChange/verifyPhoneChange를 부르면 COMMON_401이다")
	void phoneChangeRequiresLogin() {
		graphQlTester.document("""
			mutation { requestPhoneChange(newPhone: "01099999999") }
			""")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));

		graphQlTester.document("""
			mutation { verifyPhoneChange(newPhone: "01099999999", code: "123456") }
			""")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("requestPhoneChange로 받은 인증번호로 verifyPhoneChange를 호출하면 phone이 바뀐다")
	void verifyPhoneChangeUpdatesPhone() {
		User user = createUser();
		String newPhone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
		HttpGraphQlTester asUser = asUser(user);

		asUser.document("mutation($newPhone: String!) { requestPhoneChange(newPhone: $newPhone) }")
			.variable("newPhone", newPhone)
			.execute()
			.path("requestPhoneChange").entity(Boolean.class).isEqualTo(true);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + newPhone);

		asUser.document("""
			mutation($newPhone: String!, $code: String!) {
				verifyPhoneChange(newPhone: $newPhone, code: $code)
			}
			""")
			.variable("newPhone", newPhone)
			.variable("code", code)
			.execute()
			.path("verifyPhoneChange").entity(Boolean.class).isEqualTo(true);

		User updated = userRepository.findById(user.getId()).orElseThrow();
		assertThat(updated.getPhone()).isEqualTo(newPhone);
	}

	@Test
	@DisplayName("verifyPhoneChange는 인증번호가 틀리면 에러 없이 false를 반환하고 phone을 바꾸지 않는다")
	void verifyPhoneChangeReturnsFalseForWrongCode() {
		User user = createUser();
		String newPhone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
		HttpGraphQlTester asUser = asUser(user);

		asUser.document("mutation($newPhone: String!) { requestPhoneChange(newPhone: $newPhone) }")
			.variable("newPhone", newPhone)
			.execute();

		asUser.document("""
			mutation($newPhone: String!) {
				verifyPhoneChange(newPhone: $newPhone, code: "000000")
			}
			""")
			.variable("newPhone", newPhone)
			.execute()
			.path("verifyPhoneChange").entity(Boolean.class).isEqualTo(false);

		User unchanged = userRepository.findById(user.getId()).orElseThrow();
		assertThat(unchanged.getPhone()).isEqualTo(user.getPhone());
	}

	private User createUser() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
		return userRepository.save(User.create(phone, "encoded", "테스트", false, LocalDateTime.now()));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
