package com.mozip.domain.evaluation.service;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.evaluation.dto.ReviewerInput;
import com.mozip.domain.evaluation.entity.Reviewer;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.ReviewerInputReason;
import com.mozip.domain.evaluation.repository.ReviewerRepository;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.service.NotificationService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 서류 평가자 지정과 조회. 운영진만 보고 고치며, 목록을 통째로 받아 교체함
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewerService {

	private final ReviewerRepository reviewerRepository;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final MemberRepository memberRepository;
	private final OrganizationAccessChecker organizationAccessChecker;
	private final NotificationService notificationService;

	public List<Reviewer> findAll(Long userId, Long postingId) {
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireOperator(userId, posting);
		return reviewerRepository.findAllByPostingOrderById(posting);
	}

	// 보낸 목록에 없는 기존 지정은 지우고, 이미 있던 (포지션, 운영진) 쌍은 그대로 둠
	// 알림은 이 공고의 평가자가 아니었던 운영진에게만 한 번씩 보냄. 다른 포지션으로 옮겨진 운영진은 다시 안 보냄
	@Transactional
	public List<Reviewer> assign(Long userId, Long postingId, List<ReviewerInput> inputs) {
		// 같은 공고의 지정이 겹쳐 서로의 교체를 덮어쓰지 않게 공고 행을 잠금
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireOperator(userId, posting);
		// 임시저장 공고는 포지션을 지우고 다시 만들어서(PostingService.replacePositions) 포지션 지정이 사라짐
		if (posting.isDraft()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSTING_NOT_PUBLISHED)
				.addContext("postingId", postingId);
		}
		// 결과가 확정된 뒤에는 서류 평가를 더 받지 않음
		if (posting.isDocResultConfirmed()) {
			throw new BusinessException(EvaluationErrorCode.RESULT_CONFIRMED).addContext("postingId", postingId);
		}

		List<ReviewerInput> reviewerInputs = inputs == null ? List.of() : inputs;
		Map<Long, Position> positionById = positionRepository.findAllByPostingOrderBySortOrder(posting).stream()
			.collect(Collectors.toMap(Position::getId, Function.identity()));
		validatePositions(reviewerInputs, positionById);
		Map<Long, Member> memberById = findMembers(posting, reviewerInputs);

		Set<Assignment> requested = new LinkedHashSet<>();
		for (ReviewerInput input : reviewerInputs) {
			for (Long memberId : input.memberIds()) {
				requested.add(new Assignment(input.positionId(), memberId));
			}
		}
		List<Reviewer> existing = reviewerRepository.findAllByPostingOrderById(posting);
		Set<Long> previousMemberIds = existing.stream()
			.map(reviewer -> reviewer.getMember().getId())
			.collect(Collectors.toSet());
		Set<Assignment> kept = new HashSet<>();
		for (Reviewer reviewer : existing) {
			Assignment assignment = Assignment.of(reviewer);
			if (requested.contains(assignment)) {
				kept.add(assignment);
			} else {
				reviewerRepository.delete(reviewer);
			}
		}
		Set<Member> newMembers = new LinkedHashSet<>();
		for (Assignment assignment : requested) {
			if (kept.contains(assignment)) {
				continue;
			}
			Position position = assignment.positionId() == null ? null : positionById.get(assignment.positionId());
			Member member = memberById.get(assignment.memberId());
			reviewerRepository.save(Reviewer.create(posting, position, member));
			if (!previousMemberIds.contains(member.getId())) {
				newMembers.add(member);
			}
		}
		notifyAssigned(posting, newMembers);
		return reviewerRepository.findAllByPostingOrderById(posting);
	}

	private static void validatePositions(List<ReviewerInput> inputs, Map<Long, Position> positionById) {
		Set<Long> seenPositionIds = new HashSet<>();
		for (ReviewerInput input : inputs) {
			if (input.positionId() != null && !positionById.containsKey(input.positionId())) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSITION_NOT_IN_POSTING)
					.addContext("positionId", input.positionId());
			}
			// HashSet은 null도 한 번만 담아서 전체 포지션(null)이 두 번 나와도 여기서 걸림
			if (!seenPositionIds.add(input.positionId())) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ReviewerInputReason.POSITION_DUPLICATED)
					.addContext("positionId", input.positionId());
			}
		}
	}

	// 나간 운영진(leftAt)이나 다른 단체 운영진은 평가자가 될 수 없음
	private Map<Long, Member> findMembers(Posting posting, List<ReviewerInput> inputs) {
		Set<Long> memberIds = inputs.stream()
			.flatMap(input -> input.memberIds().stream())
			.collect(Collectors.toSet());
		Map<Long, Member> memberById = memberRepository.findAllById(memberIds).stream()
			.collect(Collectors.toMap(Member::getId, Function.identity()));
		Long organizationId = posting.getOrganization().getId();
		for (Long memberId : memberIds) {
			Member member = memberById.get(memberId);
			if (member == null || member.getLeftAt() != null
				|| !member.getOrganization().getId().equals(organizationId)) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT,
					ReviewerInputReason.MEMBER_NOT_IN_ORGANIZATION)
					.addContext("postingId", posting.getId())
					.addContext("memberId", memberId);
			}
		}
		return memberById;
	}

	// 공고 제목은 100자까지라 알림 제목 한도(200자)를 넘지 않음. 프론트 평가 화면 주소가 정해지지 않아 링크는 비움
	private void notifyAssigned(Posting posting, Set<Member> members) {
		String title = posting.getTitle() + " 서류 평가자로 지정됐어요";
		for (Member member : members) {
			notificationService.send(member.getUser().getId(), NotificationType.EVALUATION_REQUEST,
				posting.getOrganization().getId(), title, null);
		}
	}

	private void requireOperator(Long userId, Posting posting) {
		Long organizationId = posting.getOrganization().getId();
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", organizationId);
		}
	}

	// 지정 한 건을 (포지션, 운영진) 쌍으로 비교. 포지션 null은 전체 포지션
	private record Assignment(Long positionId, Long memberId) {

		static Assignment of(Reviewer reviewer) {
			Long positionId = reviewer.getPosition() == null ? null : reviewer.getPosition().getId();
			return new Assignment(positionId, reviewer.getMember().getId());
		}

	}

}
