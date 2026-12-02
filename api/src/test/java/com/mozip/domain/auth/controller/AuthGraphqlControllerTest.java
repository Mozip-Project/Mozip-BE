package com.mozip.domain.auth.controller;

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
import org.springframework.graphql.test.tester.HttpGraphQlTester;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 것: 인증 미들웨어가 로그인 안 한 요청을 막는지, 바뀐 비밀번호로 실제 로그인 검증이 통과하는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class AuthGraphqlControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Test
	@DisplayName("로그인 없이 changePassword를 부르면 COMMON_401이다")
	void changePasswordRequiresLogin() {
		graphQlTester.document("""
			mutation {
				changePassword(input: { currentPassword: "mozip1234", newPassword: "newPass1" })
			}
			""")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("현재 비밀번호가 다르면 AUTH_001로 응답한다")
	void changePasswordRejectsWrongCurrentPassword() {
		User user = createUser("mozip1234");

		asUser(user).document("""
			mutation {
				changePassword(input: { currentPassword: "wrong-password", newPassword: "newPass1" })
			}
			""")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "AUTH_001"));
	}

	@Test
	@DisplayName("비밀번호를 바꾸면 true를 반환하고, 새 비밀번호로 암호화된 값이 저장된다")
	void changePasswordSucceeds() {
		User user = createUser("mozip1234");

		asUser(user).document("""
			mutation {
				changePassword(input: { currentPassword: "mozip1234", newPassword: "newPass1" })
			}
			""")
			.execute()
			.path("changePassword").entity(Boolean.class).isEqualTo(true);

		User updated = userRepository.findById(user.getId()).orElseThrow();
		assertThat(passwordEncoder.matches("newPass1", updated.getPassword())).isTrue();
		assertThat(passwordEncoder.matches("mozip1234", updated.getPassword())).isFalse();
	}

	private User createUser(String rawPassword) {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
		return userRepository.save(
			User.create(phone, passwordEncoder.encode(rawPassword), "테스트", false, LocalDateTime.now()));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
