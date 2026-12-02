package com.mozip.domain.posting.dto;

import java.util.List;

import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;

public record PostingFilter(
	String keyword,
	Long schoolId,
	List<OrganizationScope> scopes,
	List<OrganizationType> organizationTypes,
	List<OrganizationField> fields,
	Boolean hasInterview,
	Boolean closingSoon
) {
}
