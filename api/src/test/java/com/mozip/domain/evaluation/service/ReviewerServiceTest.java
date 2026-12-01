package com.mozip.domain.evaluation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.dto.ReviewerInput;
import com.mozip.domain.evaluation.entity.Reviewer;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.ReviewerInputReason;
import com.mozip.domain.evaluation.repository.ReviewerRepository;
import com.mozip.domain.notification.entity.Notification;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.repository.NotificationRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.exception.ErrorCode;

import jakarta.persistence.EntityManager;

// 서류 평가자 지정의 교체, 알림, 입력 검사. 운영진은 대표자와 부원 두 명
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class ReviewerServiceTest {

	@Autowired
	private ReviewerService reviewerService;

	@Autowired
	private ReviewerRepository reviewerRepository;

	@Autowired
	private NotificationRepository notificationRepository;

	@Autowired
	private PostingService postingService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private EntityManager entityManager;

	private DocEvaluationFixtures fixtures;
	private Organization organization;
	private User operator;
	private User staffUser;
	private Member representative;
	private Member staff;
	private Posting posting;
	private Position backend;
	private Position design;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		organization = fixtures.organization();
		operator = fixtures.user("대표 운영진");
		staffUser = fixtures.user("부원 운영진");
		representative = fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
		staff = fixtures.member(organization, staffUser, MemberRole.OPERATOR);
		posting = fixtures.posting(organization, false);
		backend = fixtures.position(posting, "백엔드", 0);
		design = fixtures.position(posting, "디자인", 1);
	}

	@Test
	@DisplayName("포지션별로 지정하면 전체 목록이 나오고, 두 포지션에 들어간 운영진도 알림은 한 번만 받는다")
	void assignsPerPositionAndNotifiesOnce() {
		List<Reviewer> reviewers = reviewerService.assign(operator.getId(), posting.getId(), List.of(
			input(backend.getId(), representative.getId(), staff.getId()),
			input(design.getId(), staff.getId())));

		assertThat(reviewers).extracting(reviewer -> reviewer.getPosition().getName(),
				reviewer -> reviewer.getMember().getId())
			.containsExactly(
				tuple("백엔드", representative.getId()),
				tuple("백엔드", staff.getId()),
				tuple("디자인", staff.getId()));
		assertThat(evaluationRequests(operator)).hasSize(1);
		assertThat(evaluationRequests(staffUser)).singleElement()
			.satisfies(notification -> {
				assertThat(notification.getTitle()).isEqualTo(posting.getTitle() + " 서류 평가자로 지정됐어요");
				assertThat(notification.getOrganization().getId()).isEqualTo(organization.getId());
			});
	}

	@Test
	@DisplayName("다시 지정하면 남는 지정은 id가 그대로이고, 빠진 지정은 지워지며, 새로 들어온 운영진에게만 알림이 간다")
	void replacesAndNotifiesOnlyNewMembers() {
		Reviewer kept = reviewerService.assign(operator.getId(), posting.getId(),
			List.of(input(backend.getId(), representative.getId()))).getFirst();
		Member third = fixtures.member(organization, fixtures.user("새 운영진"), MemberRole.OPERATOR);

		List<Reviewer> reviewers = reviewerService.assign(operator.getId(), posting.getId(), List.of(
			input(backend.getId(), representative.getId(), third.getId()),
			input(null, staff.getId())));

		assertThat(reviewers).extracting(Reviewer::getId).first().isEqualTo(kept.getId());
		assertThat(reviewers).extracting(reviewer -> reviewer.getMember().getId())
			.containsExactly(representative.getId(), third.getId(), staff.getId());
		assertThat(reviewers.get(2).getPosition()).isNull();
		assertThat(evaluationRequests(operator)).hasSize(1);
		assertThat(evaluationRequests(staffUser)).hasSize(1);
		assertThat(evaluationRequests(third.getUser())).hasSize(1);

		reviewerService.assign(operator.getId(), posting.getId(), List.of(input(design.getId(), staff.getId())));
		assertThat(reviewerService.findAll(operator.getId(), posting.getId()))
			.extracting(reviewer -> reviewer.getPosition().getName())
			.containsExactly("디자인");
		// 전체 포지션에서 디자인으로 옮겨졌을 뿐이라 다시 알리지 않음
		assertThat(evaluationRequests(staffUser)).hasSize(1);
	}

	@Test
	@DisplayName("빈 배열을 보내면 지정이 모두 풀린다")
	void clearsWithEmptyInput() {
		reviewerService.assign(operator.getId(), posting.getId(), List.of(input(backend.getId(), staff.getId())));

		assertThat(reviewerService.assign(operator.getId(), posting.getId(), List.of())).isEmpty();
		flushAndClear();
		assertThat(reviewerRepository.findAll()).noneMatch(reviewer -> reviewer.getPosting().getId()
			.equals(posting.getId()));
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403, 공고가 없으면 POSTING_404")
	void rejectsNonOperatorAndMissingPosting() {
		User outsider = fixtures.user("다른 회원");

		assertBusinessException(() -> reviewerService.assign(outsider.getId(), posting.getId(), List.of()),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> reviewerService.findAll(outsider.getId(), posting.getId()),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> reviewerService.assign(operator.getId(), -1L, List.of()),
			PostingErrorCode.NOT_FOUND, null);
	}

	@Test
	@DisplayName("임시저장 공고는 POSTING_NOT_PUBLISHED, 서류 결과 확정 뒤면 EVALUATION_423")
	void rejectsDraftAndConfirmedPosting() {
		Posting draft = postingRepository.save(Posting.create(organization, "임시저장 공고"));
		assertBusinessException(() -> reviewerService.assign(operator.getId(), draft.getId(), List.of()),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSTING_NOT_PUBLISHED);

		postingRepository.confirmDocResult(posting.getId(), LocalDateTime.now());
		flushAndClear();
		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(backend.getId(), staff.getId()))),
			EvaluationErrorCode.RESULT_CONFIRMED, null);
	}

	@Test
	@DisplayName("다른 공고의 포지션이면 POSITION_NOT_IN_POSTING, 같은 포지션이 두 번이면 POSITION_DUPLICATED")
	void rejectsInvalidPositions() {
		Position otherPosition = fixtures.position(fixtures.posting(organization, false), "다른 공고 포지션", 0);

		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(otherPosition.getId(), staff.getId()))),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSITION_NOT_IN_POSTING);
		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(backend.getId(), staff.getId()), input(backend.getId(), representative.getId()))),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSITION_DUPLICATED);
		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(null, staff.getId()), input(null, representative.getId()))),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSITION_DUPLICATED);
	}

	@Test
	@DisplayName("다른 단체 운영진이나 나간 운영진이면 MEMBER_NOT_IN_ORGANIZATION이고 기존 지정은 그대로다")
	void rejectsMembersOutsideOrganization() {
		reviewerService.assign(operator.getId(), posting.getId(), List.of(input(backend.getId(), staff.getId())));
		Member outsider = fixtures.member(fixtures.organization(), fixtures.user("남의 운영진"), MemberRole.OPERATOR);
		Member left = fixtures.member(organization, fixtures.user("나간 운영진"), MemberRole.OPERATOR);
		left.leave(LocalDateTime.now());
		flushAndClear();

		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(backend.getId(), outsider.getId()))),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.MEMBER_NOT_IN_ORGANIZATION);
		assertBusinessException(() -> reviewerService.assign(operator.getId(), posting.getId(),
				List.of(input(backend.getId(), left.getId()))),
			CommonErrorCode.INVALID_INPUT, ReviewerInputReason.MEMBER_NOT_IN_ORGANIZATION);
		assertThat(reviewerService.findAll(operator.getId(), posting.getId()))
			.extracting(reviewer -> reviewer.getMember().getId())
			.containsExactly(staff.getId());
	}

	@Test
	@DisplayName("포지션이 지워지면 그 포지션 지정도 지워지고, DRAFT로 되돌린 공고를 삭제하면 지정이 함께 지워진다")
	void removesReviewersWithPositionAndPosting() {
		reviewerService.assign(operator.getId(), posting.getId(), List.of(
			input(backend.getId(), staff.getId()),
			input(null, representative.getId())));
		flushAndClear();

		// 임시저장 공고의 포지션 교체(PostingService.replacePositions)와 같은 bulk delete
		positionRepository.deleteAllByPosting(postingRepository.findById(posting.getId()).orElseThrow());
		flushAndClear();
		assertThat(reviewerService.findAll(operator.getId(), posting.getId()))
			.extracting(reviewer -> reviewer.getMember().getId())
			.containsExactly(representative.getId());

		Posting reverted = postingRepository.findById(posting.getId()).orElseThrow();
		reverted.advanceStatus(PostingStatus.DRAFT, LocalDateTime.now());
		flushAndClear();
		postingService.delete(operator.getId(), posting.getId());
		flushAndClear();
		assertThat(postingRepository.findById(posting.getId())).isEmpty();
	}

	private static ReviewerInput input(Long positionId, Long... memberIds) {
		return new ReviewerInput(positionId, Arrays.asList(memberIds));
	}

	private List<Notification> evaluationRequests(User user) {
		return notificationRepository.findAllByUserIdOrderByCreatedAtDescIdDesc(user.getId(), Pageable.unpaged())
			.stream()
			.filter(notification -> notification.getType() == NotificationType.EVALUATION_REQUEST)
			.toList();
	}

	private void assertBusinessException(ThrowingCallable call, ErrorCode errorCode, Enum<?> reason) {
		assertThatThrownBy(call)
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				assertThat(((BusinessException)e).getErrorCode()).isEqualTo(errorCode);
				assertThat(((BusinessException)e).getReason()).isEqualTo(reason == null ? null : reason.name());
			});
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

}
