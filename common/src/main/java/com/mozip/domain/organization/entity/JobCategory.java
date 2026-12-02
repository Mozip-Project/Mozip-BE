package com.mozip.domain.organization.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import com.mozip.global.common.BaseEntity;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "job_categories", uniqueConstraints = @UniqueConstraint(name = "uk_job_categories_code", columnNames = "code"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class JobCategory extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Integer code;

	@Column(nullable = false, length = 50)
	private String name;

	private JobCategory(Integer code, String name) {
		this.code = code;
		this.name = name;
	}

	public static JobCategory create(Integer code, String name) {
		return new JobCategory(code, name);
	}

}
