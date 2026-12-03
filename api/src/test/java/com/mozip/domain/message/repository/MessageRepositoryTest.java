package com.mozip.domain.message.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageStatus;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;

import jakarta.persistence.EntityManager;

// worker가 MESSAGE_DELIVERY 작업을 처리할 때 쓰는 조건부 UPDATE 확인 (#200)
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class MessageRepositoryTest {

	@Autowired
	private MessageRepository messageRepository;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private MessageDeliveryRepository messageDeliveryRepository;

	@Autowired
	private ApplicationRepository applicationRepository;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private UserRepository userRepository;

	private Message message;
	private MessageDelivery delivery1;
	private MessageDelivery delivery2;

	@BeforeEach
	void setUp() {
		Organization organization = organizationRepository.save(
			Organization.create("테스트 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true, null,
				null));
		Posting posting = postingRepository.save(Posting.create(organization, "테스트 공고"));
		User sender = userRepository.save(User.create("01000000000", "encoded", "운영진", false, LocalDateTime.now()));
		User applicant1 = userRepository.save(User.create("01000000001", "encoded", "지원자1", false, LocalDateTime.now()));
		User applicant2 = userRepository.save(User.create("01000000002", "encoded", "지원자2", false, LocalDateTime.now()));
		Application application1 = applicationRepository.save(Application.create(posting, null, applicant1));
		Application application2 = applicationRepository.save(Application.create(posting, null, applicant2));

		message = messageRepository.save(
			Message.createNoticeSending(posting, sender, MessageTarget.ALL, "제목", "본문"));
		delivery1 = messageDeliveryRepository.save(MessageDelivery.create(message, application1, "a1@gmail.com"));
		delivery2 = messageDeliveryRepository.save(MessageDelivery.create(message, application2, "a2@gmail.com"));
	}

	@Test
	@DisplayName("PENDING 전달이 남아 있으면 0건이고 SENDING을 유지한다")
	void doesNotMarkSentWhilePendingDeliveriesRemain() {
		int updated = messageRepository.markSentIfNoPendingDeliveries(message.getId(), LocalDateTime.now());

		assertThat(updated).isZero();
		assertThat(messageRepository.findById(message.getId()).orElseThrow().getStatus())
			.isEqualTo(MessageStatus.SENDING);
	}

	@Test
	@DisplayName("PENDING 전달이 일부만 처리됐으면 아직 0건이다")
	void doesNotMarkSentWhileOneDeliveryStillPending() {
		delivery1.markSuccess();
		messageDeliveryRepository.save(delivery1);

		int updated = messageRepository.markSentIfNoPendingDeliveries(message.getId(), LocalDateTime.now());

		assertThat(updated).isZero();
	}

	@Test
	@DisplayName("모든 전달이 PENDING을 벗어나면 1건이 바뀌고 sentAt이 남는다")
	void marksSentWhenNoPendingDeliveriesRemain() {
		delivery1.markSuccess();
		messageDeliveryRepository.save(delivery1);
		delivery2.markFailed("메일 발송 재시도 초과");
		messageDeliveryRepository.save(delivery2);
		// sent_at 컬럼은 timestamp(6)(마이크로초)라, 나노초까지 있는 LocalDateTime.now()를 그대로 비교하면
		// 플랫폼에 따라(특히 Linux) DB 왕복 후 정밀도가 달라져 어긋날 수 있어 미리 마이크로초로 자름
		LocalDateTime sentAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);

		int updated = messageRepository.markSentIfNoPendingDeliveries(message.getId(), sentAt);

		assertThat(updated).isEqualTo(1);
		// JPQL UPDATE는 이미 읽어 둔 엔티티(message)를 바꾸지 않아, 영속성 컨텍스트를 비우고 DB 값으로 다시 읽음
		entityManager.clear();
		Message reloaded = messageRepository.findById(message.getId()).orElseThrow();
		assertThat(reloaded.getStatus()).isEqualTo(MessageStatus.SENT);
		assertThat(reloaded.getSentAt()).isEqualTo(sentAt);

		assertThat(messageRepository.markSentIfNoPendingDeliveries(message.getId(), LocalDateTime.now()))
			.isZero();
	}

}
