package com.mozip.domain.file.dto;

import java.util.Map;

import com.mozip.domain.file.exception.FileErrorCode;
import com.mozip.global.exception.BusinessException;

// 업로드 용도별 저장 경로, contentType별 확장자와 용량 제한
public enum FilePurpose {

	ORG_LOGO("org-logo", Map.of(
		"image/png", new FileFormat(".png", 10 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 10 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 10 * 1024 * 1024),
		"image/svg+xml", new FileFormat(".svg", 10 * 1024 * 1024))),
	POSTING_IMAGE("posting-image", Map.of(
		"image/png", new FileFormat(".png", 10 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 10 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 10 * 1024 * 1024))),
	// 포트폴리오 등 FILE_LINK 문항 첨부는 모든 허용 형식에 파일당 20MB 적용
	APPLICATION_ATTACHMENT("application-attachment", Map.of(
		"application/pdf", new FileFormat(".pdf", 20 * 1024 * 1024),
		"image/png", new FileFormat(".png", 20 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 20 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 20 * 1024 * 1024),
		"application/vnd.ms-powerpoint", new FileFormat(".ppt", 20 * 1024 * 1024),
		"application/vnd.openxmlformats-officedocument.presentationml.presentation",
			new FileFormat(".pptx", 20 * 1024 * 1024),
		"video/mp4", new FileFormat(".mp4", 20 * 1024 * 1024),
		"application/zip", new FileFormat(".zip", 20 * 1024 * 1024),
		// 브라우저마다 zip의 contentType을 이렇게 보내기도 함
		"application/x-zip-compressed", new FileFormat(".zip", 20 * 1024 * 1024))),
	PROFILE_IMAGE("profile-image", Map.of(
		"image/png", new FileFormat(".png", 10 * 1024 * 1024),
		"image/jpeg", new FileFormat(".jpg", 10 * 1024 * 1024),
		"image/webp", new FileFormat(".webp", 10 * 1024 * 1024))),
	// 단체 등록/재등록 증빙은 파일당 10MB 적용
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
