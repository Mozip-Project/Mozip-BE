-- 136_reviewer.sql
-- 포지션이 지워지면 그 포지션의 서류 평가자 지정도 같이 지움 (#136)
-- 임시저장으로 되돌린 공고는 포지션을 지우고 다시 만들어서(PostingService.replacePositions) 그대로 두면 FK 위반이 남
-- set null로 두면 그 포지션 평가자가 전체 포지션 평가자로 바뀌어서 cascade로 함
alter table reviewers drop constraint if exists fk_reviewers_position_id;
alter table reviewers add constraint fk_reviewers_position_id foreign key (position_id) references positions (id) on delete cascade;

-- 공고별 평가자 목록 조회와 교체에 씀
create index if not exists idx_reviewers_posting_id on reviewers (posting_id);
