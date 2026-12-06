import json,pathlib,subprocess
s=json.loads(pathlib.Path('/opt/mango/staging/audit-messenger-20261201.json').read_text()); assert s['name'].startswith('audit-messenger-20261201-'); assert s['dbname'].startswith('mango_audit_')
def sql(query):
 return subprocess.run(['docker','exec','-i',s['name'],'psql','-v','ON_ERROR_STOP=1','-U','mango_audit','-d',s['dbname']],input=query,text=True,check=True)
sql(pathlib.Path('/opt/mango/staging/runtime-role.sql').read_text())
sql('''SET ROLE mango_runtime;
SELECT current_user,count(*) FROM users;
UPDATE server_settings SET server_name=server_name WHERE id=1;
DO $$ BEGIN
 BEGIN CREATE TABLE forbidden_runtime_audit(id int); RAISE EXCEPTION 'Unexpected CREATE privilege'; EXCEPTION WHEN insufficient_privilege THEN RAISE NOTICE 'PASS: CREATE TABLE denied'; END;
 BEGIN DELETE FROM flyway_schema_history; RAISE EXCEPTION 'Unexpected Flyway privilege'; EXCEPTION WHEN insufficient_privilege THEN RAISE NOTICE 'PASS: Flyway modification denied'; END;
END $$;
SELECT rolname,rolsuper,rolcreatedb,rolcreaterole,rolbypassrls FROM pg_roles WHERE rolname=current_user;
''')
restore=s['dbname']+'_restore'; assert restore.startswith('mango_audit_')
subprocess.run(['docker','exec',s['name'],'pg_dump','-U','mango_audit','-d',s['dbname'],'-Fc','-f','/tmp/audit.dump'],check=True)
subprocess.run(['docker','exec',s['name'],'createdb','-U','mango_audit',restore],check=True)
subprocess.run(['docker','exec',s['name'],'pg_restore','-U','mango_audit','--exit-on-error','-d',restore,'/tmp/audit.dump'],check=True)
subprocess.run(['docker','exec',s['name'],'psql','-U','mango_audit','-d',restore,'-Atc','SELECT count(*) FROM flyway_schema_history; SELECT count(*) FROM users;'],check=True)
print('PASS: synthetic database dump restored into separate audit database')
