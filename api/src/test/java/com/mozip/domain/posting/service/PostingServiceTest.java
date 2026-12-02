package com.mozip.domain.posting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.TimeZone;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationFieldTag;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationFieldTagRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.posting.dto.InterviewTimeRangeInput;
import com.mozip.domain.posting.dto.OrganizationPostings;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingCard;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.PostingFilter;
import com.mozip.domain.posting.dto.PostingImageInput;
import com.mozip.domain.posting.dto.PostingPage;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.dto.QuestionOptionsInput;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.FileType;
import com.mozip.domain.posting.entity.InterviewTimeRange;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingImage;
import com.mozip.domain.posting.entity.PostingSort;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.exception.PostingConflictReason;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.InterviewTimeRangeRepository;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingImageRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.repository.ScrapRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.global.config.graphql.LocalDateTimeScalar;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.response.FieldErrorResponse;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import jakarta.persistence.EntityManager;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class PostingServiceTest {

	@Autowired
	private PostingService postingService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private ScrapRepository scrapRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private OrganizationFieldTagRepository organizationFieldTagRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private TeamRepository teamRepository;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private PostingImageRepository postingImageRepository;

	@Autowired
	private InterviewTimeRangeRepository interviewTimeRangeRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private EntityManager entityManager;

	private User operator;
	private User other;
	private Organization organization;

	@BeforeEach
	void setUp() {
		operator = userRepository.save(User.create("01033330001", "encoded", "운영진", false, LocalDateTime.now()));
		other = userRepository.save(User.create("01033330002", "encoded", "다른회원", false, LocalDateTime.now()));
		organization = organizationRepository.save(
			Organization.create("테스트 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
	}

	@Test
	@DisplayName("id 없이 savePostingDraft를 호출하면 새 DRAFT를 만든다")
	void createsNewDraft() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("백엔드 신입 모집"));

		assertThat(posting.getId()).isNotNull();
		assertThat(posting.getStatus()).isEqualTo(PostingStatus.DRAFT);
		assertThat(posting.getDraftStep()).isEqualTo(1);
		assertThat(posting.getTitle()).isEqualTo("백엔드 신입 모집");
	}

	@Test
	@DisplayName("단계별로 보낸 필드만 반영되고, 보내지 않은 단계의 필드는 유지된다")
	void partialSavePreservesOtherSteps() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목1"));

		Posting updated = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));

		assertThat(updated.getTitle()).isEqualTo("제목1");
		assertThat(updated.isNoPosition()).isFalse();
		assertThat(updated.getDraftStep()).isEqualTo(2);
	}

	@Test
	@DisplayName("profilePhotoRequired는 기본값 false이고, 보내면 저장되며 보내지 않은 단계는 값을 유지한다")
	void savesAndKeepsProfilePhotoRequired() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));
		assertThat(posting.isProfilePhotoRequired()).isFalse();

		Posting updated = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withProfilePhotoRequired(true));
		assertThat(updated.isProfilePhotoRequired()).isTrue();

		// 1단계를 안 건드리는 저장(positions)은 profilePhotoRequired를 그대로 유지해야 함
		Posting afterPositions = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		assertThat(afterPositions.isProfilePhotoRequired()).isTrue();
	}

	@Test
	@DisplayName("선택 항목에 null을 명시해서 보내면 지워지고, 필드를 안 보내면(생략) 기존 값이 유지된다")
	void explicitNullClearsOptionalFieldButOmittingKeepsIt() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withEligibilityNote(ArgumentValue.ofNullable("1~3학년")));
		assertThat(postingRepository.findById(posting.getId()).orElseThrow().getEligibilityNote())
			.isEqualTo("1~3학년");

		// eligibilityNote를 안 건드리는 저장(예: positions 단계)은 기존 값을 그대로 둬야 함
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		assertThat(postingRepository.findById(posting.getId()).orElseThrow().getEligibilityNote())
			.isEqualTo("1~3학년");

		Posting cleared = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withEligibilityNote(ArgumentValue.ofNullable(null)));

		assertThat(cleared.getEligibilityNote()).isNull();
		// region/fee는 건드리지 않았으니 basicInput에서 저장한 값이 그대로 남아야 함
		assertThat(cleared.getRegion()).isEqualTo("서울");
		assertThat(cleared.getFee()).isEqualTo("무료");
	}

	@Test
	@DisplayName("문항이 참조하는 포지션을 다시 저장해도 FK 에러 없이 그 문항은 공통 문항으로 떨어진다")
	void reSavingPositionsNullsOutQuestionReferenceInsteadOfFailing() {
		// 실제로는 단계마다 별도 요청(별도 트랜잭션/영속성 컨텍스트)이라 flush+clear로 그 경계를 흉내냄
		Long postingId = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목")).getId();
		flushAndClear();

		postingService.saveDraft(operator.getId(), organization.getId(), postingId,
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		flushAndClear();

		Long positionId = positionRepository.findAllByPostingOrderBySortOrder(
			entityManager.getReference(Posting.class, postingId)).get(0).getId();
		flushAndClear();

		postingService.saveDraft(operator.getId(), organization.getId(), postingId,
			withQuestions(List.of(
				new QuestionInput(positionId, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		flushAndClear();

		postingService.saveDraft(operator.getId(), organization.getId(), postingId,
			withPositions(List.of(new PositionInput(null, "프론트", 1, 0))));
		flushAndClear();

		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(
			entityManager.getReference(Posting.class, postingId));
		assertThat(questions).hasSize(1);
		assertThat(questions.get(0).getPosition()).isNull();
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

	@Test
	@DisplayName("isRepresentative를 true로 보낸 이미지만 대표로 저장된다")
	void choosingRepresentativeImageMarksOnlyThatOne() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withImages(List.of(new PostingImageInput("posting-image/a.png", 0, false),
				new PostingImageInput("posting-image/b.png", 1, true))));

		List<PostingImage> images = postingImageRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(images).filteredOn(PostingImage::isRepresentative)
			.extracting(PostingImage::getUrl)
			.containsExactly("posting-image/b.png");
	}

	@Test
	@DisplayName("이미지를 다시 저장하면서 다른 사진에 isRepresentative를 보내면 이전 대표는 내려가고 새로 고른 것만 대표로 남는다")
	void reSavingImagesWithDifferentRepresentativeMovesTheFlag() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withImages(List.of(new PostingImageInput("posting-image/a.png", 0, true),
				new PostingImageInput("posting-image/b.png", 1, false))));

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withImages(List.of(new PostingImageInput("posting-image/a.png", 0, false),
				new PostingImageInput("posting-image/b.png", 1, true))));

		List<PostingImage> updated = postingImageRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(updated).filteredOn(PostingImage::isRepresentative)
			.extracting(PostingImage::getUrl)
			.containsExactly("posting-image/b.png");
	}

	@Test
	@DisplayName("여러 이미지에 isRepresentative를 true로 보내면 COMMON_400을 던진다")
	void rejectsMultipleRepresentativeImages() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withImages(List.of(new PostingImageInput("posting-image/a.png", 0, true),
				new PostingImageInput("posting-image/b.png", 1, true)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("noPosition을 true로만 보내도(positions 없이) 이전에 저장된 포지션이 지워진다")
	void settingNoPositionClearsExistingPositions() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition(true));

		List<Position> positions = positionRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(positions).isEmpty();
	}

	@Test
	@DisplayName("hasInterview을 false로만 보내도(interviewTimeRanges 없이) 이전에 저장된 면접 시간대가 지워진다")
	void settingHasInterviewFalseClearsExistingTimeRanges() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		Long positionId = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(positionId, LocalDate.now().plusDays(3), LocalTime.of(10, 0),
					LocalTime.of(12, 0), null))));

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(false, null, null, null, null, null, null));

		List<InterviewTimeRange> ranges = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);
		assertThat(ranges).isEmpty();
	}

	@Test
	@DisplayName("hasInterview 없이 interviewMinutes만 보내도 반영된다")
	void touchingOnlyInterviewMinutesStillUpdatesIt() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));
		posting = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 30, 5, AssignRule.SAME_TEAM, 1, 2, null));

		Posting updated = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(null, 20, null, null, null, null, null));

		assertThat(updated.getInterviewMinutes()).isEqualTo(20);
		// hasInterview를 안 보냈으니 기존 값과 다른 면접 설정은 그대로 유지됨
		assertThat(updated.isHasInterview()).isTrue();
		assertThat(updated.getBreakMinutes()).isEqualTo(5);
	}

	@Test
	@DisplayName("hasInterview 없이 interviewTimeRanges만 보내도 반영된다")
	void touchingOnlyInterviewTimeRangesStillUpdatesThem() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));
		posting = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 30, 5, AssignRule.SAME_TEAM, 1, 2, null));
		LocalDate date = LocalDate.now().plusDays(3);

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(null, null, null, null, null, null,
				List.of(new InterviewTimeRangeInput(null, date, LocalTime.of(10, 0), LocalTime.of(12, 0), null))));

		List<InterviewTimeRange> ranges = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);
		assertThat(ranges).hasSize(1);
	}

	@Test
	@DisplayName("DRAFT가 아닌 공고를 수정하면 POSTING_409를 던진다")
	void rejectsEditingNonDraft() {
		Posting posting = publishablePosting("게시용 공고");
		postingService.publish(operator.getId(), posting.getId());

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			basicInput("수정")))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.NOT_DRAFT.name());
			});
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403을 던진다")
	void rejectsNonOperator() {
		assertThatThrownBy(() -> postingService.saveDraft(other.getId(), organization.getId(), null,
			basicInput("제목")))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("다른 단체 소속 DRAFT를 자기 단체 id로 수정하려 하면 POSTING_404를 던지고 원본은 바뀌지 않는다")
	void rejectsEditingDraftOfAnotherOrganization() {
		User otherOperator = userRepository.save(
			User.create("01033330003", "encoded", "다른 단체 운영진", false, LocalDateTime.now()));
		Organization otherOrganization = organizationRepository.save(
			Organization.create("다른 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		memberRepository.save(Member.create(otherOrganization, otherOperator, null, MemberRole.REPRESENTATIVE));
		Posting othersDraft = postingService.saveDraft(otherOperator.getId(), otherOrganization.getId(), null,
			basicInput("남의 단체 공고"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(),
			othersDraft.getId(), basicInput("가로채기 시도")))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.NOT_FOUND);

		assertThat(postingRepository.findById(othersDraft.getId()).orElseThrow().getTitle())
			.isEqualTo("남의 단체 공고");
	}

	@Test
	@DisplayName("존재하지 않는 teamId로 포지션을 저장하면 COMMON_400을 던진다")
	void rejectsUnknownTeamId() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(999_999L, "백엔드", 1, 0)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("다른 단체의 teamId로 포지션을 저장하면 COMMON_400을 던진다")
	void rejectsTeamFromAnotherOrganization() {
		Organization otherOrganization = organizationRepository.save(
			Organization.create("다른 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		Team othersTeam = teamRepository.save(Team.create(otherOrganization, "남의 팀", 0));
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(othersTeam.getId(), "백엔드", 1, 0)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("존재하지 않는 positionId로 문항을 저장하면 COMMON_400을 던진다")
	void rejectsUnknownPositionIdInQuestion() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(
				new QuestionInput(999_999L, QuestionType.TEXT, "자기소개", null, true, 500, null, 0)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("다른 공고의 positionId로 문항을 저장하면 COMMON_400을 던진다")
	void rejectsPositionFromAnotherPostingInQuestion() {
		Posting otherPosting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("남의 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), otherPosting.getId(),
			withPositions(List.of(new PositionInput(null, "남의 포지션", 1, 0))));
		Long othersPositionId = positionRepository.findAllByPostingOrderBySortOrder(otherPosting).get(0).getId();
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(
				new QuestionInput(othersPositionId, QuestionType.TEXT, "자기소개", null, true, 500, null, 0)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("존재하지 않는 positionId로 면접 시간대를 저장하면 COMMON_400을 던진다")
	void rejectsUnknownPositionIdInInterviewTimeRange() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(999_999L, LocalDate.now().plusDays(3), LocalTime.of(10, 0),
					LocalTime.of(12, 0), null)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("closedSlots를 생략하면(null) 빈 리스트로 저장된다")
	void closedSlotsDefaultsToEmptyListWhenNull() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(null, LocalDate.now().plusDays(3), LocalTime.of(10, 0),
					LocalTime.of(12, 0), null))));

		List<InterviewTimeRange> ranges = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);
		assertThat(ranges.get(0).getClosedSlots()).isEmpty();
	}

	@Test
	@DisplayName("면접 시간대의 종료가 시작보다 뒤가 아니면 COMMON_400을 던진다")
	void rejectsInterviewTimeRangeWithEndNotAfterStart() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(null, LocalDate.now().plusDays(3), LocalTime.of(12, 0),
					LocalTime.of(10, 0), null)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("같은 날짜에 겹치는 면접 시간대를 저장하면 COMMON_400을 던진다")
	void rejectsOverlappingInterviewTimeRangesOnSameDate() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("제목"));
		LocalDate date = LocalDate.now().plusDays(3);

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(
					new InterviewTimeRangeInput(null, date, LocalTime.of(10, 0), LocalTime.of(12, 0), null),
					new InterviewTimeRangeInput(null, date, LocalTime.of(11, 0), LocalTime.of(13, 0), null)))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("게시하면 즉시 RECRUITING이 되고 publishedAt/bumpedAt이 찍힌다")
	void publishesImmediately() {
		Posting posting = publishablePosting("게시용 공고");

		Posting published = postingService.publish(operator.getId(), posting.getId());

		assertThat(published.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(published.getPublishedAt()).isNotNull();
		assertThat(published.getBumpedAt()).isNotNull();
	}

	@Test
	@DisplayName("필수 단계(포지션, 문항)가 비어 있으면 POSTING_400을 던지고 fieldErrors에 단계가 담긴다")
	void rejectsPublishingWithMissingSteps() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목만"));

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("모집 기간이 비어 있으면 POSTING_400을 던진다")
	void rejectsPublishingWithoutRecruitPeriod() {
		Posting posting = publishableDraft(null, null, null, null);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("모집 기간을 입력해주세요.");
			});
	}

	@Test
	@DisplayName("모집 종료가 시작보다 뒤가 아니면 POSTING_400을 던진다")
	void rejectsPublishingWhenRecruitEndNotAfterStart() {
		LocalDateTime seoulNow = LocalDateTime.now(LocalDateTimeScalar.ZONE);
		LocalDateTime sameInstant = seoulNow.plusDays(5);
		Posting posting = publishableDraft(null, null, sameInstant, sameInstant);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("모집 종료는 시작보다 뒤여야 해요.");
			});
	}

	@Test
	@DisplayName("모집 종료가 이미 지났으면 POSTING_400을 던진다")
	void rejectsPublishingWhenRecruitEndAlreadyPassed() {
		LocalDateTime seoulNow = LocalDateTime.now(LocalDateTimeScalar.ZONE);
		Posting posting = publishableDraft(null, null, seoulNow.minusDays(10), seoulNow.minusDays(2));

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("모집 종료가 이미 지났어요.");
			});
	}

	@Test
	@DisplayName("활동 종료가 시작보다 뒤가 아니면 POSTING_400을 던진다")
	void rejectsPublishingWhenActivityPeriodReversed() {
		LocalDateTime seoulNow = LocalDateTime.now(LocalDateTimeScalar.ZONE);
		Posting posting = publishableDraft(LocalDate.now().plusMonths(2), LocalDate.now().plusMonths(1),
			seoulNow.plusDays(1), seoulNow.plusDays(5));

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("활동 종료는 시작보다 뒤여야 해요.");
			});
	}

	@Test
	@DisplayName("최종 결과 발표 예정일이 없으면 POSTING_400을 던진다")
	void rejectsPublishingWithoutFinalResultScheduledAt() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		Posting posting = publishableDraft("제목", recruitEndAt, recruitEndAt.plusDays(3), null, false);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("최종 결과 발표 예정일을 입력해주세요.");
			});
	}

	@Test
	@DisplayName("최종 결과 발표 예정일이 모집 종료보다 뒤가 아니면 POSTING_400을 던진다")
	void rejectsPublishingWhenFinalResultScheduledAtNotAfterRecruitEnd() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		Posting posting = publishableDraft("제목", recruitEndAt, null, recruitEndAt, false);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("최종 결과 발표 예정일은 모집 종료보다 뒤여야 해요.");
			});
	}

	@Test
	@DisplayName("비면접 공고는 서류 결과 발표 예정일이 없어도 게시된다")
	void publishesNonInterviewPostingWithoutDocResultScheduledAt() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		Posting posting = publishableDraft("제목", recruitEndAt, null, recruitEndAt.plusDays(7), false);

		Posting published = postingService.publish(operator.getId(), posting.getId());

		assertThat(published.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(published.getDocResultScheduledAt()).isNull();
	}

	@Test
	@DisplayName("면접 공고는 서류 결과 발표 예정일이 없으면 POSTING_400을 던진다")
	void rejectsPublishingInterviewPostingWithoutDocResultScheduledAt() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		Posting posting = publishableDraft("제목", recruitEndAt, null, recruitEndAt.plusDays(7), true);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("서류 결과 발표 예정일을 입력해주세요.");
			});
	}

	@Test
	@DisplayName("서류 결과 발표 예정일이 모집 종료보다 뒤가 아니면 POSTING_400을 던진다")
	void rejectsPublishingWhenDocResultScheduledAtNotAfterRecruitEnd() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		Posting posting = publishableDraft("제목", recruitEndAt, recruitEndAt, recruitEndAt.plusDays(7), true);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("서류 결과 발표 예정일은 모집 종료보다 뒤여야 해요.");
			});
	}

	@Test
	@DisplayName("서류 결과 발표 예정일이 최종 결과 발표 예정일보다 뒤면 POSTING_400을 던진다")
	void rejectsPublishingWhenDocResultScheduledAtNotBeforeFinalResultScheduledAt() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		LocalDateTime finalResultScheduledAt = recruitEndAt.plusDays(3);
		Posting posting = publishableDraft("제목", recruitEndAt, finalResultScheduledAt.plusDays(1),
			finalResultScheduledAt, true);

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("최종 결과 발표 예정일은 서류 결과 발표 예정일보다 뒤여야 해요.");
			});
	}

	@Test
	@DisplayName("면접 공고가 발표 예정일 조건을 모두 지키면 정상 게시되고 조회에 값이 담긴다")
	void publishesInterviewPostingWithValidResultSchedule() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		LocalDateTime docResultScheduledAt = recruitEndAt.plusDays(3);
		LocalDateTime finalResultScheduledAt = recruitEndAt.plusDays(10);
		Posting posting = publishableDraft("제목", recruitEndAt, docResultScheduledAt, finalResultScheduledAt, true);

		Posting published = postingService.publish(operator.getId(), posting.getId());

		assertThat(published.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(published.getDocResultScheduledAt()).isEqualTo(docResultScheduledAt);
		assertThat(published.getFinalResultScheduledAt()).isEqualTo(finalResultScheduledAt);
	}

	@Test
	@DisplayName("saveDraft에 발표 예정일을 안 보내면(null) 기존 값을 그대로 둔다")
	void keepsExistingResultScheduleWhenOmitted() {
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);
		LocalDateTime docResultScheduledAt = recruitEndAt.plusDays(3);
		LocalDateTime finalResultScheduledAt = recruitEndAt.plusDays(7);
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("제목", recruitEndAt, docResultScheduledAt, finalResultScheduledAt));

		Posting unchanged = postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withProfilePhotoRequired(true));

		assertThat(unchanged.getDocResultScheduledAt()).isEqualTo(docResultScheduledAt);
		assertThat(unchanged.getFinalResultScheduledAt()).isEqualTo(finalResultScheduledAt);
	}

	@Test
	@DisplayName("이미 게시된 공고를 다시 게시하면 POSTING_409를 던진다")
	void rejectsPublishingAlreadyPublished() {
		Posting posting = publishablePosting("게시용 공고");
		postingService.publish(operator.getId(), posting.getId());

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.ALREADY_PUBLISHED.name());
			});
	}

	@Test
	@DisplayName("DRAFT는 그 단체 운영진만 조회할 수 있고, 아니면 POSTING_404로 숨긴다")
	void draftVisibleOnlyToOperator() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("비공개"));

		Posting found = postingService.findDetail(posting.getId(), operator.getId());
		assertThat(found.getId()).isEqualTo(posting.getId());

		assertThatThrownBy(() -> postingService.findDetail(posting.getId(), other.getId()))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.NOT_FOUND);

		assertThatThrownBy(() -> postingService.findDetail(posting.getId(), null))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("postings는 RECRUITING만, 키워드 필터가 적용된 결과를 반환한다")
	void listsRecruitingPostingsWithFilter() {
		Posting backend = publishablePosting("백엔드 모집");
		postingService.publish(operator.getId(), backend.getId());
		Posting frontend = publishablePosting("프론트 모집");
		postingService.publish(operator.getId(), frontend.getId());
		// DRAFT는 안 보여야 함
		postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("아직 비공개"));

		PostingFilter filter = new PostingFilter("백엔드", null, null, null, null, null, null);
		PostingPage page = postingService.findList(filter, PostingSort.LATEST, 0, 10, null);

		assertThat(page.items()).extracting(PostingCard::title).containsExactly("백엔드 모집");
		assertThat(page.totalCount()).isEqualTo(1);
		assertThat(page.hasNext()).isFalse();
	}

	@Test
	@DisplayName("postings의 page가 음수거나 size가 범위를 벗어나면 COMMON_400을 던진다")
	void rejectsInvalidPageSize() {
		assertThatThrownBy(() -> postingService.findList(null, PostingSort.LATEST, 0, 0, null))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
		assertThatThrownBy(() -> postingService.findList(null, PostingSort.LATEST, -1, 10, null))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
		assertThatThrownBy(() -> postingService.findList(null, PostingSort.LATEST, 0, 51, null))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("postings는 page=0, size=1과 size=50(최대치) 경계값을 정상 처리한다")
	void acceptsBoundaryPageSize() {
		assertThat(postingService.findList(null, PostingSort.LATEST, 0, 1, null)).isNotNull();
		assertThat(postingService.findList(null, PostingSort.LATEST, 0, 50, null)).isNotNull();
	}

	@Test
	@DisplayName("organizationPostings는 운영진만 조회할 수 있고 draftStep과 totalCount를 포함한다")
	void organizationPostingsRequiresOperator() {
		postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("단체 공고"));

		OrganizationPostings result = postingService.findOrganizationPostings(operator.getId(), organization.getId(),
			null);
		assertThat(result.postings()).hasSize(1);
		assertThat(result.postings().get(0).getDraftStep()).isEqualTo(1);
		assertThat(result.totalCount()).isEqualTo(1);

		assertThatThrownBy(
			() -> postingService.findOrganizationPostings(other.getId(), organization.getId(), null))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("postings는 schoolId와 organizationType 필터가 각각 적용된 결과만 반환한다")
	void listsPostingsFilteredBySchoolAndOrganizationType() {
		School schoolA = schoolRepository.save(School.create("A대", null));
		Organization clubAtSchoolA = organizationRepository.save(
			Organization.create("A단체(동아리)", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, schoolA, true,
				null, null));
		Organization councilElsewhere = organizationRepository.save(
			Organization.create("타교 학생회", OrganizationType.STUDENT_COUNCIL, CouncilLevel.UNIVERSITY,
				OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(clubAtSchoolA, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(councilElsewhere, operator, null, MemberRole.REPRESENTATIVE));
		postingService.publish(operator.getId(),
			publishablePosting(clubAtSchoolA, "A동아리 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(councilElsewhere, "타교 학생회 모집", LocalDateTime.now().plusDays(7)).getId());

		PostingPage bySchool = postingService.findList(
			new PostingFilter(null, schoolA.getId(), null, null, null, null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(bySchool.items()).extracting(PostingCard::title).containsExactly("A동아리 모집");

		PostingPage byType = postingService.findList(
			new PostingFilter(null, null, null, List.of(OrganizationType.STUDENT_COUNCIL), null, null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(byType.items()).extracting(PostingCard::title).containsExactly("타교 학생회 모집");
	}

	@Test
	@DisplayName("postings는 scopes 필터가 적용된 결과만 반환하고, 여러 값은 OR로 묶인다")
	void listsPostingsFilteredByScopes() {
		School schoolA = schoolRepository.save(School.create("범위 테스트 대학 " + System.nanoTime(), null));
		Organization campusOrg = organizationRepository.save(
			Organization.create("교내 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, schoolA, true, null,
				null));
		Organization unionOrg = organizationRepository.save(
			Organization.create("연합 단체", OrganizationType.CLUB, null, OrganizationScope.UNION, null, true, null,
				null));
		memberRepository.save(Member.create(campusOrg, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(unionOrg, operator, null, MemberRole.REPRESENTATIVE));
		postingService.publish(operator.getId(),
			publishablePosting(campusOrg, "교내 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(unionOrg, "연합 모집", LocalDateTime.now().plusDays(7)).getId());

		PostingPage campusOnly = postingService.findList(
			new PostingFilter(null, null, List.of(OrganizationScope.CAMPUS), null, null, null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(campusOnly.items()).extracting(PostingCard::title).containsExactly("교내 모집");

		PostingPage unionOnly = postingService.findList(
			new PostingFilter(null, null, List.of(OrganizationScope.UNION), null, null, null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(unionOnly.items()).extracting(PostingCard::title).containsExactly("연합 모집");

		PostingPage both = postingService.findList(
			new PostingFilter(null, null, List.of(OrganizationScope.CAMPUS, OrganizationScope.UNION), null, null,
				null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(both.items()).extracting(PostingCard::title)
			.containsExactlyInAnyOrder("교내 모집", "연합 모집");

		PostingPage none = postingService.findList(new PostingFilter(null, null, null, null, null, null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(none.items()).extracting(PostingCard::title)
			.containsExactlyInAnyOrder("교내 모집", "연합 모집");
	}

	@Test
	@DisplayName("postings는 fields 필터가 적용된 결과만 반환하고, 분야가 여러 개인 단체는 한 번만, 분야가 없는 단체는 제외된다")
	void listsPostingsFilteredByFields() {
		Organization itOrg = organizationRepository.save(
			Organization.create("IT 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(itOrg, OrganizationField.IT_DEV));
		Organization multiFieldOrg = organizationRepository.save(
			Organization.create("복수 분야 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(multiFieldOrg, OrganizationField.IT_DEV));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(multiFieldOrg, OrganizationField.DESIGN_MEDIA));
		Organization noFieldOrg = organizationRepository.save(
			Organization.create("분야 없는 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		memberRepository.save(Member.create(itOrg, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(multiFieldOrg, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(noFieldOrg, operator, null, MemberRole.REPRESENTATIVE));
		postingService.publish(operator.getId(),
			publishablePosting(itOrg, "IT 단체 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(multiFieldOrg, "복수 분야 단체 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(noFieldOrg, "분야 없는 단체 모집", LocalDateTime.now().plusDays(7)).getId());

		PostingPage itOnly = postingService.findList(
			new PostingFilter(null, null, null, null, List.of(OrganizationField.IT_DEV), null, null),
			PostingSort.LATEST, 0, 10, null);
		assertThat(itOnly.items()).extracting(PostingCard::title)
			.containsExactlyInAnyOrder("IT 단체 모집", "복수 분야 단체 모집");
		assertThat(itOnly.totalCount()).isEqualTo(2);

		PostingPage multiMatch = postingService.findList(
			new PostingFilter(null, null, null, null,
				List.of(OrganizationField.IT_DEV, OrganizationField.DESIGN_MEDIA), null, null),
			PostingSort.LATEST, 0, 10, null);
		// 분야가 여러 개 겹쳐도 한 번만 나옴 (exists 서브쿼리)
		assertThat(multiMatch.items()).extracting(PostingCard::title)
			.containsExactlyInAnyOrder("IT 단체 모집", "복수 분야 단체 모집");
		assertThat(multiMatch.totalCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("postings는 scopes, organizationTypes, fields를 함께 보내면 AND로, 기존 필터와도 AND로 묶인다")
	void listsPostingsFilteredByCombinedFilters() {
		Organization matching = organizationRepository.save(
			Organization.create("조건 충족 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(matching, OrganizationField.IT_DEV));
		Organization wrongScope = organizationRepository.save(
			Organization.create("범위 다른 단체", OrganizationType.CLUB, null, OrganizationScope.UNION, null, true, null,
				null));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(wrongScope, OrganizationField.IT_DEV));
		Organization wrongField = organizationRepository.save(
			Organization.create("분야 다른 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(wrongField, OrganizationField.DESIGN_MEDIA));
		memberRepository.save(Member.create(matching, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(wrongScope, operator, null, MemberRole.REPRESENTATIVE));
		memberRepository.save(Member.create(wrongField, operator, null, MemberRole.REPRESENTATIVE));
		postingService.publish(operator.getId(),
			publishablePosting(matching, "조건 충족 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(wrongScope, "범위 다른 모집", LocalDateTime.now().plusDays(7)).getId());
		postingService.publish(operator.getId(),
			publishablePosting(wrongField, "분야 다른 모집", LocalDateTime.now().plusDays(7)).getId());

		PostingPage page = postingService.findList(
			new PostingFilter("모집", null, List.of(OrganizationScope.CAMPUS), List.of(OrganizationType.CLUB),
				List.of(OrganizationField.IT_DEV), null, null),
			PostingSort.LATEST, 0, 10, null);

		assertThat(page.items()).extracting(PostingCard::title).containsExactly("조건 충족 모집");
		assertThat(page.totalCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("postings는 hasInterview 필터가 적용된 결과만 반환한다")
	void listsPostingsFilteredByHasInterview() {
		Posting interviewPosting = publishablePosting("면접 있는 모집");
		postingService.saveDraft(operator.getId(), organization.getId(), interviewPosting.getId(),
			withInterview(true, 20, 5, AssignRule.ALL_MEMBERS, null, null, null));
		postingService.publish(operator.getId(), interviewPosting.getId());
		postingService.publish(operator.getId(), publishablePosting("면접 없는 모집").getId());

		PostingPage page = postingService.findList(new PostingFilter(null, null, null, null, null, true, null),
			PostingSort.LATEST, 0, 10, null);

		assertThat(page.items()).extracting(PostingCard::title).containsExactly("면접 있는 모집");
	}

	@Test
	@DisplayName("postings는 closingSoon 필터와 CLOSING_SOON 정렬이 마감 임박 순으로 동작한다")
	void filtersAndSortsByClosingSoon() {
		// closingSoon은 서울 시각 기준으로 비교하므로, 테스트 기준 시각도 JVM 기본 시간대와 무관하게 서울로 맞춤
		LocalDateTime seoulNow = LocalDateTime.now(LocalDateTimeScalar.ZONE);
		postingService.publish(operator.getId(),
			publishablePosting("마감 임박", seoulNow.plusHours(1)).getId());
		postingService.publish(operator.getId(),
			publishablePosting("마감 여유", seoulNow.plusDays(10)).getId());

		PostingPage closingSoonOnly = postingService.findList(new PostingFilter(null, null, null, null, null, null, true),
			PostingSort.LATEST, 0, 10, null);
		assertThat(closingSoonOnly.items()).extracting(PostingCard::title).containsExactly("마감 임박");

		PostingPage sorted = postingService.findList(null, PostingSort.CLOSING_SOON, 0, 10, null);
		assertThat(sorted.items()).extracting(PostingCard::title).containsExactly("마감 임박", "마감 여유");
	}

	@Test
	@DisplayName("JVM 기본 시간대가 서울이 아니어도 closingSoon은 서울 시각 기준으로 판단한다")
	void closingSoonJudgesInSeoulTimeRegardlessOfJvmDefaultZone() {
		TimeZone originalDefault = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
			LocalDateTime seoulNow = LocalDateTime.now(LocalDateTimeScalar.ZONE);

			// 실제로는 마감 지난 공고를 publish할 수 없으니, 게시 후 시간이 지난 상황을 엔티티 직접 수정으로 흉내냄
			Posting expired = publishablePosting("마감 5시간 지남", seoulNow.plusHours(1));
			postingService.publish(operator.getId(), expired.getId());
			expired.updateBasicStep(expired.getTitle(), expired.getContent(), expired.getSemester(),
				expired.getRegion(), expired.getFee(), expired.isAllowEnrolled(), expired.isAllowOnLeave(),
				expired.getEligibilityNote(), expired.getActivityStartedOn(), expired.getActivityEndedOn(),
				expired.getRecruitStartAt(), seoulNow.minusHours(5));

			Posting stillSoon = publishablePosting("마감 1시간 남음", seoulNow.plusHours(1));
			postingService.publish(operator.getId(), stillSoon.getId());

			// 버그가 있다면 now가 UTC 기준 LocalDateTime.now()(서울보다 9시간 느림)라서 5시간 전에 마감한 공고도 범위에 걸림
			PostingPage closingSoonOnly = postingService.findList(new PostingFilter(null, null, null, null, null, null, true),
				PostingSort.LATEST, 0, 10, null);
			assertThat(closingSoonOnly.items()).extracting(PostingCard::title).containsExactly("마감 1시간 남음");
		} finally {
			TimeZone.setDefault(originalDefault);
		}
	}

	@Test
	@DisplayName("postings는 POPULAR 정렬에서 조회수가 높은 순으로 반환한다")
	void sortsByPopularity() {
		Posting lessPopular = publishablePosting("덜 인기있는 모집");
		postingService.publish(operator.getId(), lessPopular.getId());
		Posting morePopular = publishablePosting("더 인기있는 모집");
		postingService.publish(operator.getId(), morePopular.getId());

		entityManager.createQuery("UPDATE Posting p SET p.viewCount = :v WHERE p.id = :id")
			.setParameter("v", 100)
			.setParameter("id", morePopular.getId())
			.executeUpdate();
		flushAndClear();

		PostingPage page = postingService.findList(null, PostingSort.POPULAR, 0, 10, null);

		assertThat(page.items()).extracting(PostingCard::title)
			.containsExactly("더 인기있는 모집", "덜 인기있는 모집");
	}

	@Test
	@DisplayName("postings는 size보다 결과가 많으면 hasNext가 true다")
	void paginatesWithHasNextTrue() {
		postingService.publish(operator.getId(), publishablePosting("모집1").getId());
		postingService.publish(operator.getId(), publishablePosting("모집2").getId());
		postingService.publish(operator.getId(), publishablePosting("모집3").getId());

		PostingPage page = postingService.findList(null, PostingSort.LATEST, 0, 2, null);

		assertThat(page.items()).hasSize(2);
		assertThat(page.totalCount()).isEqualTo(3);
		assertThat(page.hasNext()).isTrue();
	}

	@Test
	@DisplayName("organizationPostings는 status를 넘기면 그 상태의 공고만 반환하고, totalCount도 그 개수와 같다")
	void organizationPostingsFiltersByStatus() {
		Posting draft = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("드래프트"));
		Posting published = publishablePosting("게시됨");
		postingService.publish(operator.getId(), published.getId());

		OrganizationPostings draftsOnly = postingService.findOrganizationPostings(operator.getId(),
			organization.getId(), List.of(PostingStatus.DRAFT));

		assertThat(draftsOnly.postings()).extracting(Posting::getId).containsExactly(draft.getId());
		assertThat(draftsOnly.totalCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("organizationPostings는 그 status의 공고가 없으면 빈 목록과 totalCount 0을 반환한다")
	void organizationPostingsReturnsZeroCountWhenEmpty() {
		OrganizationPostings result = postingService.findOrganizationPostings(operator.getId(), organization.getId(),
			List.of(PostingStatus.RECRUITING));

		assertThat(result.postings()).isEmpty();
		assertThat(result.totalCount()).isEqualTo(0);
	}

	@Test
	@DisplayName("면접 단계를 저장하면 면접 가능 시간대가 포지션과 함께 저장된다")
	void savesInterviewTimeRanges() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("면접 시간 테스트"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		Long positionId = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		LocalDate date = LocalDate.now().plusDays(3);
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(positionId, date, LocalTime.of(10, 0), LocalTime.of(12, 0),
					null))));

		List<InterviewTimeRange> ranges = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);
		assertThat(ranges).hasSize(1);
		assertThat(ranges.get(0).getStartTime()).isEqualTo(LocalTime.of(10, 0));
	}

	@Test
	@DisplayName("SINGLE_CHOICE 문항을 저장하면 보기(choices)가 함께 저장된다")
	void savesQuestionChoices() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("문항 테스트"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.SINGLE_CHOICE, "선호 분야", null, true, null,
				new QuestionOptionsInput(List.of("백엔드", "프론트"), null, null, null, null, null, null), 0))));

		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(questions.get(0).getOptions().choices()).containsExactly("백엔드", "프론트");
	}

	@Test
	@DisplayName("FILE_LINK 문항을 저장하면 acceptFile/acceptLink/fileTypes가 함께 저장된다")
	void savesFileLinkQuestionOptions() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("문항 테스트"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "포트폴리오", null, true, null,
				new QuestionOptionsInput(null, null, null, null, true, true, List.of(FileType.PDF, FileType.IMAGE)),
				0))));

		Question question = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0);
		assertThat(question.getOptions().acceptFile()).isTrue();
		assertThat(question.getOptions().acceptLink()).isTrue();
		assertThat(question.getOptions().fileTypes()).containsExactly(FileType.PDF, FileType.IMAGE);
	}

	@Test
	@DisplayName("FILE_LINK 문항이 파일/URL 둘 다 안 받으면 게시 시 POSTING_400을 던진다")
	void rejectsPublishingFileLinkQuestionAcceptingNeither() {
		Posting posting = publishablePosting("제목");
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "포트폴리오", null, true, null,
				new QuestionOptionsInput(null, null, null, null, false, false, null), 0))));

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("파일 또는 URL 중 하나는 받아야 해요.");
			});
	}

	@Test
	@DisplayName("FILE_LINK 문항이 acceptFile인데 fileTypes가 없으면 게시 시 POSTING_400을 던진다")
	void rejectsPublishingFileLinkQuestionAcceptingFileWithoutFileTypes() {
		Posting posting = publishablePosting("제목");
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "포트폴리오", null, true, null,
				new QuestionOptionsInput(null, null, null, null, true, false, null), 0))));

		assertThatThrownBy(() -> postingService.publish(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.INVALID_INPUT);
				assertThat(ex.getFieldErrors()).extracting(FieldErrorResponse::message)
					.contains("허용할 파일 형식을 1개 이상 골라주세요.");
			});
	}

	@Test
	@DisplayName("FILE_LINK 문항이 URL만 받아도 게시된다")
	void publishesFileLinkQuestionAcceptingLinkOnly() {
		Posting posting = publishablePosting("제목");
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "포트폴리오", null, true, null,
				new QuestionOptionsInput(null, null, null, null, false, true, null), 0))));

		Posting published = postingService.publish(operator.getId(), posting.getId());

		assertThat(published.getStatus()).isEqualTo(PostingStatus.RECRUITING);
	}

	@Test
	@DisplayName("이미지를 6장 넘게 저장하면 COMMON_400을 던진다")
	void rejectsMoreThanFiveImages() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("이미지 테스트"));
		List<PostingImageInput> images = IntStream.range(0, 6)
			.mapToObj(i -> new PostingImageInput("posting-image/" + i + ".png", i, false))
			.toList();

		assertThatThrownBy(() -> postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withImages(images)))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	private Posting publishablePosting(String title) {
		return publishablePosting(organization, title, LocalDateTime.now().plusDays(7));
	}

	private Posting publishablePosting(String title, LocalDateTime recruitEndAt) {
		return publishablePosting(organization, title, recruitEndAt);
	}

	private Posting publishablePosting(Organization org, String title, LocalDateTime recruitEndAt) {
		Posting posting = postingService.saveDraft(operator.getId(), org.getId(), null,
			basicInput(title, recruitEndAt));
		postingService.saveDraft(operator.getId(), org.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		return postingService.saveDraft(operator.getId(), org.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
	}

	// 모집 기간/활동 기간 검증 테스트용. 포지션·문항은 채워서 그 단계는 걸리지 않게 함
	private Posting publishableDraft(LocalDate activityStartedOn, LocalDate activityEndedOn,
		LocalDateTime recruitStartAt, LocalDateTime recruitEndAt) {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("기간 검증용", activityStartedOn, activityEndedOn, recruitStartAt, recruitEndAt));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		return postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
	}

	// 1 title, 2 content, 3 semester, 4 region, 5 fee, 6 allowEnrolled, 7 allowOnLeave, 8 eligibilityNote,
	// 9 activityStartedOn, 10 activityEndedOn, 11 recruitStartAt, 12 recruitEndAt, 13 images,
	// 14 noPosition, 15 positions, 16 hasInterview, 17 interviewMinutes, 18 breakMinutes,
	// 19 assignRule, 20 maxApplicantsPerInterview, 21 maxParallelInterviews, 22 interviewTimeRanges,
	// 23 docScorePerQuestion, 24 questions, 25 profilePhotoRequired
	private PostingDraftInput basicInput(String title) {
		return basicInput(title, LocalDateTime.now().plusDays(7));
	}

	private PostingDraftInput basicInput(String title, LocalDateTime recruitEndAt) {
		return basicInput(title, recruitEndAt, recruitEndAt.plusDays(3), recruitEndAt.plusDays(7));
	}

	// 발표 예정일 검증 테스트용. docResultScheduledAt/finalResultScheduledAt을 직접 지정(null 허용)
	private PostingDraftInput basicInput(String title, LocalDateTime recruitEndAt,
		LocalDateTime docResultScheduledAt, LocalDateTime finalResultScheduledAt) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(), recruitEndAt, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, docResultScheduledAt, finalResultScheduledAt);
	}

	// 발표 예정일 검증 테스트용. 포지션/문항은 채워서 그 단계는 걸리지 않게 하고, hasInterview면 최소 설정으로 면접 단계도 채움
	private Posting publishableDraft(String title, LocalDateTime recruitEndAt, LocalDateTime docResultScheduledAt,
		LocalDateTime finalResultScheduledAt, boolean hasInterview) {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput(title, recruitEndAt, docResultScheduledAt, finalResultScheduledAt));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		if (hasInterview) {
			postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
				withInterview(true, 20, 5, AssignRule.ALL_MEMBERS, null, null, null));
		}
		return posting;
	}

	private PostingDraftInput basicInput(String title, LocalDate activityStartedOn, LocalDate activityEndedOn,
		LocalDateTime recruitStartAt, LocalDateTime recruitEndAt) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
			ArgumentValue.ofNullable(activityStartedOn), ArgumentValue.ofNullable(activityEndedOn), recruitStartAt,
			recruitEndAt, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null,
			recruitEndAt == null ? null : recruitEndAt.plusDays(3),
			recruitEndAt == null ? null : recruitEndAt.plusDays(7));
	}

	private PostingDraftInput withPositions(List<PositionInput> positions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			false, positions,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withEligibilityNote(ArgumentValue<String> eligibilityNote) {
		return new PostingDraftInput(null, null, null, null, null, null, null, eligibilityNote,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withProfilePhotoRequired(boolean profilePhotoRequired) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, profilePhotoRequired, null, null);
	}

	private PostingDraftInput withNoPosition(boolean noPosition) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			noPosition, null,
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

	private PostingDraftInput withImages(List<PostingImageInput> images) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, images,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withInterview(Boolean hasInterview,
		Integer interviewMinutes, Integer breakMinutes, AssignRule assignRule, Integer maxApplicantsPerInterview,
		Integer maxParallelInterviews, List<InterviewTimeRangeInput> interviewTimeRanges) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			hasInterview, interviewMinutes, breakMinutes, assignRule, maxApplicantsPerInterview,
			maxParallelInterviews, interviewTimeRanges,
			null, null, null, null, null);
	}

	@Test
	@DisplayName("비면접 공고는 advancePostingStatus로 INTERVIEW를 건너뛰고 정해진 순서대로 전환된다")
	void advancesNonInterviewPostingSkippingInterview() {
		Posting posting = publishablePosting("비면접 공고");
		postingService.publish(operator.getId(), posting.getId());

		assertThat(postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_REVIEW)
			.getStatus()).isEqualTo(PostingStatus.DOC_REVIEW);
		// 서류 결과를 확정해야 다음 단계로 넘어감
		postingRepository.confirmDocResult(posting.getId(), LocalDateTime.now());
		Posting docResultNotice = postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.DOC_RESULT_NOTICE);
		assertThat(docResultNotice.getStatus()).isEqualTo(PostingStatus.DOC_RESULT_NOTICE);
		assertThat(docResultNotice.getDocResultAt()).isNotNull();
		// 최종 결과도 확정해야 FINAL_RESULT로 넘어감
		postingRepository.confirmFinalResult(posting.getId(), LocalDateTime.now());
		Posting finalResult = postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.FINAL_RESULT);
		assertThat(finalResult.getStatus()).isEqualTo(PostingStatus.FINAL_RESULT);
		assertThat(finalResult.getFinalResultAt()).isNotNull();
		assertThat(postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.ENDED).getStatus())
			.isEqualTo(PostingStatus.ENDED);
	}

	@Test
	@DisplayName("면접 공고는 advancePostingStatus로 INTERVIEW 단계를 거쳐 전환된다")
	void advancesInterviewPostingThroughInterviewStep() {
		Posting posting = publishablePosting("면접 공고");
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.ALL_MEMBERS, null, null, null));
		postingService.publish(operator.getId(), posting.getId());
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_REVIEW);
		// 서류 결과를 확정해야 다음 단계로 넘어감
		postingRepository.confirmDocResult(posting.getId(), LocalDateTime.now());

		Posting intoInterview = postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.DOC_RESULT_NOTICE);
		assertThat(intoInterview.getStatus()).isEqualTo(PostingStatus.DOC_RESULT_NOTICE);

		Posting interview = postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.INTERVIEW);
		assertThat(interview.getStatus()).isEqualTo(PostingStatus.INTERVIEW);
	}

	@Test
	@DisplayName("정해진 다음 단계가 아닌 to로 advancePostingStatus를 부르면 POSTING_409(INVALID_STATUS_TRANSITION)를 던진다")
	void rejectsSkippingStatusSequence() {
		Posting posting = publishablePosting("순서 위반 공고");
		postingService.publish(operator.getId(), posting.getId());

		assertThatThrownBy(() -> postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.DOC_RESULT_NOTICE))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				assertThat(((BusinessException)e).getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(((BusinessException)e).getReason()).isEqualTo(PostingConflictReason.INVALID_STATUS_TRANSITION.name());
			});
	}

	@Test
	@DisplayName("DRAFT 공고에 advancePostingStatus를 부르면 POSTING_409(INVALID_STATUS_TRANSITION)를 던진다")
	void rejectsAdvancingDraftPosting() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("아직 작성 중"));

		assertThatThrownBy(() -> postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.DOC_REVIEW))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				assertThat(((BusinessException)e).getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(((BusinessException)e).getReason()).isEqualTo(PostingConflictReason.INVALID_STATUS_TRANSITION.name());
			});
	}

	@Test
	@DisplayName("advancePostingStatus도 운영진이 아니면 COMMON_403을 던진다")
	void rejectsAdvancingByNonOperator() {
		Posting posting = publishablePosting("권한 확인용");
		postingService.publish(operator.getId(), posting.getId());

		assertThatThrownBy(() -> postingService.advanceStatus(other.getId(), posting.getId(),
			PostingStatus.DOC_REVIEW))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("deletePosting은 DRAFT 공고와 그 하위 포지션/문항을 같이 지운다")
	void deletesDraftPostingWithChildren() {
		Posting posting = publishablePosting("지울 공고");
		Long postingId = posting.getId();

		postingService.delete(operator.getId(), postingId);

		assertThat(postingRepository.findById(postingId)).isEmpty();
		assertThat(positionRepository.findAllByPostingOrderBySortOrder(posting)).isEmpty();
		assertThat(questionRepository.findAllByPostingOrderBySortOrder(posting)).isEmpty();
	}

	@Test
	@DisplayName("게시된 공고를 deletePosting하면 POSTING_409(NOT_DRAFT)를 던진다")
	void rejectsDeletingNonDraftPosting() {
		Posting posting = publishablePosting("삭제 거부용");
		postingService.publish(operator.getId(), posting.getId());

		assertThatThrownBy(() -> postingService.delete(operator.getId(), posting.getId()))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				assertThat(((BusinessException)e).getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(((BusinessException)e).getReason()).isEqualTo(PostingConflictReason.NOT_DRAFT.name());
			});
	}

	@Test
	@DisplayName("게시했다가 DRAFT로 되돌린 공고에 스크랩이 남아 있어도 deletePosting이 같이 지우고 500 없이 끝난다")
	void deletesDraftPostingWithLeftoverScrap() {
		Posting posting = publishablePosting("스크랩 남은 공고");
		postingService.publish(operator.getId(), posting.getId());
		// 게시 중일 때 쌓인 스크랩. fk_scraps_posting_id만 있고 cascade는 없어서 delete 전에 안 지우면 500이 남
		scrapRepository.insertIfAbsent(operator.getId(), posting.getId());
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DRAFT);

		postingService.delete(operator.getId(), posting.getId());

		assertThat(postingRepository.findById(posting.getId())).isEmpty();
		assertThat(scrapRepository.countByPosting(posting)).isZero();
	}

	@Test
	@DisplayName("getPostingStatus는 공고의 현재 상태를 돌려준다")
	void getPostingStatusReturnsCurrentStatus() {
		Posting posting = publishablePosting("상태 조회용");

		assertThat(postingService.getPostingStatus(posting.getId())).isEqualTo(PostingStatus.DRAFT);

		postingService.publish(operator.getId(), posting.getId());

		assertThat(postingService.getPostingStatus(posting.getId())).isEqualTo(PostingStatus.RECRUITING);
	}

}
