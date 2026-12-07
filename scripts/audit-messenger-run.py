import json,pathlib,subprocess,sys
state=json.loads(pathlib.Path('/opt/mango/staging/audit-messenger-20261201.json').read_text())
assert state['name'].startswith('audit-messenger-20261201-')
assert state['dbname'].startswith('mango_audit_')
root='/opt/mango/staging/audit-messenger-bundle'
if sys.argv[1:] == ['--migrate-only']:
 args=['docker','run','--rm','--name','audit-messenger-migrate-20261201','--memory','512m','--cpus','1',
 '--network','container:'+state['name'],'-v',root+':/audit:ro','-w','/tmp',
 '-e','MANGO_ENV=TEST','-e','MANGO_DB_URL=jdbc:postgresql://127.0.0.1:5432/'+state['dbname'],
 '-e','MANGO_DB_USER=mango_audit','-e','MANGO_DB_PASSWORD='+state['password'],
 '-e','MANGO_JWT_SECRET=isolated-audit-only-secret-not-for-deployment',
 'eclipse-temurin:21-jre','java','-Xmx350m','-cp','/audit/classes:/audit/lib/*',
 'com.mango.backend.app.MainKt','--migrate-only']
 sys.exit(subprocess.run(args).returncode)
args=['docker','run','--rm','--name','audit-messenger-jvm-20261201','--memory','1536m','--cpus','2',
'--network','container:'+state['name'],'-v',root+':/audit:ro','-w','/tmp',
'-e','MANGO_AUDIT_TEST_DB_URL=jdbc:postgresql://127.0.0.1:5432/'+state['dbname'],
'-e','MANGO_AUDIT_TEST_DB_PASSWORD='+state['password'],
'-e','MANGO_AUDIT_TEST_DB_RESET=dedicated-disposable-database',
'eclipse-temurin:21-jre','java','-Xmx1100m','-cp','/audit/classes:/audit/lib/*','AuditJUnitRunner']+sys.argv[1:]
sys.exit(subprocess.run(args).returncode)
