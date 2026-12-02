package com.mozip.domain.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.exception.ApplicationConflictReason;
import com.mozip.domain.application.exception.ApplicationErrorCode;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;

// 동시에 같은 (공고, 포지션, 회원)으로 saveApplicationDraft가 들어와 부분 unique index를 어기는 상황을 흉내냄.
// 실제 DB 레이스 대신 spy로 두 번째 save가 DataIntegrityViolationException을 던지게 만들어서,
// 500이 아니라 APPLICATION_409(CONCURRENT_SAVE)로 바뀌는지만 본다
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ApplicationSaveDraftConcurrentSaveTest {

	@Autowired
	private ApplicationService applicationService;

	@Autowired
	private PostingService postingService;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private UserRepository userRepository;

	@MockitoSpyBean
	private ApplicationRepository applicationRepository;

	@Test
	@DisplayName("동시에 같은 (공고, 포지션, 회원)으로 저장이 들어와 unique index를 어기면 500 대신 APPLICATION_409(CONCURRENT_SAVE)를 던진다")
	void rejectsConcurrentSaveAsConflict() {
		Organization organization = organizationRepository.save(
			Organization.create("동시 저장 테스트 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		User operator = userRepository.save(User.create("01055550001", "encoded", "운영진", false, LocalDateTime.now()));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		User applicant = userRepository.save(User.create("01055550002", "encoded", "지원자", false, LocalDateTime.now()));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("동시 저장 테스트 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Position position = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0);

		doThrow(new DataIntegrityViolationException("duplicate key"))
			.when(applicationRepository).save(any(Application.class));

		assertThatThrownBy(() -> applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(position.getId(), List.of(), null, null, null, null)))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(ApplicationErrorCode.CONFLICT);
				assertThat(e.getReason()).isEqualTo(ApplicationConflictReason.CONCURRENT_SAVE.name());
			});
	}

	private PostingDraftInput basicInput(String title) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(), LocalDateTime.now().plusDays(7), null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, LocalDateTime.now().plusDays(10), LocalDateTime.now().plusDays(14));
	}

	private PostingDraftInput withPositions(List<PositionInput> positions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			false, positions,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withQuestions(List<QuestionInput> questions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			true, questions, null, null, null);
	}

}
