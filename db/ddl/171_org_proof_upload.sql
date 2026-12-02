-- 171_org_proof_upload.sql
-- 단체 등록/재등록 증빙 파일을 S3 업로드(ORG_PROOF)로 받기 위해 proof_file_key 컬럼 추가.
-- 기존 proof_file_url(외부 링크 문자열)은 지우지 않고 그대로 둠 (key가 없는 예전 데이터는 그 값을 그대로 보여줌)

alter table organizations add column if not exists proof_file_key varchar(500);
