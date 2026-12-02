package com.mozip.domain.organization.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.dto.CreateOrganizationInput;
import com.mozip.domain.organization.dto.OrganizationRegistration;
import com.mozip.domain.organization.dto.ResubmitOrganizationInput;
import com.mozip.domain.organization.dto.UpdateOrganizationInput;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationFieldTag;
import com.mozip.domain.organization.entity.OrganizationKeyword;
import com.mozip.domain.organization.entity.OrganizationLink;
import com.mozip.domain.organization.entity.OrganizationLinkType;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.exception.OrganizationConflictReason;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.exception.OrganizationInputReason;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationFieldTagRepository;
import com.mozip.domain.organization.repository.OrganizationKeywordRepository;
import com.mozip.domain.organization.repository.OrganizationLinkRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.payment.service.SubscriptionService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrganizationService {

	private static final int KEYWORD_SUGGESTION_LIMIT = 10;
	// 키워드와 링크 컬럼 길이 (DDL과 같음)
	private static final int KEYWORD_MAX_LENGTH = 20;
	private static final int LINK_MAX_LENGTH = 500;
	// 단체 id는 1부터라 0을 넘기면 아무 단체도 빼지 않음
	private static final long NO_ORGANIZATION = 0L;

	private final OrganizationRepository organizationRepository;
	private final MemberRepository memberRepository;
	private final OrganizationKeywordRepository keywordRepository;
	private final OrganizationFieldTagRepository fieldTagRepository;
	private final OrganizationLinkRepository linkRepository;
	private final UserRepository userRepository;
	private final SchoolRepository schoolRepository;
	private final SubscriptionService subscriptionService;
	private final ApplicationEventPublisher eventPublisher;
	private final OrganizationEmailVerificationService emailVerificationService;
	private final FileService fileService;
	private final JobKeywordCatalog jobKeywordCatalog;

	@Transactional
	public Organization updateLogo(Long organizationId, String fileKey, Long requesterId) {
		// 발급 당시 purpose와 다른 fileKey가 들어오는 것을 막음 (예: 다른 purpose로 발급받은 키 재사용)
		if (!fileKey.startsWith(FilePurpose.ORG_LOGO.keyPrefix() + "/")) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("fileKey", fileKey);
		}
		Organization organization = getOrganization(organizationId);
		if (!memberRepository.existsByOrganizationIdAndUserIdAndLeftAtIsNull(organizationId, requesterId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN).addContext("userId", requesterId);
		}
		organization.updateLogo(fileKey);
		return organization;
	}

	// 단체를 만들고 호출자를 대표자로 등록, 같은 요청이 두 번 오면 단체가 두 개 생김 (중복 제출은 프론트에서 막음)
	// 이름 중복과 메일 중복은 미승인 단체를 빼고 검사하며, 메일은 10분 안에 인증을 마친 것만 받음
	@Transactional
	public Organization createOrganization(Long userId, CreateOrganizationInput input) {
		validate(input);
		validateProofFileKey(input.proofFileKey());
		String name = input.name().strip();
		String email = emailVerificationService.normalize(input.email());
		requireNameAvailable(name, null);
		emailVerificationService.requireNotUsed(email, null);
		emailVerificationService.requireConfirmed(email);
		User user = userRepository.findById(userId)
			.orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND).addContext("userId", userId));
		School school = findSchool(input.schoolId());
		Organization organization = organizationRepository.save(Organization.create(name, input.type(),
			input.councilLevel(), input.scope(), school, input.noTeam(), input.proofLink(), input.proofFileKey(),
			email));
		memberRepository.save(Member.create(organization, user, null, MemberRole.REPRESENTATIVE));
		subscriptionService.startFreeTrial(organization.getId());
		emailVerificationService.consumeAfterCommit(email);
		// 커밋 후 운영팀 디스코드에 심사 요청을 보냄 (리스너 실패는 단체 생성에 영향 없음)
		publishReviewRequest(organization, user, null);
		return organization;
	}

	// 미승인된 단체의 등록 정보를 고쳐 다시 심사 대기로 돌림, 대표자만 가능
	// 메일을 바꾸면 새 메일은 인증을 마쳐야 하고, 저장된 메일 그대로면 다시 인증하지 않음
	@Transactional
	public Organization resubmitOrganization(Long userId, Long organizationId, ResubmitOrganizationInput input) {
		organizationRepository.lockById(organizationId);
		Organization organization = getOrganization(organizationId);
		requireRepresentative(userId, organizationId);
		if (!organization.isRejected()) {
			throw new BusinessException(OrganizationErrorCode.CONFLICT, OrganizationConflictReason.NOT_REJECTED)
				.addContext("organizationId", organizationId)
				.addContext("reviewStatus", organization.getReviewStatus());
		}
		validate(input);
		validateProofFileKey(input.proofFileKey());
		String name = input.name().strip();
		String email = emailVerificationService.normalize(input.email());
		boolean emailChanged = !email.equalsIgnoreCase(organization.getEmail());
		requireNameAvailable(name, organizationId);
		emailVerificationService.requireNotUsed(email, organizationId);
		if (emailChanged) {
			emailVerificationService.requireConfirmed(email);
		}
		School school = findSchool(input.schoolId());
		String previousRejectReason = organization.getRejectReason();
		organization.resubmit(name, input.type(), input.councilLevel(), input.scope(), school, email,
			input.proofLink(), input.proofFileKey());
		if (emailChanged) {
			emailVerificationService.consumeAfterCommit(email);
		}
		User representative = userRepository.findById(userId)
			.orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND).addContext("userId", userId));
		publishReviewRequest(organization, representative, previousRejectReason);
		return organization;
	}

	// 단체 이름을 쓸 수 있으면 true. 앞뒤 공백을 지우고 대소문자를 무시해 전체 단체와 비교하고 미승인 단체 이름은 다시 쓸 수 있음
	public boolean isNameAvailable(String name) {
		String stripped = name == null ? "" : name.strip();
		if (stripped.isEmpty() || stripped.length() > Organization.NAME_MAX_LENGTH) {
			return false;
		}
		return !organizationRepository.existsByNormalizedName(stripped.toLowerCase(Locale.ROOT),
			ReviewStatus.REJECTED, NO_ORGANIZATION);
	}

	// 개설 완료(승인) 안내를 봤다고 기록, 소속 운영진만 (아니면 COMMON_403). 이미 봤으면 처음 본 시각을 그대로 둠
	@Transactional
	public Organization markApprovalNoticeSeen(Long userId, Long organizationId) {
		organizationRepository.lockById(organizationId);
		Organization organization = getOrganization(organizationId);
		if (!memberRepository.existsByOrganizationIdAndUserIdAndLeftAtIsNull(organizationId, userId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("organizationId", organizationId)
				.addContext("userId", userId);
		}
		if (!organization.isApproved()) {
			throw new BusinessException(OrganizationErrorCode.CONFLICT, OrganizationConflictReason.NOT_APPROVED)
				.addContext("organizationId", organizationId)
				.addContext("reviewStatus", organization.getReviewStatus());
		}
		organization.markApprovalNoticeSeen(LocalDateTime.now());
		return organization;
	}

	// 단체 프로필 수정, 그 단체 운영진만 가능. 키워드/분야/링크는 보낸 목록으로 전체 교체
	@Transactional
	public Organization updateOrganization(Long userId, Long organizationId, UpdateOrganizationInput input) {
		// 같은 단체 동시 수정은 단체 행을 잠가 차례로 처리
		organizationRepository.lockById(organizationId);
		Organization organization = getOrganization(organizationId);
		if (!memberRepository.existsByOrganizationIdAndUserIdAndLeftAtIsNull(organizationId, userId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("organizationId", organizationId)
				.addContext("userId", userId);
		}
		validateFields(organization, input.fields());
		List<OrganizationLink> links = toLinks(organization, input.links());

		organization.updateProfile(input.tagline(), input.description(), blankToNull(input.email()));

		fieldTagRepository.deleteAllByOrganization(organization);
		fieldTagRepository.saveAll(new LinkedHashSet<>(input.fields()).stream()
			.map(field -> OrganizationFieldTag.create(organization, field))
			.toList());

		keywordRepository.deleteAllByOrganization(organization);
		keywordRepository.saveAll(normalizeKeywords(input.keywords()).stream()
			.map(keyword -> OrganizationKeyword.create(organization, keyword))
			.toList());

		linkRepository.deleteAllByOrganization(organization);
		linkRepository.saveAll(links);
		return organization;
	}

	// 승인된 단체의 인기 키워드를 우선하고 남은 후보를 직무 코드표의 접두 일치 키워드로 채움
	public List<String> getKeywordSuggestions(String prefix) {
		String trimmed = prefix == null ? "" : prefix.strip();
		if (trimmed.isEmpty() || trimmed.length() > KEYWORD_MAX_LENGTH) {
			return List.of();
		}
		LinkedHashMap<String, String> suggestions = new LinkedHashMap<>();
		keywordRepository.findKeywordsByPrefix(escapeLike(trimmed) + "%", ReviewStatus.APPROVED,
			PageRequest.of(0, KEYWORD_SUGGESTION_LIMIT))
			.forEach(keyword -> suggestions.putIfAbsent(keyword.toLowerCase(Locale.ROOT), keyword));
		jobKeywordCatalog.suggest(trimmed, KEYWORD_SUGGESTION_LIMIT)
			.forEach(keyword -> suggestions.putIfAbsent(keyword.toLowerCase(Locale.ROOT), keyword));
		return suggestions.values().stream().limit(KEYWORD_SUGGESTION_LIMIT).toList();
	}

	public Organization getOrganization(Long organizationId) {
		return organizationRepository.findWithSchoolById(organizationId)
			.orElseThrow(() -> new BusinessException(OrganizationErrorCode.ORGANIZATION_NOT_FOUND)
				.addContext("organizationId", organizationId));
	}

	// 단체(학교 포함)를 읽고 행을 잠금, 같은 단체의 쓰기(초대, 링크 발급, 팀 저장)를 차례로 처리
	public Organization getOrganizationForUpdate(Long organizationId) {
		Organization organization = getOrganization(organizationId);
		organizationRepository.lockById(organizationId);
		return organization;
	}

	// 심사 전이거나 반려된 단체는 소속 운영진에게만 보이고, 그 외에는 ORG_404
	public Organization getVisibleOrganization(Long organizationId, Long userId) {
		Organization organization = getOrganization(organizationId);
		if (organization.getReviewStatus() != ReviewStatus.APPROVED
			&& (userId == null
			|| !memberRepository.existsByOrganizationIdAndUserIdAndLeftAtIsNull(organizationId, userId))) {
			throw new BusinessException(OrganizationErrorCode.ORGANIZATION_NOT_FOUND)
				.addContext("organizationId", organizationId);
		}
		return organization;
	}

	// 운영진 전용 필드(members, 심사 증빙)를 볼 수 있는 단체 id
	public Set<Long> getManageableOrganizationIds(Long userId, Collection<Organization> organizations) {
		if (userId == null || organizations.isEmpty()) {
			return Set.of();
		}
		return Set.copyOf(memberRepository.findOrganizationIdsByUserIdAndOrganizationIn(userId, organizations));
	}

	// 학생회 세부 구분은 학생회에만 넣을 수 있고 학생회도 비워 둘 수 있음
	private static void validate(OrganizationRegistration input) {
		boolean council = input.type() == OrganizationType.STUDENT_COUNCIL;
		if (!council && input.councilLevel() != null) {
			throw invalid(OrganizationInputReason.COUNCIL_LEVEL_NOT_ALLOWED);
		}
		boolean union = input.scope() == OrganizationScope.UNION;
		if (union && input.schoolId() != null) {
			throw invalid(OrganizationInputReason.SCHOOL_NOT_ALLOWED);
		}
		if (!union && input.schoolId() == null) {
			throw invalid(OrganizationInputReason.SCHOOL_REQUIRED);
		}
	}

	// 증빙 없이 등록/재등록할 수 있어 null은 통과. 값이 있으면 발급 당시 purpose와 다른 fileKey 재사용(다른 접두사)과
	// 업로드가 실제로 끝나지 않은 fileKey(S3에 없음)를 막음
	private void validateProofFileKey(String fileKey) {
		if (fileKey == null) {
			return;
		}
		if (!fileKey.startsWith(FilePurpose.ORG_PROOF.keyPrefix() + "/")) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("proofFileKey", fileKey);
		}
		try {
			fileService.headObjectSize(fileKey);
		} catch (NoSuchKeyException e) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("proofFileKey", fileKey);
		}
	}

	// 미승인되지 않은 다른 단체가 같은 이름을 쓰면 ORG_409 NAME_DUPLICATED
	private void requireNameAvailable(String name, Long excludedOrganizationId) {
		if (organizationRepository.existsByNormalizedName(name.toLowerCase(Locale.ROOT), ReviewStatus.REJECTED,
			excludedOrganizationId == null ? NO_ORGANIZATION : excludedOrganizationId)) {
			throw new BusinessException(OrganizationErrorCode.CONFLICT, OrganizationConflictReason.NAME_DUPLICATED)
				.addContext("name", name);
		}
	}

	private void requireRepresentative(Long userId, Long organizationId) {
		if (!memberRepository.existsByOrganizationIdAndUserIdAndRoleAndLeftAtIsNull(organizationId, userId,
			MemberRole.REPRESENTATIVE)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("organizationId", organizationId)
				.addContext("userId", userId);
		}
	}

	private void publishReviewRequest(Organization organization, User representative, String previousRejectReason) {
		School school = organization.getSchool();
		eventPublisher.publishEvent(new OrganizationReviewRequestedEvent(organization.getId(), organization.getName(),
			organization.getType(), organization.getCouncilLevel(), organization.getScope(),
			school == null ? null : school.getName(), representative.getId(), representative.getName(),
			organization.getEmail(), organization.getProofLink(), organization.getProofFileUrl(),
			organization.getProofFileKey(), previousRejectReason));
	}

	// 학생회가 아니면 활동 분야 1개 이상, 학생회는 활동 분야 없음
	private static void validateFields(Organization organization, List<OrganizationField> fields) {
		if (organization.isStudentCouncil() && !fields.isEmpty()) {
			throw invalid(OrganizationInputReason.FIELDS_NOT_ALLOWED);
		}
		if (!organization.isStudentCouncil() && fields.isEmpty()) {
			throw invalid(OrganizationInputReason.FIELDS_REQUIRED);
		}
	}

	// 앞뒤 공백을 지우고 같은 키워드는 한 번만 남김 (순서 유지)
	private static Set<String> normalizeKeywords(List<String> keywords) {
		Set<String> normalized = new LinkedHashSet<>();
		for (String keyword : keywords) {
			normalized.add(keyword.strip());
		}
		return normalized;
	}

	// 스킴이 없으면 https://를 붙이고 호스트로 type을 추정
	// http, https가 아니거나 https://를 붙여 컬럼 길이를 넘으면 거부
	private static List<OrganizationLink> toLinks(Organization organization, List<String> urls) {
		Set<String> seen = new LinkedHashSet<>();
		for (String raw : urls) {
			String url = raw.strip();
			if (!url.contains("://")) {
				url = "https://" + url;
			}
			if (!isHttp(url) || url.length() > LINK_MAX_LENGTH) {
				throw invalid(OrganizationInputReason.LINK_URL_INVALID).addContext("url", url);
			}
			seen.add(url);
		}
		return seen.stream()
			.map(url -> OrganizationLink.create(organization, OrganizationLinkType.fromHost(hostOf(url)), url))
			.toList();
	}

	private static String hostOf(String url) {
		try {
			String host = new URI(url).getHost();
			if (host == null || host.isBlank()) {
				throw invalid(OrganizationInputReason.LINK_URL_INVALID).addContext("url", url);
			}
			return host;
		} catch (URISyntaxException e) {
			throw invalid(OrganizationInputReason.LINK_URL_INVALID).addContext("url", url);
		}
	}

	private static boolean isHttp(String url) {
		String lower = url.toLowerCase(Locale.ROOT);
		return lower.startsWith("http://") || lower.startsWith("https://");
	}

	// 빈 문자열은 null로 저장
	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

	// like 패턴 문자를 !로 이스케이프
	private static String escapeLike(String value) {
		return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
	}

	private School findSchool(Long schoolId) {
		if (schoolId == null) {
			return null;
		}
		return schoolRepository.findById(schoolId)
			.orElseThrow(() -> invalid(OrganizationInputReason.SCHOOL_NOT_FOUND).addContext("schoolId", schoolId));
	}

	private static BusinessException invalid(OrganizationInputReason reason) {
		return new BusinessException(CommonErrorCode.INVALID_INPUT, reason);
	}

}
