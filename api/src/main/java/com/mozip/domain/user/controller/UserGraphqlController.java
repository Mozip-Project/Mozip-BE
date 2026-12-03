package com.mozip.domain.user.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.dto.Me;
import com.mozip.domain.user.dto.UpdateProfileInput;
import com.mozip.domain.user.entity.Experience;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.ExperienceRepository;
import com.mozip.domain.user.service.UserService;
import com.mozip.global.security.AuthUser;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class UserGraphqlController {

	private final UserService userService;
	private final ExperienceRepository experienceRepository;
	private final MemberRepository memberRepository;
	private final SchoolRepository schoolRepository;
	private final FileService fileService;

	@QueryMapping
	public Me me(@AuthenticationPrincipal AuthUser authUser) {
		return userService.me(authUser.userId());
	}

	@MutationMapping
	public Me updateProfile(@Argument @Valid UpdateProfileInput input, @AuthenticationPrincipal AuthUser authUser) {
		return userService.updateProfile(authUser.userId(), input);
	}

	@MutationMapping
	public boolean withdraw(@AuthenticationPrincipal AuthUser authUser) {
		userService.withdraw(authUser.userId());
		return true;
	}

	@MutationMapping
	public boolean requestPhoneChange(@Argument String newPhone, @AuthenticationPrincipal AuthUser authUser) {
		return userService.requestPhoneChange(authUser.userId(), newPhone);
	}

	@MutationMapping
	public boolean verifyPhoneChange(@Argument String newPhone, @Argument String code,
		@AuthenticationPrincipal AuthUser authUser) {
		return userService.verifyPhoneChange(authUser.userId(), newPhone, code);
	}

	// 소속 단체 드롭다운 항목, 단체와 팀을 함께 조회
	@SchemaMapping(typeName = "Me")
	public List<Member> memberships(Me me) {
		return memberRepository.findAllWithOrganizationAndTeamByUserId(me.id());
	}

	// profileImageUrl 컬럼은 fileKey를 저장하므로 조회마다 presigned GET URL로 변환 (Organization.logoUrl과 같은 방식)
	@SchemaMapping(typeName = "Me", field = "profileImageUrl")
	public String meProfileImageUrl(Me me) {
		return me.profileImageUrl() == null ? null : fileService.presignPublicGet(me.profileImageUrl());
	}

	// Me record의 profileImageUrl 필드 자체가 fileKey값이라 그대로 반환 (Application.profileImageFileKey와 같은 방식)
	@SchemaMapping(typeName = "Me", field = "profileImageFileKey")
	public String meProfileImageFileKey(Me me) {
		return me.profileImageUrl();
	}

	@BatchMapping(typeName = "User", field = "profileImageUrl")
	public Map<User, String> profileImageUrl(List<User> users) {
		List<String> fileKeys = users.stream().map(User::getProfileImageUrl).filter(Objects::nonNull).toList();
		Map<String, String> urlsByFileKey = fileService.presignPublicGet(fileKeys);
		return users.stream().collect(LinkedHashMap::new,
			(map, user) -> map.put(user, urlsByFileKey.get(user.getProfileImageUrl())), Map::putAll);
	}

	// 지원자마다 다른 학교도 한 번에 조회해 트랜잭션 밖에서 지연 로딩하지 않도록 함
	@BatchMapping(typeName = "User", field = "school")
	public Map<User, School> school(List<User> users) {
		List<Long> schoolIds = users.stream().filter(user -> user.getSchool() != null)
			.map(user -> user.getSchool().getId()).distinct().toList();
		Map<Long, School> schools = schoolRepository.findAllById(schoolIds).stream()
			.collect(Collectors.toMap(School::getId, Function.identity()));
		return users.stream().filter(user -> user.getSchool() != null)
			.collect(Collectors.toMap(Function.identity(), user -> schools.get(user.getSchool().getId())));
	}

	// User를 여러 명 조회할 때(예: organizations.members.user.experiences) N+1을 막기 위한 배치 조회
	@BatchMapping(typeName = "User", field = "experiences")
	public Map<User, List<Experience>> experiences(List<User> users) {
		List<Long> userIds = users.stream().map(User::getId).toList();

		Map<Long, List<Experience>> byUserId = experienceRepository.findByUserIdIn(userIds)
			.stream()
			.collect(Collectors.groupingBy(experience -> experience.getUser().getId()));

		return users.stream()
			.collect(Collectors.toMap(Function.identity(), user -> byUserId.getOrDefault(user.getId(), List.of())));
	}

}
