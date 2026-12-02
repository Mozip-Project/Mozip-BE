package com.mozip.devtools.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.mozip.TestcontainersConfiguration;
import com.mozip.devtools.authbypass.MockAuthenticationFilter;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.security.AdminOnlyTestController;

// AuthBypassIntegrationTest와 설정을 똑같이 맞춰 스프링 컨텍스트를 새로 띄우지 않고 재사용
@SpringBootTest(properties = {"auth.bypass.enabled=true", "auth.cors.allowed-origins=https://allowed.test"})
@Import({TestcontainersConfiguration.class, AdminOnlyTestController.class})
@AutoConfigureMockMvc
class DevOrganizationReviewControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private OrganizationRepository organizationRepository;

	private Long organizationId;

	@BeforeEach
	void setUp() {
		organizationId = organizationRepository.save(Organization.create("개발 심사 동아리", OrganizationType.CLUB, null,
			OrganizationScope.UNION, null, false, "https://example.com/proof", null)).getId();
	}

	@Test
	@DisplayName("관리자 목 계정으로 승인하면 APPROVED가 되고, 이미 처리된 단체는 ORG_409로 막힌다")
	void approve() throws Exception {
		mockMvc.perform(post(url("approve")).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "ADMIN"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data").value("APPROVED"));
		assertThat(reviewStatus()).isEqualTo(ReviewStatus.APPROVED);

		mockMvc.perform(post(url("approve")).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "ADMIN"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ORG_409"));
	}

	@Test
	@DisplayName("관리자 목 계정으로 미승인하면 사유와 함께 REJECTED가 된다")
	void reject() throws Exception {
		mockMvc.perform(post(url("reject")).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "ADMIN")
				.contentType(MediaType.TEXT_PLAIN).content("증빙이 부족합니다."))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data").value("REJECTED"));

		Organization saved = organizationRepository.findById(organizationId).orElseThrow();
		assertThat(saved.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
		assertThat(saved.getRejectReason()).isEqualTo("증빙이 부족합니다.");
	}

	@Test
	@DisplayName("관리자가 아닌 목 계정은 COMMON_403이고 상태는 그대로다")
	void nonAdminForbidden() throws Exception {
		mockMvc.perform(post(url("approve")).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "OPERATOR"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("COMMON_403"));
		assertThat(reviewStatus()).isEqualTo(ReviewStatus.PENDING);
	}

	private String url(String action) {
		return "/api/dev/organizations/" + organizationId + "/" + action;
	}

	private ReviewStatus reviewStatus() {
		return organizationRepository.findById(organizationId).orElseThrow().getReviewStatus();
	}

}
