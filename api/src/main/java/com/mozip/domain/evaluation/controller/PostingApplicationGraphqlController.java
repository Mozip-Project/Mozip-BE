package com.mozip.domain.evaluation.controller;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.evaluation.dto.ApplicationSort;
import com.mozip.domain.evaluation.dto.PostingApplicationPage;
import com.mozip.domain.evaluation.service.PostingApplicationService;
import com.mozip.global.security.AuthUser;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class PostingApplicationGraphqlController {

	private final PostingApplicationService postingApplicationService;

	@QueryMapping
	public PostingApplicationPage postingApplications(@Argument Long postingId, @Argument Long positionId,
		@Argument String keyword, @Argument ApplicationSort sort, @Argument Integer page,
		@AuthenticationPrincipal AuthUser authUser) {
		return postingApplicationService.findApplications(authUser.userId(), postingId, positionId, keyword, sort,
			page);
	}

}
