-- Catalog metadata only. Run in the isolated training cluster.
SELECT json_build_object(
  'tables', (SELECT json_agg(table_schema || '.' || table_name ORDER BY table_schema, table_name)
              FROM information_schema.tables
              WHERE table_type = 'BASE TABLE' AND table_schema NOT IN ('information_schema', 'pg_catalog')),
  'constraints', (SELECT json_agg(json_build_object('table', n.nspname || '.' || t.relname,
                   'name', c.conname, 'kind', c.contype, 'type', pg_get_constraintdef(c.oid),
                   'references', CASE WHEN c.contype='f' THEN r.nspname || '.' || rt.relname END)
                  ORDER BY n.nspname, t.relname, c.conname)
                  FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid
                  JOIN pg_namespace n ON n.oid=t.relnamespace
                  LEFT JOIN pg_class rt ON rt.oid=c.confrelid
                  LEFT JOIN pg_namespace r ON r.oid=rt.relnamespace
                  WHERE n.nspname NOT IN ('pg_catalog','information_schema')),
  'indexes', (SELECT json_agg(json_build_object('table', schemaname || '.' || tablename,
               'name', indexname, 'definition', indexdef) ORDER BY schemaname, tablename, indexname)
              FROM pg_indexes WHERE schemaname NOT IN ('pg_catalog','information_schema')));
