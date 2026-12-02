package com.mozip.domain.posting.entity;

import java.util.Map;

// FILE_LINK 문항이 파일로 받을 수 있는 형식. Question.fileTypes(공고 작성자가 고른 허용 형식)와
// ApplicationService가 첨부 fileKey의 확장자를 이 형식으로 바꿔 비교하는 데 같이 씀
public enum FileType {

	PDF,
	IMAGE,
	PPT,
	MP4,
	ZIP;

	private static final Map<String, FileType> BY_EXTENSION = Map.of(
		".pdf", PDF,
		".png", IMAGE,
		".jpg", IMAGE,
		".jpeg", IMAGE,
		".webp", IMAGE,
		".ppt", PPT,
		".pptx", PPT,
		".mp4", MP4,
		".zip", ZIP);

	// fileKey 끝의 확장자(".pdf" 등)로 형식을 찾음. 모르는 확장자면 null (호출하는 쪽에서 검증 실패로 처리)
	public static FileType fromExtension(String fileKey) {
		int dot = fileKey.lastIndexOf('.');
		if (dot < 0) {
			return null;
		}
		return BY_EXTENSION.get(fileKey.substring(dot).toLowerCase());
	}

}
