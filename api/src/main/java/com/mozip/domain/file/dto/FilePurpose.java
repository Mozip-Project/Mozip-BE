package com.mozip.domain.file.dto;

import java.util.Map;

import com.mozip.domain.file.exception.FileErrorCode;
import com.mozip.global.exception.BusinessException;

// 업로드 용도별 저장 경로, contentType별 확장자와 용량 제한 (설계 초안 값이며 실제 정책 확정 시 조정)
public enum FilePurpose {

	ORG_LOGO("org-logo", Map.of(
		"image/png", new FileFormat(".png", 5 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 5 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 5 * 1024 * 1024),
		"image/svg+xml", new FileFormat(".svg", 5 * 1024 * 1024))),
	POSTING_IMAGE("posting-image", Map.of(
		"image/png", new FileFormat(".png", 10 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 10 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 10 * 1024 * 1024))),
	// FILE_LINK 문항 첨부. PDF/이미지/PPT는 20MB, MP4는 영상이라 100MB로 더 크게 둠
	// TODO: MP4 100MB는 설계 초안 값. S3 비용과 업로드 시간을 보고 팀에서 확정 필요 (#167)
	APPLICATION_ATTACHMENT("application-attachment", Map.of(
		"application/pdf", new FileFormat(".pdf", 20 * 1024 * 1024),
		"image/png", new FileFormat(".png", 20 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 20 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 20 * 1024 * 1024),
		"application/vnd.ms-powerpoint", new FileFormat(".ppt", 20 * 1024 * 1024),
		"application/vnd.openxmlformats-officedocument.presentationml.presentation",
			new FileFormat(".pptx", 20 * 1024 * 1024),
		"video/mp4", new FileFormat(".mp4", 100 * 1024 * 1024))),
	PROFILE_IMAGE("profile-image", Map.of(
		"image/png", new FileFormat(".png", 5 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 5 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 5 * 1024 * 1024))),
	// 단체 등록/재등록 증빙. 기획 확인 전 설계 초안 값(10MB)
	ORG_PROOF("org-proof", Map.of(
		"application/pdf", new FileFormat(".pdf", 10 * 1024 * 1024),
		"image/png", new FileFormat(".png", 10 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 10 * 1024 * 1024)));

	private final String keyPrefix;
	private final Map<String, FileFormat> formatsByContentType;

	FilePurpose(String keyPrefix, Map<String, FileFormat> formatsByContentType) {
		this.keyPrefix = keyPrefix;
		this.formatsByContentType = formatsByContentType;
	}

	public String keyPrefix() {
		return keyPrefix;
	}

	public void validate(String contentType, long size) {
		FileFormat format = formatsByContentType.get(contentType);
		if (format == null) {
			throw new BusinessException(FileErrorCode.UNSUPPORTED_FILE_TYPE)
				.addContext("purpose", name())
				.addContext("contentType", contentType);
		}
		if (size > format.maxSizeBytes()) {
			throw new BusinessException(FileErrorCode.FILE_TOO_LARGE)
				.addContext("purpose", name())
				.addContext("size", size);
		}
	}

	// validate()로 contentType을 먼저 검증한 뒤에 부른다
	public String extensionFor(String contentType) {
		return formatsByContentType.get(contentType).extension();
	}

	private record FileFormat(String extension, long maxSizeBytes) {
	}

}
