package com.mozip.domain.auth.controller;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.auth.dto.ChangePasswordInput;
import com.mozip.domain.auth.service.AuthService;
import com.mozip.global.security.AuthUser;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class AuthGraphqlController {

	private final AuthService authService;

	@MutationMapping
	public boolean changePassword(@Argument @Valid ChangePasswordInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		authService.changePassword(authUser.userId(), input);
		return true;
	}

}
