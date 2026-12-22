-- psql -XqAt 执行，输出只包含原表各列。
SELECT format('SELECT json_build_object(''key'',%L,''rows'',json_agg(json_build_array(%s) ORDER BY ctid)) FROM %I;',table_name,string_agg(quote_ident(column_name),',' order by ordinal_position),table_name)
FROM information_schema.columns WHERE table_schema='public' AND table_name ~ '^p[0-9]{4}$' AND column_name<>'snapshot_day' GROUP BY table_name ORDER BY table_name \gexec
