package com.mozip.domain.organization.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import com.mozip.global.common.BaseEntity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "job_keywords", uniqueConstraints = @UniqueConstraint(name = "uk_job_keywords_category_code", columnNames = {"category_id", "code"}))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class JobKeyword extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "category_id", nullable = false, foreignKey = @ForeignKey(name = "fk_job_keywords_category_id"))
	private JobCategory category;

	@Column(nullable = false)
	private Integer code;

	@Column(nullable = false, length = 20)
	private String keyword;

	private JobKeyword(JobCategory category, Integer code, String keyword) {
		this.category = category;
		this.code = code;
		this.keyword = keyword;
	}

	public static JobKeyword create(JobCategory category, Integer code, String keyword) {
		return new JobKeyword(category, code, keyword);
	}

}
