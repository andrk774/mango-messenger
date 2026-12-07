"""Repeatable backend + Android + real-browser gate on disposable local infrastructure.

No production URLs, application secrets, or existing databases are used.
Run from any directory with Python 3.12, Java 21, Docker (WSL Ubuntu on Windows),
Android SDK and Playwright available. Reports contain no generated credentials.
"""
import argparse
import datetime
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
import urllib.request
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
FLAGS = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=ROOT / 'artifacts/reliability')
    parser.add_argument('--playwright', default='playwright')
    parser.add_argument('--java-home', default=os.environ.get('JAVA_HOME', 'C:/Program Files/Android/Android Studio/jbr'))
    parser.add_argument('--chrome', default='C:/Program Files/Google/Chrome/Application/chrome.exe')
    parser.add_argument('--browser-only', action='store_true', help='Debug the browser stage; does not certify unit tests')
    args = parser.parse_args()
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    out = args.output.resolve() / (stamp + '-' + uuid.uuid4().hex[:6])
    out.mkdir(parents=True)
    if os.name == 'nt':
        account = os.environ['USERDOMAIN'] + '\\' + os.environ['USERNAME']
        subprocess.run(['icacls', str(out), '/inheritance:r', '/grant:r',
                        account + ':(OI)(CI)F', '*S-1-5-18:(OI)(CI)F'], check=True, stdout=subprocess.DEVNULL)
    else:
        out.chmod(0o700)
    report = {'ok': False, 'startedAt': stamp, 'checks': [], 'scope': 'isolated backend, Android unit tests, real web UI; no physical phone or production deployment'}
    docker = ['wsl', '-d', 'Ubuntu', '--', 'docker'] if os.name == 'nt' else ['docker']
    suffix = uuid.uuid4().hex[:10]
    prefix = 'mango-reliability-' + suffix
    containers, processes = [], []
    password = secrets.token_urlsafe(32)
    database = 'mango_audit_reliability_' + suffix
    env = {k: v for k, v in os.environ.items() if not k.startswith(('MANGO_', 'SOCIAL_', 'CB_'))}
    env['JAVA_HOME'] = args.java_home
    env['PATH'] = str(Path(args.java_home) / 'bin') + os.pathsep + env['PATH']

    def run(command, label, cwd=None, timeout=1200, runenv=None):
        with (out / (label + '.log')).open('wb') as log:
            result = subprocess.run(command, cwd=cwd, env=runenv or env, stdout=log,
                                    stderr=subprocess.STDOUT, timeout=timeout, creationflags=FLAGS)
        if result.returncode:
            raise RuntimeError(label + ' failed; see local log')
        report['checks'].append({'name': label, 'ok': True})
        print('PASS ' + label, flush=True)

    def create(name, image, extra):
        # Unique names and Docker-assigned loopback ports prevent reusing a real service.
        run([*docker, 'run', '-d', '--name', name, '--label', 'mango.reliability=' + suffix,
             *extra, image], name, timeout=300)
        containers.append(name)

    def port(name, container_port):
        result = subprocess.check_output([*docker, 'port', name, str(container_port)], timeout=30).decode().strip()
        if not result.startswith('127.0.0.1:'):
            raise RuntimeError('Test service must bind only to loopback')
        return int(result.rsplit(':', 1)[1])

    def tests(directory):
        count = failures = skipped = 0
        for file in directory.rglob('TEST-*.xml'):
            if 'test-results' not in file.parts or file.stat().st_mtime < started:
                continue
            suite = ET.parse(file).getroot()
            count += int(suite.get('tests', 0))
            failures += int(suite.get('failures', 0)) + int(suite.get('errors', 0))
            skipped += int(suite.get('skipped', 0))
        if count == 0 or failures or skipped:
            raise RuntimeError('Test results missing, failed, or skipped')
        return {'tests': count, 'failures': failures, 'skipped': skipped}

    started = time.time()
    try:
        pg_env = out / 'postgres.private.env'
        pg_env.write_text('POSTGRES_USER=mango_audit\nPOSTGRES_DB=' + database + '\nPOSTGRES_PASSWORD=' + password + '\n')
        pg_env.chmod(0o600)
        pg_env_path = str(pg_env)
        if os.name == 'nt':
            pg_env_path = '/mnt/' + pg_env.drive[0].lower() + pg_env.as_posix()[2:]
        create(prefix + '-db', 'postgres:17.7-bookworm', ['--env-file', pg_env_path,
               '--memory', '512m', '-p', '127.0.0.1::5432'])
        if os.name == 'nt':
            # Keep the WSL distribution alive while Windows Java uses PostgreSQL.
            processes.append(subprocess.Popen([*docker, 'wait', prefix + '-db'],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=FLAGS))
        pgport = port(prefix + '-db', 5432)
        for _ in range(60):
            result = subprocess.run([*docker, 'exec', prefix + '-db', 'pg_isready', '-U', 'mango_audit'], capture_output=True)
            if result.returncode == 0:
                break
            time.sleep(.5)
        else:
            raise RuntimeError('Test database not ready')
        env.update(MANGO_AUDIT_TEST_DB_URL='jdbc:postgresql://127.0.0.1:' + str(pgport) + '/' + database,
                   MANGO_AUDIT_TEST_DB_PASSWORD=password,
                   MANGO_AUDIT_TEST_DB_RESET='dedicated-disposable-database')
        gradle = 'gradlew.bat' if os.name == 'nt' else './gradlew'
        if not args.browser_only:
            run([str(ROOT / 'backend' / gradle), 'test', ':app:installDist', '--rerun-tasks', '--console=plain'],
                'backend', ROOT / 'backend')
            report['backend'] = tests(ROOT / 'backend')
            run([str(ROOT / 'android' / gradle), ':core:sync:testDebugUnitTest', ':core:data:testDebugUnitTest',
                 ':core:network:testDebugUnitTest', ':core:common:test', '--rerun-tasks', '--console=plain'],
                'android-reliability', ROOT / 'android')
            report['android'] = tests(ROOT / 'android')
        else:
            report['scope'] = 'real web UI only on isolated infrastructure; unit stages not run'
        create(prefix + '-mail', 'axllent/mailpit:v1.27.10',
               ['--memory', '128m', '-e', 'MP_SMTP_DISABLE_RDNS=true', '-p', '127.0.0.1::1025', '-p', '127.0.0.1::8025'])
        import socket
        smtp_port = port(prefix + '-mail', 1025)
        for _ in range(60):
            try:
                with socket.create_connection(('127.0.0.1', smtp_port), timeout=2) as smtp:
                    if smtp.recv(1024).startswith(b'220'):
                        break
            except OSError:
                pass
            time.sleep(.5)
        else:
            raise RuntimeError('Local captured SMTP is not ready')
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            http_port = sock.getsockname()[1]
        appenv = {**env, 'MANGO_ENV': 'TEST', 'MANGO_HTTP_HOST': '127.0.0.1',
                  'MANGO_HTTP_PORT': str(http_port), 'MANGO_DB_URL': env['MANGO_AUDIT_TEST_DB_URL'],
                  'MANGO_DB_USER': 'mango_audit', 'MANGO_DB_PASSWORD': password,
                  'MANGO_JWT_SECRET': secrets.token_urlsafe(48), 'MANGO_MAIL_ENABLED': 'true',
                  'MANGO_SMTP_HOST': '127.0.0.1', 'MANGO_SMTP_PORT': str(smtp_port), 'MANGO_SMTP_SECURITY': 'NONE',
                  'MANGO_REDIS_ENABLED': 'false', 'MANGO_ARGON_MEMORY_KIB': '8192',
                  'MANGO_ARGON_ITERATIONS': '1', 'MANGO_STORAGE_DIR': str(out / 'attachments')}
        app_log = (out / 'server.private.log').open('wb')
        app = subprocess.Popen([str(Path(args.java_home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')),
                                '-cp', str(ROOT / 'backend/app/build/install/app/lib/*'),
                                'com.mango.backend.app.MainKt'], env=appenv, stdout=app_log,
                               stderr=subprocess.STDOUT, creationflags=FLAGS)
        processes.append(app)
        base = 'http://127.0.0.1:' + str(http_port)
        for _ in range(90):
            if app.poll() is not None:
                raise RuntimeError('Test server exited')
            try:
                urllib.request.urlopen(base + '/v1/health', timeout=1).close()
                break
            except Exception:
                time.sleep(.5)
        else:
            raise RuntimeError('Test server not ready')
        browserenv = {**env, 'MANGO_DEMO_BASE_URL': base, 'MANGO_TEST_OUTPUT': str(out / 'browser'),
                      'MANGO_TEST_MAIL_URL': 'http://127.0.0.1:' + str(port(prefix + '-mail', 8025)),
                      'CHROME_PATH': args.chrome}
        node = 'C:/Program Files/nodejs/node.exe' if os.name == 'nt' else 'node'
        run([node, str(ROOT / 'scripts/test-education-web.cjs'), args.playwright], 'real-browser', ROOT,
            timeout=360, runenv=browserenv)
        report['ok'] = True
    except Exception as exc:
        report['errorType'] = type(exc).__name__
        report['error'] = str(exc) if isinstance(exc, RuntimeError) else 'See local diagnostic logs'
    finally:
        for proc in reversed(processes):
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
        for name in reversed(containers):
            # Only containers created by this invocation are removed.
            subprocess.run([*docker, 'rm', '-f', '-v', name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        report['finishedAt'] = datetime.datetime.now(datetime.timezone.utc).isoformat()
        (out / 'result.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
        print(json.dumps({'ok': report['ok'], 'report': str(out / 'result.json')}), flush=True)
    return 0 if report['ok'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
