-- 167_question_file_options.sql
-- FILE_LINK 문항이 파일/URL 중 뭘 받을지, 파일이면 어떤 형식(PDF/IMAGE/PPT/MP4)을 받을지 공고 작성자가 정함

alter table questions add column if not exists accept_file boolean;
alter table questions add column if not exists accept_link boolean;
alter table questions add column if not exists file_types text[];
