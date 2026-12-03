"""Canonical application schema fingerprint; excludes the operational DDL ledger."""
import hashlib
import json

SIGNATURE_SQL = """
SELECT json_build_object(
 'columns', (SELECT json_agg(x ORDER BY x.table_name, x.ordinal_position) FROM
   (SELECT table_name, column_name, ordinal_position, data_type, udt_name,
           character_maximum_length, is_nullable, column_default
    FROM information_schema.columns WHERE table_schema='public' AND table_name <> 'mozip_ddl_history') x),
 'constraints', (SELECT json_agg(x ORDER BY x.table_name,x.name) FROM
   (SELECT t.relname AS table_name, c.conname AS name, pg_get_constraintdef(c.oid) AS definition
    FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace
    WHERE n.nspname='public' AND t.relname <> 'mozip_ddl_history') x),
 'indexes', (SELECT json_agg(x ORDER BY x.tablename,x.indexname) FROM
   (SELECT tablename,indexname,indexdef FROM pg_indexes WHERE schemaname='public'
    AND tablename <> 'mozip_ddl_history') x)
);
"""


def digest(schema):
    return hashlib.sha256(json.dumps(schema, sort_keys=True, ensure_ascii=True).encode()).hexdigest()
