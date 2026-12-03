package com.mozip.domain.message.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.User;

import tools.jackson.databind.ObjectMapper;

class MessageBodySubstitutionTest {

	private final MessageBodySubstitution substitution = new MessageBodySubstitution(new ObjectMapper());
	private final Posting posting = Posting.create(null, "테스트 공고");
	private final User applicant = User.create("01000000000", "encoded", "지원자", false, LocalDateTime.now());

	@Test
	@DisplayName("{이름}과 {포지션}을 지원서 기준으로 치환한다")
	void substitutesNameAndPosition() {
		Position position = Position.create(posting, null, "프론트엔드", null, 0);
		Application application = Application.create(posting, position, applicant);
		application.submit("{\"name\":\"홍길동\"}", LocalDateTime.now());

		String result = substitution.substitute("{이름}님, {포지션} 공지입니다", application);

		assertThat(result).isEqualTo("홍길동님, 프론트엔드 공지입니다");
	}

	@Test
	@DisplayName("포지션 없는 모집이면 {포지션}을 빈 문자열로 치환한다")
	void substitutesEmptyPositionWhenMissing() {
		Application application = Application.create(posting, null, applicant);
		application.submit("{\"name\":\"홍길동\"}", LocalDateTime.now());

		String result = substitution.substitute("{이름}님, {포지션}에 지원하셨습니다", application);

		assertThat(result).isEqualTo("홍길동님, 에 지원하셨습니다");
	}

	@Test
	@DisplayName("profileSnapshot이 없으면(제출 전 지원서) {이름}을 빈 문자열로 치환한다")
	void substitutesEmptyNameWhenNoProfileSnapshot() {
		Application application = Application.create(posting, null, applicant);

		String result = substitution.substitute("{이름}님", application);

		assertThat(result).isEqualTo("님");
	}

}
