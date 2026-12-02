package com.mozip.domain.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.OrganizationTestFixtures;
import com.mozip.domain.organization.dto.CreateOrganizationInput;
import com.mozip.domain.organization.dto.ResubmitOrganizationInput;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.service.OrganizationService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;

// 단체 생성과 재등록이 커밋된 뒤에만 리스너가 돌기 때문에 @Transactional을 붙이지 않음 (데이터가 남아 unique 값은 난수로)
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "discord.review-channel-id=review-channel")
class OrganizationReviewRequestListenerTest {

	@Autowired
	private OrganizationService organizationService;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private OrganizationEmailVerificationCodeRepository emailCodeRepository;

	@MockitoBean
	private DiscordClient discordClient;

	@MockitoBean
	private FileService fileService;

	private User user;
	private School school;
	private String name;

	@BeforeEach
	void setUp() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
		user = userRepository.save(User.create(phone, "encoded", "김대표", false, LocalDateTime.now()));
		school = schoolRepository.save(School.create("심사테스트대학교", null));
		name = OrganizationTestFixtures.randomName();
	}

	@Test
	@DisplayName("단체를 만들면 커밋 후 심사 채널에 단체 정보와 승인/미승인 버튼이 담긴 메시지를 보낸다")
	@SuppressWarnings("unchecked")
	void sendsReviewRequest() {
		Organization organization = create(input());

		ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
		verify(discordClient).createMessage(eq("review-channel"), payload.capture());

		Map<String, Object> embed = ((List<Map<String, Object>>)payload.getValue().get("embeds")).getFirst();
		List<Map<String, Object>> fields = (List<Map<String, Object>>)embed.get("fields");
		assertThat(fields).extracting(field -> field.get("name"), field -> field.get("value"))
			.containsExactly(
				tuple("단체 이름", name),
				tuple("유형", "동아리"),
				tuple("범위", "교내"),
				tuple("학교", "심사테스트대학교"),
				tuple("대표자", "김대표 (회원 id " + user.getId() + ")"),
				tuple("단체 메일", organization.getEmail()),
				tuple("증빙 링크", "https://example.com/proof"),
				tuple("증빙 파일", "없음"));

		Map<String, Object> row = ((List<Map<String, Object>>)payload.getValue().get("components")).getFirst();
		List<Map<String, Object>> buttons = (List<Map<String, Object>>)row.get("components");
		assertThat(buttons).extracting(button -> button.get("label"), button -> button.get("custom_id"))
			.containsExactly(
				tuple("승인", "org-review:local:approve:" + organization.getId()),
				tuple("미승인", "org-review:local:reject:" + organization.getId()));
		assertThat(payload.getValue().get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
		assertThat(payload.getValue().get("content")).isEqualTo("**[LOCAL] 단체 등록 심사 요청**");
	}

	@Test
	@DisplayName("증빙 파일 fileKey가 있으면 메시지에 \"증빙 파일 보기\" 버튼이 추가되고 증빙 파일 필드에는 URL을 싣지 않는다")
	@SuppressWarnings("unchecked")
	void sendsReviewRequestWithViewProofButton() {
		String fileKey = "org-proof/2026/02/proof.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(2048L);
		CreateOrganizationInput input = new CreateOrganizationInput(name, OrganizationType.CLUB, null,
			OrganizationScope.CAMPUS, school.getId(), false, "https://example.com/proof", fileKey,
			OrganizationTestFixtures.randomEmail());

		Organization organization = create(input);

		ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
		verify(discordClient).createMessage(eq("review-channel"), payload.capture());
		Map<String, Object> embed = ((List<Map<String, Object>>)payload.getValue().get("embeds")).getFirst();
		List<Map<String, Object>> fields = (List<Map<String, Object>>)embed.get("fields");
		assertThat(fields).extracting(field -> field.get("name"), field -> field.get("value"))
			.contains(tuple("증빙 파일", "아래 \"증빙 파일 보기\" 버튼으로 확인"));

		Map<String, Object> row = ((List<Map<String, Object>>)payload.getValue().get("components")).getFirst();
		List<Map<String, Object>> buttons = (List<Map<String, Object>>)row.get("components");
		assertThat(buttons).extracting(button -> button.get("label"), button -> button.get("custom_id"))
			.containsExactly(
				tuple("승인", "org-review:local:approve:" + organization.getId()),
				tuple("미승인", "org-review:local:reject:" + organization.getId()),
				tuple("증빙 파일 보기", "org-review:local:view-proof:" + organization.getId()));
	}

	@Test
	@DisplayName("미승인된 단체를 다시 등록하면 재등록 제목과 이전 미승인 사유를 담아 심사 요청을 다시 보낸다")
	@SuppressWarnings("unchecked")
	void sendsResubmissionRequest() {
		Organization organization = create(input());
		Organization saved = organizationRepository.findById(organization.getId()).orElseThrow();
		saved.reject("증빙 자료가 확인되지 않습니다.");
		organizationRepository.save(saved);
		clearInvocations(discordClient);

		organizationService.resubmitOrganization(user.getId(), organization.getId(), new ResubmitOrganizationInput(
			name, OrganizationType.CLUB, null, OrganizationScope.CAMPUS, school.getId(), "https://example.com/new",
			null, organization.getEmail()));

		ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
		verify(discordClient).createMessage(eq("review-channel"), payload.capture());
		assertThat(payload.getValue().get("content")).isEqualTo("**[LOCAL] 단체 재등록 심사 요청**");
		Map<String, Object> embed = ((List<Map<String, Object>>)payload.getValue().get("embeds")).getFirst();
		List<Map<String, Object>> fields = (List<Map<String, Object>>)embed.get("fields");
		assertThat(fields).extracting(field -> field.get("name"), field -> field.get("value"))
			.contains(
				tuple("증빙 링크", "https://example.com/new"),
				tuple("이전 미승인 사유", "증빙 자료가 확인되지 않습니다."));
		assertThat(organizationRepository.findById(organization.getId()))
			.get()
			.extracting(Organization::getReviewStatus)
			.isEqualTo(ReviewStatus.PENDING);
	}

	@Test
	@DisplayName("디스코드 클라이언트가 예외를 던져도 단체 생성은 성공하고 PENDING으로 저장된다")
	void discordFailureDoesNotFailCreation() {
		doThrow(new IllegalStateException("디스코드 장애")).when(discordClient).createMessage(anyString(), any());

		Organization organization = create(input());

		verify(discordClient).createMessage(eq("review-channel"), any());
		assertThat(organizationRepository.findById(organization.getId()))
			.get()
			.extracting(Organization::getReviewStatus)
			.isEqualTo(ReviewStatus.PENDING);
		assertThat(memberRepository.existsByOrganizationIdAndUserIdAndRoleAndLeftAtIsNull(organization.getId(),
			user.getId(), MemberRole.REPRESENTATIVE)).isTrue();
	}

	@Test
	@DisplayName("단체 생성이 실패해 롤백되면 심사 요청을 보내지 않는다")
	void noMessageWhenCreationFails() {
		CreateOrganizationInput invalid = OrganizationTestFixtures.input(name, OrganizationType.CLUB, null,
			OrganizationScope.CAMPUS, -1L, false);

		assertThatThrownBy(() -> create(invalid))
			.isInstanceOf(BusinessException.class);

		verifyNoInteractions(discordClient);
	}

	private CreateOrganizationInput input() {
		return new CreateOrganizationInput(name, OrganizationType.CLUB, null, OrganizationScope.CAMPUS,
			school.getId(), false, "https://example.com/proof", null, OrganizationTestFixtures.randomEmail());
	}

	private Organization create(CreateOrganizationInput input) {
		return OrganizationTestFixtures.create(organizationService, emailCodeRepository, user.getId(), input);
	}

}
