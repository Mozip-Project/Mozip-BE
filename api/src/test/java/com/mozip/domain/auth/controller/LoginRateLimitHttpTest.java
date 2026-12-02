package com.mozip.domain.auth.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.mozip.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"auth.login-limit.account-attempts=2", "auth.login-limit.ip-attempts=10"})
@AutoConfigureMockMvc
class LoginRateLimitHttpTest {
	@Autowired MockMvc mvc;

	@Test @DisplayName("로그인 제한은 HTTP 429와 공통 오류 코드 및 Retry-After를 반환한다")
	void throttledResponse() throws Exception {
		String body = "{\"phone\":\"rate-limit-" + System.nanoTime() + "\",\"password\":\"invalid\"}";
		for (int i = 0; i < 2; i++) {
			mvc.perform(post("/auth/login").contentType("application/json").content(body))
				.andExpect(status().isUnauthorized());
		}
		mvc.perform(post("/auth/login").contentType("application/json").content(body))
			.andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"))
			.andExpect(jsonPath("$.code").value("COMMON_429"));
	}
}
