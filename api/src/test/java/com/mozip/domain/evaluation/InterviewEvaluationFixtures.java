package com.mozip.domain.evaluation;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.beans.factory.BeanFactory;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.entity.Opinion;
import com.mozip.domain.evaluation.repository.InterviewEvaluationRepository;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewApplicant;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.entity.Interviewer;
import com.mozip.domain.interview.repository.InterviewApplicantRepository;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.interview.repository.InterviewRepository;
import com.mozip.domain.interview.repository.InterviewerRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.repository.PostingRepository;

// 면접 평가 테스트 데이터. 단체, 회원, 지원서는 DocEvaluationFixtures를 같이 씀
public class InterviewEvaluationFixtures {

	private final DocEvaluationFixtures docFixtures;
	private final PostingRepository postingRepository;
	private final ApplicationRepository applicationRepository;
	private final InterviewRepository interviewRepository;
	private final InterviewApplicantRepository interviewApplicantRepository;
	private final InterviewerRepository interviewerRepository;
	private final InterviewQuestionRepository interviewQuestionRepository;
	private final InterviewEvaluationRepository interviewEvaluationRepository;

	public InterviewEvaluationFixtures(BeanFactory beans, DocEvaluationFixtures docFixtures) {
		this.docFixtures = docFixtures;
		this.postingRepository = beans.getBean(PostingRepository.class);
		this.applicationRepository = beans.getBean(ApplicationRepository.class);
		this.interviewRepository = beans.getBean(InterviewRepository.class);
		this.interviewApplicantRepository = beans.getBean(InterviewApplicantRepository.class);
		this.interviewerRepository = beans.getBean(InterviewerRepository.class);
		this.interviewQuestionRepository = beans.getBean(InterviewQuestionRepository.class);
		this.interviewEvaluationRepository = beans.getBean(InterviewEvaluationRepository.class);
	}

	// 서류 결과를 확정하고 면접 단계(INTERVIEW)까지 온 면접 공고
	public Posting interviewPosting(Organization organization, boolean scorePerQuestion) {
		Posting posting = Posting.create(organization, "면접 평가 테스트 공고 " + System.nanoTime());
		posting.updateInterviewStep(true, 20, 5, AssignRule.ALL_MEMBERS, null, null);
		posting.changeInterviewScorePerQuestion(scorePerQuestion);
		posting.publishNow(LocalDateTime.now());
		posting.advanceStatus(PostingStatus.DOC_REVIEW, LocalDateTime.now());
		Long postingId = postingRepository.save(posting).getId();
		postingRepository.confirmDocResult(postingId, LocalDateTime.now());
		Posting confirmed = postingRepository.findById(postingId).orElseThrow();
		confirmed.advanceStatus(PostingStatus.DOC_RESULT_NOTICE, LocalDateTime.now());
		confirmed.advanceStatus(PostingStatus.INTERVIEW, LocalDateTime.now());
		return postingRepository.saveAndFlush(confirmed);
	}

	// 서류 합격한 제출 지원서
	public Application docPassed(Posting posting, Position position, String applicantName) {
		Application application = docFixtures.submitted(posting, position, applicantName);
		application.decideDocResult(DocResult.PASS);
		return applicationRepository.save(application);
	}

	// 면접 칸 하나에 지원자와 면접관을 넣음. 칸마다 시작 시각을 다르게 둠
	public Interview interview(Posting posting, List<Application> applicants, List<Member> interviewers) {
		LocalDateTime startAt = LocalDateTime.now().plusDays(1).plusMinutes(interviewRepository.count() * 30);
		Interview interview = interviewRepository.save(Interview.create(posting, startAt, startAt.plusMinutes(20), 1));
		for (Application applicant : applicants) {
			interviewApplicantRepository.save(InterviewApplicant.create(interview, applicant));
		}
		for (Member interviewer : interviewers) {
			interviewerRepository.save(Interviewer.create(interview, interviewer));
		}
		return interview;
	}

	public InterviewQuestion question(Posting posting, Position position, String content, int sortOrder) {
		return interviewQuestionRepository.save(InterviewQuestion.create(posting, position, content, sortOrder));
	}

	// 저장 버튼까지 누른(SAVED) 평가
	public InterviewEvaluation saved(Application application, Member member, Opinion opinion,
		List<InterviewScore> scores) {
		InterviewEvaluation evaluation = InterviewEvaluation.create(application, member);
		evaluation.submit(opinion, scores, null, LocalDateTime.now());
		return interviewEvaluationRepository.save(evaluation);
	}

	// 자동 저장만 된(DRAFT) 평가
	public InterviewEvaluation drafted(Application application, Member member, Opinion opinion) {
		InterviewEvaluation evaluation = InterviewEvaluation.create(application, member);
		evaluation.saveDraft(opinion, List.of(), null);
		return interviewEvaluationRepository.save(evaluation);
	}

}
