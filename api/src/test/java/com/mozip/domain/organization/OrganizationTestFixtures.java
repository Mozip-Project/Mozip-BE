package com.mozip.domain.organization;

import java.util.concurrent.ThreadLocalRandom;

import com.mozip.domain.organization.dto.CreateOrganizationInput;
import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.organization.service.OrganizationService;

// 단체 이름과 메일은 전체에서 겹치면 안 되고 HTTP 테스트가 커밋한 데이터도 남으므로 매번 새로 지음
public final class OrganizationTestFixtures {

	private OrganizationTestFixtures() {
	}

	public static String randomName() {
		return "단체-" + Long.toHexString(ThreadLocalRandom.current().nextLong(1L << 40, 1L << 44));
	}

	public static String randomEmail() {
		return "org-" + Long.toHexString(ThreadLocalRandom.current().nextLong(1L << 40, 1L << 44)) + "@example.com";
	}

	// 학교 데이터 없이 만들 수 있는 연합 동아리
	public static CreateOrganizationInput unionClub() {
		return input(randomName(), OrganizationType.CLUB, null, OrganizationScope.UNION, null, false);
	}

	public static CreateOrganizationInput input(String name, OrganizationType type, CouncilLevel councilLevel,
		OrganizationScope scope, Long schoolId, boolean noTeam) {
		return new CreateOrganizationInput(name, type, councilLevel, scope, schoolId, noTeam, null, null,
			randomEmail());
	}

	// 메일 인증을 마친 것으로 표시한 뒤 서비스로 만듦
	public static Organization create(OrganizationService service,
		OrganizationEmailVerificationCodeRepository codes, Long userId, CreateOrganizationInput input) {
		codes.markConfirmed(input.email());
		return service.createOrganization(userId, input);
	}

}
