-- 仅用于专用空库装载后的 302 张公开表，技术日期不代表业务时间。
DO $$
DECLARE t text; n integer; tot integer := 0;
BEGIN
FOR t IN SELECT tablename FROM pg_tables WHERE schemaname='public' AND tablename ~ '^p[0-9]{4}$' LOOP
 EXECUTE format('ALTER TABLE %I ADD COLUMN snapshot_day date NOT NULL DEFAULT DATE ''2026-12-14''',t);
 EXECUTE format('SELECT count(*) FROM %I',t) INTO n;
 tot := tot+n;
END LOOP;
IF tot <> 2701 THEN RAISE EXCEPTION 'bad count %',tot; END IF;
RAISE NOTICE 'rows %',tot;
END $$;
