package com.mozip.domain.auth.controller;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.stereotype.Controller;

import com.mozip.domain.auth.service.PhoneVerificationService;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class PhoneVerificationController {

	private final PhoneVerificationService phoneVerificationService;

	@MutationMapping
	public boolean requestPhoneVerification(@Argument String phone) {
		return phoneVerificationService.requestPhoneVerification(phone);
	}

	@MutationMapping
	public boolean verifyPhone(@Argument String phone, @Argument String code) {
		return phoneVerificationService.verifyPhone(phone, code);
	}

}
