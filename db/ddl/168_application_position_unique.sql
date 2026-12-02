-- 168_application_position_unique.sql
-- 같은 공고의 다른 포지션에도 지원할 수 있게 applications의 unique(posting_id, user_id)를 없애고,
-- 포지션별 모집은 (posting_id, position_id, user_id), 통합 모집(position_id is null)은 (posting_id, user_id)
-- 부분 unique index로 바꿈. 부분 unique index는 JPA로 표현할 수 없어 DDL에만 둠.
-- 기존 unique는 환경마다 이름이 다를 수 있어(054_member_left_at.sql과 같은 이유) 이름 대신 컬럼으로 찾아 지움

do $$
declare
    target text;
begin
    for target in
        select c.conname
        from pg_constraint c
        where c.conrelid = 'applications'::regclass
          and c.contype = 'u'
          and (select array_agg(a.attname::text order by a.attname)
               from unnest(c.conkey) k join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k)
              = array['posting_id', 'user_id']
    loop
        execute format('alter table applications drop constraint %I', target);
    end loop;
end $$;

create unique index if not exists uk_applications_posting_position_user
    on applications (posting_id, position_id, user_id)
    where position_id is not null;

create unique index if not exists uk_applications_posting_user_no_position
    on applications (posting_id, user_id)
    where position_id is null;
