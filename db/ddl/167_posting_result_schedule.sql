-- 167_posting_result_schedule.sql
-- 공고 작성 화면에서 지원자에게 미리 안내할 서류/최종 결과 발표 예정일. 실제 단계 전환 시각(doc_result_at,
-- final_result_at)과는 다른 값이라 별도 컬럼으로 둠

alter table postings add column if not exists doc_result_scheduled_at timestamp(6);
alter table postings add column if not exists final_result_scheduled_at timestamp(6);
