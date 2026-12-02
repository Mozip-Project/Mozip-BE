package com.mozip.domain.discord.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.ReportReason;
import com.mozip.domain.posting.exception.ReportErrorCode;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.ReportRepository;
import com.mozip.domain.posting.service.ReportService;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;

// 실제 커밋 후 발송과 롤백 시 미발송을 검증하므로 테스트 전체에 @Transactional을 붙이지 않음
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"discord.review-channel-id=review-channel", "discord.report-channel-id=report-channel",
	"discord.environment=dev"})
class PostingReportListenerTest {

	@Autowired
	private ReportService reportService;

	@Autowired
	private ReportRepository reportRepository;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@MockitoBean
	private DiscordClient discordClient;

	private Organization organization;
	private Posting posting;
	private User user;

	@BeforeEach
	void setUp() {
		String suffix = Long.toString(ThreadLocalRandom.current().nextLong(100_000_000L, 1_000_000_000L));
		organization = organizationRepository.save(Organization.create("신고 알림 테스트 " + suffix,
			OrganizationType.CLUB, null, OrganizationScope.UNION, null, false, null, null));
		posting = Posting.create(organization, "신고 대상 공고");
		posting.publishNow(LocalDateTime.now());
		posting = postingRepository.save(posting);
		user = userRepository.save(User.create("01" + suffix, "encoded", "신고자", false, LocalDateTime.now()));
	}

	@Test
	@DisplayName("신고를 커밋한 뒤에만 신고 전용 채널로 환경과 신고 정보를 보낸다")
	@SuppressWarnings("unchecked")
	void sendsOnlyAfterCommit() {
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			assertThat(reportService.report(user.getId(), posting.getId(), ReportReason.FALSE_INFO, "@everyone 허위 정보"))
				.isTrue();
			verifyNoInteractions(discordClient);
		});

		ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
		verify(discordClient).createMessage(eq("report-channel"), payload.capture());
		assertThat(payload.getValue().get("content")).isEqualTo("**[DEV] 공고 신고 접수**");
		assertThat(payload.getValue().get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
		assertThat(payload.getValue()).doesNotContainKey("components");
		Map<String, Object> embed = ((List<Map<String, Object>>)payload.getValue().get("embeds")).getFirst();
		Long reportId = Long.valueOf(((String)embed.get("title")).substring("신고 ID ".length()));
		assertThat(reportRepository.findById(reportId)).get().satisfies(report -> {
			assertThat(report.getUser().getId()).isEqualTo(user.getId());
			assertThat(report.getPosting().getId()).isEqualTo(posting.getId());
			assertThat(report.getDetail()).isEqualTo("@everyone 허위 정보");
		});
		List<Map<String, Object>> fields = (List<Map<String, Object>>)embed.get("fields");
		assertThat(fields).extracting(field -> field.get("name"), field -> field.get("value"))
			.contains(
				tuple("공고 ID", posting.getId().toString()),
				tuple("공고 제목", "신고 대상 공고"),
				tuple("단체 ID", organization.getId().toString()),
				tuple("단체 이름", organization.getName()),
				tuple("신고자 회원 ID", user.getId().toString()),
				tuple("신고 사유", "허위 정보"),
				tuple("상세 내용", "@everyone 허위 정보"));
	}

	@Test
	@DisplayName("신고 저장 후 트랜잭션이 롤백되면 신고와 Discord 알림이 모두 남지 않는다")
	void doesNotSendOnRollback() {
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			reportService.report(user.getId(), posting.getId(), ReportReason.ETC, null);
			status.setRollbackOnly();
		});

		verifyNoInteractions(discordClient);
		assertThat(reportRepository.existsByUserAndPosting(user, posting)).isFalse();
	}

	@Test
	@DisplayName("중복 신고는 REPORT_409로 거부하고 추가 알림을 보내지 않는다")
	void doesNotSendForDuplicate() {
		reportService.report(user.getId(), posting.getId(), ReportReason.ETC, null);
		clearInvocations(discordClient);

		assertThatThrownBy(() -> reportService.report(user.getId(), posting.getId(), ReportReason.ETC, "중복"))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(ReportErrorCode.CONFLICT));
		verifyNoInteractions(discordClient);
	}

	@Test
	@DisplayName("Discord 전송이 실패해도 신고는 저장되고 true를 응답한다")
	void discordFailureDoesNotFailReport() {
		doThrow(new IllegalStateException("디스코드 장애"))
			.when(discordClient).createMessage(eq("report-channel"), any());

		assertThat(reportService.report(user.getId(), posting.getId(), ReportReason.INAPPROPRIATE, "부적절한 내용"))
			.isTrue();
		assertThat(reportRepository.existsByUserAndPosting(user, posting)).isTrue();
		verify(discordClient).createMessage(eq("report-channel"), any());
	}

}
