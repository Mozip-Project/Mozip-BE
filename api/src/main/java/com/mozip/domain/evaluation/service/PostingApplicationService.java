package com.mozip.domain.evaluation.service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.evaluation.dto.ApplicationSort;
import com.mozip.domain.evaluation.dto.PositionCount;
import com.mozip.domain.evaluation.dto.PostingApplicationPage;
import com.mozip.domain.evaluation.dto.PostingApplicationRow;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 지원자 관리 화면의 지원서 목록. 조회만 하고 결과는 운영진이 정한 실제 값을 그대로 보여 준다
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PostingApplicationService {

	public static final int PAGE_SIZE = 10;

	private final ApplicationService applicationService;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final UserRepository userRepository;
	private final OrganizationAccessChecker organizationAccessChecker;

	public PostingApplicationPage findApplications(Long userId, Long postingId, Long positionId, String keyword,
		ApplicationSort sort, Integer page) {
		int pageNumber = page != null ? page : 1;
		if (pageNumber < 1) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("page", page);
		}
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		if (!organizationAccessChecker.isOperatorOf(userId, posting.getOrganization().getId())) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", posting.getOrganization().getId());
		}
		List<Position> positions = positionRepository.findAllByPostingOrderBySortOrder(posting);
		if (positionId != null && positions.stream().noneMatch(position -> position.getId().equals(positionId))) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("positionId", positionId);
		}

		List<Candidate> keywordMatched = loadCandidates(posting).stream()
			.filter(candidate -> candidate.matchesKeyword(keyword))
			.toList();
		List<Candidate> positionMatched = keywordMatched.stream()
			.filter(candidate -> positionId == null || candidate.isInPosition(positionId))
			.sorted(comparatorOf(sort))
			.toList();

		int totalPages = (positionMatched.size() + PAGE_SIZE - 1) / PAGE_SIZE;
		List<PostingApplicationRow> rows = positionMatched.stream()
			.skip((long)(pageNumber - 1) * PAGE_SIZE)
			.limit(PAGE_SIZE)
			.map(candidate -> PostingApplicationRow.of(candidate.application()))
			.toList();
		return new PostingApplicationPage(rows, keywordMatched.size(), countByPosition(positions, keywordMatched),
			pageNumber, totalPages);
	}

	// 이름은 지원서마다 따로 조회하지 않고 한 번에 가져와 검색과 정렬에 씀
	private List<Candidate> loadCandidates(Posting posting) {
		List<Application> applications = applicationService.getSubmittedApplications(posting.getId());
		List<Long> applicantIds = applications.stream().map(application -> application.getUser().getId()).toList();
		Map<Long, String> nameByUserId = userRepository.findAllById(applicantIds).stream()
			.collect(Collectors.toMap(User::getId, User::getName));
		return applications.stream()
			.map(application -> new Candidate(application,
				nameByUserId.getOrDefault(application.getUser().getId(), "")))
			.toList();
	}

	// 지원서가 없는 포지션도 0으로 넣어 탭이 검색어에 따라 사라지지 않게 함
	private List<PositionCount> countByPosition(List<Position> positions, List<Candidate> candidates) {
		Map<Long, Long> countByPositionId = candidates.stream()
			.filter(candidate -> candidate.application().getPosition() != null)
			.collect(Collectors.groupingBy(candidate -> candidate.application().getPosition().getId(),
				Collectors.counting()));
		return positions.stream()
			.map(position -> new PositionCount(position, countByPositionId.getOrDefault(position.getId(), 0L).intValue()))
			.toList();
	}

	// 같은 값이면 id 순으로 정해 쪽을 넘겨도 순서가 흔들리지 않게 함
	private static Comparator<Candidate> comparatorOf(ApplicationSort sort) {
		Comparator<Candidate> bySubmittedAt = Comparator.comparing(
			candidate -> candidate.application().getSubmittedAt(), Comparator.nullsLast(Comparator.naturalOrder()));
		Comparator<Candidate> byName = Comparator.comparing(Candidate::name);
		Comparator<Candidate> byId = Comparator.comparing(candidate -> candidate.application().getId());
		return switch (sort != null ? sort : ApplicationSort.SUBMITTED_DESC) {
			case SUBMITTED_DESC -> bySubmittedAt.reversed().thenComparing(byId.reversed());
			case SUBMITTED_ASC -> bySubmittedAt.thenComparing(byId);
			case NAME_ASC -> byName.thenComparing(byId);
			case NAME_DESC -> byName.reversed().thenComparing(byId);
		};
	}

	private record Candidate(Application application, String name) {

		boolean matchesKeyword(String keyword) {
			if (keyword == null || keyword.isBlank()) {
				return true;
			}
			return name.toLowerCase(Locale.ROOT).contains(keyword.trim().toLowerCase(Locale.ROOT));
		}

		boolean isInPosition(Long positionId) {
			return application.getPosition() != null && application.getPosition().getId().equals(positionId);
		}
	}

}
