package com.mozip.domain.message.service;

import org.springframework.stereotype.Component;

import com.mozip.domain.application.entity.Application;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// 메시지 본문의 {이름}/{포지션} 변수를 지원서 기준으로 치환. 메일 발송(#200)과 알림에서 메시지 조회(#201)가 같이 씀
@Component
@RequiredArgsConstructor
public class MessageBodySubstitution {

	private final ObjectMapper objectMapper;

	public String substitute(String template, Application application) {
		String name = extractName(application.getProfileSnapshot());
		String position = application.getPosition() == null ? "" : application.getPosition().getName();
		return template.replace("{이름}", name).replace("{포지션}", position);
	}

	// 이름은 제출 시점 프로필(profileSnapshot)에서 읽음. 제출 전(DRAFT) 지원서는 profileSnapshot이 없어 빈 문자열
	private String extractName(String profileSnapshotJson) {
		if (profileSnapshotJson == null) {
			return "";
		}
		JsonNode node = objectMapper.readTree(profileSnapshotJson).get("name");
		return node == null || node.isNull() ? "" : node.asString();
	}

}
