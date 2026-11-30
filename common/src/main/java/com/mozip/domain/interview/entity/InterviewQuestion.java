package com.mozip.domain.interview.entity;

import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.global.common.BaseEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 면접관이 면접 때 보는 미리 등록한 질문. 운영진만 봄
@Getter
@Entity
@Table(name = "interview_questions")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InterviewQuestion extends BaseEntity {

	public static final int CONTENT_MAX_LENGTH = 300;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "posting_id", nullable = false)
	private Posting posting;

	// 적용 포지션, null = 공통 질문. 포지션이 지워지면 공통 질문으로 떨어짐
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "position_id")
	@OnDelete(action = OnDeleteAction.SET_NULL)
	private Position position;

	@Column(nullable = false, length = CONTENT_MAX_LENGTH)
	private String content;

	@Column(nullable = false)
	private int sortOrder;

	private InterviewQuestion(Posting posting, Position position, String content, int sortOrder) {
		this.posting = posting;
		change(position, content, sortOrder);
	}

	public static InterviewQuestion create(Posting posting, Position position, String content, int sortOrder) {
		return new InterviewQuestion(posting, position, content, sortOrder);
	}

	// 목록 전체 교체 때 남은 질문의 포지션, 내용, 순서를 바꿈
	public void change(Position position, String content, int sortOrder) {
		if (content == null || content.isBlank()) {
			throw new IllegalArgumentException("면접 질문 내용이 비어 있습니다.");
		}
		if (content.length() > CONTENT_MAX_LENGTH) {
			throw new IllegalArgumentException("면접 질문은 300자를 넘을 수 없습니다.");
		}
		this.position = position;
		this.content = content;
		this.sortOrder = sortOrder;
	}

	// 이 지원서의 포지션에 적용되는 질문인지. 공통 질문은 모두에게 적용
	public boolean appliesTo(Position applicationPosition) {
		if (position == null) {
			return true;
		}
		return applicationPosition != null && position.getId().equals(applicationPosition.getId());
	}

}
