package com.mozip.performance;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import com.mozip.MozipApplication;
import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.global.security.jwt.JwtProvider;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

// HTTP 서버를 띄우는 명시적 Gradle 태스크 전용 진입점. 일반 테스트에서는 실행하지 않는다.
@Slf4j
public class PerformanceServer {
	public static void main(String[] args) throws Exception {
		var app = new SpringApplication(MozipApplication.class, TestcontainersConfiguration.class);
		var context = app.run("--spring.config.location=file:tools/performance/application.properties",
			"--spring.profiles.active=performance");
		var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
		Map<String, Object> fixture = transaction.execute(status -> {
			var f = new DocEvaluationFixtures(context);
			var organization = f.organization();
			var operator = f.user("측정 운영진");
			f.member(organization, operator, MemberRole.REPRESENTATIVE);
			var recruiting = f.recruitingPosting(organization);
			var position = f.position(recruiting, "측정 포지션", 0);
			var question = f.question(recruiting, 0);
			var review = f.posting(organization, false);
			var reviewPosition = f.position(review, "평가 포지션", 0);
			for (int i = 0; i < 500; i++) f.submitted(review, reviewPosition, "합성 지원자 " + i);
			var jwt = context.getBean(JwtProvider.class);
			var tokens = new ArrayList<String>();
			for (int i = 0; i < 100; i++) {
				var user = f.user("부하 사용자 " + i);
				tokens.add(jwt.createAccessToken(user.getId(), Authority.USER));
			}
			var postings = context.getBean(PostingRepository.class);
			for (int i = 0; i < 3000; i++) {
				var posting = Posting.create(organization, (i % 100 == 0 ? "KUSITMS " : "합성 공고 ") + i);
				posting.publishNow(LocalDateTime.now());
				postings.save(posting);
			}
			return Map.<String, Object>of("baseUrl", "http://127.0.0.1:18080", "tokens", tokens,
				"operatorToken", jwt.createAccessToken(operator.getId(), Authority.USER),
				"postingId", recruiting.getId(), "positionId", position.getId(), "questionId", question.getId(),
				"reviewPostingId", review.getId(), "postingCount", 3002, "reviewApplicantCount", 500);
		});
		Files.createDirectories(Path.of("tools/performance/results"));
		Files.writeString(Path.of("tools/performance/results/fixture.json"),
			context.getBean(ObjectMapper.class).writeValueAsString(fixture));
		log.info("PERFORMANCE_READY http://127.0.0.1:18080 (3002 postings, 500 applications, 100 isolated users)");
	}
}
