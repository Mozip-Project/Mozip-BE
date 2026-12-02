-- 161_organization_approval_notice.sql
-- 대표자가 개설 완료(승인) 안내를 처음 확인한 시각. null이면 아직 안 봄 (#161)
alter table organizations add column if not exists approval_notice_seen_at timestamp(6);
