-- application_position_unique.sql
-- 읽기 전용 배포 검사. 168번 DDL 누락이나 잘못된 인덱스를 이름과 실제 정의로 확인한다.
do $$
declare
    expected record;
begin
    if exists (
        select 1
        from pg_index i
        where i.indrelid = 'applications'::regclass and i.indisunique and i.indpred is null
          and (select array_agg(a.attname::text order by a.attname)
               from unnest(i.indkey::smallint[]) with ordinality k(attnum, position)
               join pg_attribute a on a.attrelid = i.indrelid and a.attnum = k.attnum
               where k.position <= i.indnkeyatts) = array['posting_id', 'user_id']
    ) then
        raise exception 'Legacy applications(posting_id,user_id) unique remains; apply 168_application_position_unique.sql';
    end if;

    for expected in
        select * from (values
            ('uk_applications_posting_position_user', array['posting_id','position_id','user_id'], '(position_id IS NOT NULL)'),
            ('uk_applications_posting_user_no_position', array['posting_id','user_id'], '(position_id IS NULL)')
        ) as v(index_name, columns, predicate)
    loop
        if not exists (
            select 1
            from pg_index i join pg_class c on c.oid = i.indexrelid
            where i.indrelid = 'applications'::regclass and c.relname = expected.index_name
              and i.indisunique and i.indisvalid and i.indisready
              and pg_get_expr(i.indpred, i.indrelid) = expected.predicate
              and (select array_agg(a.attname::text order by k.position)
                   from unnest(i.indkey::smallint[]) with ordinality k(attnum, position)
                   join pg_attribute a on a.attrelid = i.indrelid and a.attnum = k.attnum
                   where k.position <= i.indnkeyatts) = expected.columns
        ) then
            raise exception 'Missing or incorrect applications index: %; verify 168 DDL', expected.index_name;
        end if;
    end loop;
end $$;
