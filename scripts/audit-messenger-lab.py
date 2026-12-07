"""Disposable loopback-only test PostgreSQL. No production configuration is read."""
import json, pathlib, secrets, subprocess, sys, time
state = pathlib.Path('/opt/mango/staging/audit-messenger-20261201.json')
if '--status' in sys.argv:
    data=json.loads(state.read_text()); assert data['name'].startswith('audit-messenger-20261201-')
    subprocess.run(['docker','exec',data['name'],'psql','-U','mango_audit','-d',data['dbname'],'-Atc',"SELECT state,coalesce(wait_event_type,''),coalesce(wait_event,''),count(*) FROM pg_stat_activity WHERE datname=current_database() GROUP BY 1,2,3; SELECT coalesce(max(installed_rank),0) FROM flyway_schema_history;"],check=True)
    sys.exit(0)
if '--stop' in sys.argv:
    data=json.loads(state.read_text()); assert data['name'].startswith('audit-messenger-20261201-')
    subprocess.run(['docker','rm','-f',data['name']],check=True,stdout=subprocess.DEVNULL)
    state.unlink(); print('Disposable Messenger test database removed'); sys.exit(0)
assert not state.exists(), 'Existing test state must be handled explicitly'
suffix=secrets.token_hex(4);name='audit-messenger-20261201-'+suffix;password=secrets.token_urlsafe(32);dbname='mango_audit_'+suffix
subprocess.run(['docker','run','-d','--name',name,'--memory','384m','--cpus','1','-p','127.0.0.1::5432',
 '-e','POSTGRES_USER=mango_audit','-e','POSTGRES_DB='+dbname,'-e','POSTGRES_PASSWORD='+password,'postgres:17-alpine'],check=True,stdout=subprocess.DEVNULL)
info=json.loads(subprocess.check_output(['docker','inspect',name]))[0];port=info['NetworkSettings']['Ports']['5432/tcp'][0]['HostPort']
state.touch(mode=0o600);state.write_text(json.dumps(dict(name=name,port=port,password=password,dbname=dbname)))
for _ in range(30):
 if subprocess.run(['docker','exec',name,'pg_isready','-U','mango_audit'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode==0: break
 time.sleep(1)
else: raise RuntimeError('Test database did not start; state file retained for cleanup')
print('Disposable PostgreSQL ready; loopback port '+port+'; credentials in protected state file')
