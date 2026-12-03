package com.mozip.domain.organization.controller;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.organization.dto.CreateOrganizationInput;
import com.mozip.domain.organization.dto.ResubmitOrganizationInput;
import com.mozip.domain.organization.dto.TeamInput;
import com.mozip.domain.organization.dto.UpdateOrganizationInput;
import com.mozip.domain.organization.entity.Invitation;
import com.mozip.domain.organization.entity.InviteLink;
import com.mozip.domain.organization.dto.UpdateOrganizationLogoInput;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.RepresentativeTransfer;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationFieldTag;
import com.mozip.domain.organization.entity.OrganizationKeyword;
import com.mozip.domain.organization.entity.OrganizationLink;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationFieldTagRepository;
import com.mozip.domain.organization.repository.OrganizationKeywordRepository;
import com.mozip.domain.organization.repository.OrganizationLinkRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.organization.service.InvitationService;
import com.mozip.domain.organization.service.InviteProperties;
import com.mozip.domain.organization.service.MemberService;
import com.mozip.domain.organization.service.OrganizationEmailVerificationService;
import com.mozip.domain.organization.service.OrganizationService;
import com.mozip.domain.organization.service.RepresentativeTransferService;
import com.mozip.domain.organization.service.TeamService;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.AuthUser;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class OrganizationGraphqlController {

	private final OrganizationService organizationService;
	private final OrganizationEmailVerificationService emailVerificationService;
	private final MemberService memberService;
	private final InvitationService invitationService;
	private final TeamService teamService;
	private final RepresentativeTransferService representativeTransferService;
	private final InviteProperties inviteProperties;
	private final TeamRepository teamRepository;
	private final MemberRepository memberRepository;
	private final OrganizationKeywordRepository keywordRepository;
	private final OrganizationFieldTagRepository fieldTagRepository;
	private final OrganizationLinkRepository linkRepository;
	private final OrganizationRepository organizationRepository;
	private final SchoolRepository schoolRepository;
	private final FileService fileService;

	@MutationMapping
	public Organization updateOrganizationLogo(@Argument UpdateOrganizationLogoInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		return organizationService.updateLogo(input.organizationId(), input.fileKey(), authUser.userId());
	}

	@MutationMapping
	public Organization createOrganization(@Argument @Valid CreateOrganizationInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		return organizationService.createOrganization(authUser.userId(), input);
	}

	@QueryMapping
	public boolean organizationNameAvailable(@Argument String name) {
		return organizationService.isNameAvailable(name);
	}

	@MutationMapping
	public boolean requestOrganizationEmailVerification(@Argument String email) {
		return emailVerificationService.request(email);
	}

	@MutationMapping
	public boolean verifyOrganizationEmail(@Argument String email, @Argument String code) {
		return emailVerificationService.verify(email, code);
	}

	@MutationMapping
	public Organization resubmitOrganization(@Argument Long id, @Argument @Valid ResubmitOrganizationInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		return organizationService.resubmitOrganization(authUser.userId(), id, input);
	}

	@MutationMapping
	public Organization markApprovalNoticeSeen(@Argument Long organizationId,
		@AuthenticationPrincipal AuthUser authUser) {
		return organizationService.markApprovalNoticeSeen(authUser.userId(), organizationId);
	}

	@MutationMapping
	public Organization updateOrganization(@Argument Long id, @Argument @Valid UpdateOrganizationInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		return organizationService.updateOrganization(authUser.userId(), id, input);
	}

	@QueryMapping
	public Organization organization(@Argument Long id, @AuthenticationPrincipal AuthUser authUser) {
		return organizationService.getVisibleOrganization(id, authUser == null ? null : authUser.userId());
	}

	@QueryMapping
	public List<String> keywordSuggestions(@Argument String prefix) {
		return organizationService.getKeywordSuggestions(prefix);
	}

	@QueryMapping
	public List<Member> members(@Argument Long organizationId, @AuthenticationPrincipal AuthUser authUser) {
		return memberService.getMembers(authUser.userId(), organizationId);
	}

	// 성공하면 true, 실패는 errors[]로 응답
	@MutationMapping
	public boolean removeMember(@Argument Long memberId, @AuthenticationPrincipal AuthUser authUser) {
		memberService.removeMember(authUser.userId(), memberId);
		return true;
	}

	@MutationMapping
	public Invitation inviteMember(@Argument Long organizationId, @Argument String contact, @Argument Long teamId,
		@AuthenticationPrincipal AuthUser authUser) {
		return invitationService.inviteMember(authUser.userId(), organizationId, contact, teamId);
	}

	@MutationMapping
	public InviteLink createInviteLink(@Argument Long organizationId, @AuthenticationPrincipal AuthUser authUser) {
		return invitationService.createInviteLink(authUser.userId(), organizationId);
	}

	@MutationMapping
	public Member acceptInvitation(@Argument String code, @AuthenticationPrincipal AuthUser authUser) {
		return invitationService.acceptInvitation(authUser.userId(), code);
	}

	@MutationMapping
	public Invitation declineInvitation(@Argument String code, @AuthenticationPrincipal AuthUser authUser) {
		return invitationService.declineInvitation(authUser.userId(), code);
	}

	@MutationMapping
	public Invitation cancelInvitation(@Argument Long invitationId, @AuthenticationPrincipal AuthUser authUser) {
		return invitationService.cancelInvitation(authUser.userId(), invitationId);
	}

	@MutationMapping
	public List<Team> saveTeams(@Argument Long organizationId, @Argument List<TeamInput> teams,
		@AuthenticationPrincipal AuthUser authUser) {
		return teamService.saveTeams(authUser.userId(), organizationId, teams);
	}

	@MutationMapping
	public RepresentativeTransfer requestRepresentativeTransfer(@Argument Long memberId,
		@AuthenticationPrincipal AuthUser authUser) {
		return representativeTransferService.request(authUser.userId(), memberId);
	}

	@MutationMapping
	public RepresentativeTransfer respondRepresentativeTransfer(@Argument Long id, @Argument boolean accept,
		@AuthenticationPrincipal AuthUser authUser) {
		return representativeTransferService.respond(authUser.userId(), id, accept);
	}

	// 스키마 from/to를 엔티티 fromMember/toMember에 연결
	@SchemaMapping(typeName = "RepresentativeTransfer", field = "from")
	public Member transferFrom(RepresentativeTransfer transfer) {
		return transfer.getFromMember();
	}

	@SchemaMapping(typeName = "RepresentativeTransfer", field = "to")
	public Member transferTo(RepresentativeTransfer transfer) {
		return transfer.getToMember();
	}

	// 링크 주소 = 설정의 base-url + 토큰
	@SchemaMapping(typeName = "InviteLink")
	public String url(InviteLink link) {
		return inviteProperties.linkUrl(link.getToken());
	}

	// logoUrl 컬럼은 fileKey를 저장하므로 조회마다 presigned GET URL로 변환. 공개 이미지라 Redis에 캐싱된 URL을 재사용함
	@BatchMapping(typeName = "Organization", field = "logoUrl")
	public Map<Organization, String> logoUrl(List<Organization> organizations) {
		List<String> fileKeys = organizations.stream().map(Organization::getLogoUrl).filter(Objects::nonNull).toList();
		Map<String, String> urlsByFileKey = fileService.presignPublicGet(fileKeys);
		return organizations.stream().collect(LinkedHashMap::new,
			(map, organization) -> map.put(organization, urlsByFileKey.get(organization.getLogoUrl())), Map::putAll);
	}

	@BatchMapping(typeName = "OrganizationSummary", field = "logoUrl")
	public Map<Organization, String> summaryLogoUrl(List<Organization> organizations) {
		return logoUrl(organizations);
	}

	// 공고, 지원서 등에서 단체만 배치 조회한 경우에도 학교를 별도로 묶어 읽음
	@BatchMapping(typeName = "Organization", field = "school")
	public Map<Organization, School> school(List<Organization> organizations) {
		List<Long> schoolIds = organizations.stream().filter(organization -> organization.getSchool() != null)
			.map(organization -> organization.getSchool().getId()).distinct().toList();
		Map<Long, School> schools = schoolRepository.findAllById(schoolIds).stream()
			.collect(Collectors.toMap(School::getId, Function.identity()));
		return organizations.stream().filter(organization -> organization.getSchool() != null)
			.collect(Collectors.toMap(Function.identity(), organization -> schools.get(organization.getSchool().getId())));
	}

	@BatchMapping(typeName = "OrganizationSummary", field = "school")
	public Map<Organization, School> summarySchool(List<Organization> organizations) {
		return school(organizations);
	}

	@BatchMapping(typeName = "Team", field = "organization")
	public Map<Team, Organization> teamOrganization(List<Team> teams) {
		List<Long> organizationIds = teams.stream().map(team -> team.getOrganization().getId()).distinct().toList();
		Map<Long, Organization> organizations = organizationRepository.findAllById(organizationIds).stream()
			.collect(Collectors.toMap(Organization::getId, Function.identity()));
		return teams.stream().collect(Collectors.toMap(Function.identity(),
			team -> organizations.get(team.getOrganization().getId())));
	}

	@BatchMapping(typeName = "Organization")
	public Map<Organization, List<Team>> teams(List<Organization> organizations) {
		return groupByOrganization(organizations, teamRepository.findAllByOrganizationInOrderBySortOrderAscIdAsc(organizations),
			Team::getOrganization, Function.identity());
	}

	// 소속 운영진에게만 응답, 그 외에는 COMMON_403
	@BatchMapping(typeName = "Organization")
	public Map<Organization, List<Member>> members(List<Organization> organizations, Principal principal) {
		Set<Long> manageable = organizationService.getManageableOrganizationIds(userId(principal), organizations);
		if (!organizations.stream().allMatch(organization -> manageable.contains(organization.getId()))) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN);
		}
		return groupByOrganization(organizations,
			memberRepository.findAllWithUserAndTeamByOrganizationIn(organizations), Member::getOrganization,
			Function.identity());
	}

	@BatchMapping(typeName = "Organization")
	public Map<Organization, List<String>> keywords(List<Organization> organizations) {
		return groupByOrganization(organizations, keywordRepository.findAllByOrganizationInOrderById(organizations),
			OrganizationKeyword::getOrganization, OrganizationKeyword::getKeyword);
	}

	@BatchMapping(typeName = "Organization")
	public Map<Organization, List<OrganizationField>> fields(List<Organization> organizations) {
		return groupByOrganization(organizations, fieldTagRepository.findAllByOrganizationInOrderById(organizations),
			OrganizationFieldTag::getOrganization, OrganizationFieldTag::getField);
	}

	@BatchMapping(typeName = "Organization")
	public Map<Organization, List<OrganizationLink>> links(List<Organization> organizations) {
		return groupByOrganization(organizations, linkRepository.findAllByOrganizationInOrderById(organizations),
			OrganizationLink::getOrganization, Function.identity());
	}

	// 심사 증빙은 소속 운영진에게만 보이고 그 외에는 null
	@BatchMapping(typeName = "Organization")
	public Map<Organization, String> proofLink(List<Organization> organizations, Principal principal) {
		return manageableOnly(organizations, principal, Organization::getProofLink);
	}

	@BatchMapping(typeName = "Organization")
	public Map<Organization, String> proofFileUrl(List<Organization> organizations, Principal principal) {
		return manageableOnly(organizations, principal, this::resolveProofFileUrl);
	}

	// proofFileKey가 있을 때만 presigned GET URL로 변환. 레거시 proofFileUrl 컬럼은 서명 없이 저장된 그대로라
	// 언제 만료될지 알 수 없어 더는 읽지 않음(그 값이 있던 단체는 재등록 때 파일을 다시 올려야 함)
	private String resolveProofFileUrl(Organization organization) {
		String fileKey = organization.getProofFileKey();
		return fileKey == null ? null : fileService.presignGet(fileKey);
	}

	@BatchMapping(typeName = "Organization", field = "proofFileKey")
	public Map<Organization, String> proofFileKey(List<Organization> organizations, Principal principal) {
		return manageableOnly(organizations, principal, Organization::getProofFileKey);
	}

	// 미승인 사유도 소속 운영진에게만 보이고 그 외에는 null
	@BatchMapping(typeName = "Organization")
	public Map<Organization, String> rejectReason(List<Organization> organizations, Principal principal) {
		return manageableOnly(organizations, principal, Organization::getRejectReason);
	}

	// 개설 완료 안내 확인 시각도 소속 운영진에게만 보이고 그 외에는 null
	@BatchMapping(typeName = "Organization")
	public Map<Organization, LocalDateTime> approvalNoticeSeenAt(List<Organization> organizations,
		Principal principal) {
		return manageableOnly(organizations, principal, Organization::getApprovalNoticeSeenAt);
	}

	// 값이 null이면 Map에서 빼서 null로 응답
	private <T> Map<Organization, T> manageableOnly(List<Organization> organizations, Principal principal,
		Function<Organization, T> field) {
		Set<Long> manageable = organizationService.getManageableOrganizationIds(userId(principal), organizations);
		Map<Organization, T> result = new LinkedHashMap<>();
		for (Organization organization : organizations) {
			T value = field.apply(organization);
			if (manageable.contains(organization.getId()) && value != null) {
				result.put(organization, value);
			}
		}
		return result;
	}

	// 로그인 회원 id, 비로그인이면 null
	private static Long userId(Principal principal) {
		if (principal instanceof Authentication authentication
			&& authentication.getPrincipal() instanceof AuthUser authUser) {
			return authUser.userId();
		}
		return null;
	}

	// 자식 항목을 단체 id로 묶어 value로 고른 값을 담고, GraphQL이 넘긴 부모 객체를 키로 반환
	private static <T, R> Map<Organization, List<R>> groupByOrganization(List<Organization> organizations,
		List<T> items, Function<T, Organization> owner, Function<T, R> value) {
		Map<Long, List<R>> byOrganizationId = items.stream()
			.collect(Collectors.groupingBy(item -> owner.apply(item).getId(),
				Collectors.mapping(value, Collectors.toList())));
		Map<Organization, List<R>> result = new LinkedHashMap<>();
		for (Organization organization : organizations) {
			result.put(organization, byOrganizationId.getOrDefault(organization.getId(), List.of()));
		}
		return result;
	}

}
