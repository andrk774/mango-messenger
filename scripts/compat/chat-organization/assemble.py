"""Build only the messaging module for the reviewed installation with topics and message expiry."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent
PACKAGE = 'com/mango/backend/messaging'
INSTALLED = '635ce9a86b2c5380e52953f8153c3d996fbcbe93d5328c442226be9be43062b1'
SOURCES = {
    'ConversationService': '6655bc1ed14e7b148444fdd819832748ce459aa2c3808c1af74df89bae0df911',
    'MessagingRepository': 'e5a39b0733fe80f1ebe46ceb1c634a80d216b5add464cb1cb9d19e2b93817ad8',
    'MessagingRoutes': 'ced381f5e4fd48042945bd5dc1d303d77f2024b712c5273033a23c503f69c6d5',
    'MessagingDto': 'b0e51c6c00a5c1de6e2d4631bf7549dcf80a672fef18b4fd473e405eb9329cc2',
    'ChatCursor': '5be472b8639f91673088f32050bda831d97d65aa2e4e7f65b3beadbec0d519d0',
}
DTOS = {'ConversationDto', 'ConversationsResponse', 'ChatOrganizationRequest'}
CLASSES = DTOS | {'ChatCursor', 'ConversationService', 'MessagingRepository', 'MessagingRoutesKt'}
MODULES = {'common', 'auth', 'sync', 'realtime', 'messaging', 'storage', 'app', 'tasks', 'notifications'}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def project(backend, directory, module):
    directory.mkdir(parents=True)
    shutil.copyfile(backend / 'build.gradle.kts', directory / 'build.gradle.kts')
    (directory / 'gradle').mkdir()
    shutil.copyfile(backend / 'gradle/libs.versions.toml', directory / 'gradle/libs.versions.toml')
    settings = (backend / 'settings.gradle.kts').read_text().split('include(":common")')[0]
    (directory / 'settings.gradle.kts').write_text(settings + f'include(":{module}")\n')


def prepare(backend, work, prior):
    project(backend, work / 'compiler', 'messaging')
    module = work / 'compiler/messaging'
    dest = module / 'src/main/kotlin' / PACKAGE
    dest.mkdir(parents=True)
    libs = work / 'lib'
    libs.mkdir()
    for name in MODULES:
        shutil.copyfile(prior / f'{name}.jar', libs / f'{name}.jar')
    for path in (backend / 'app/build/install/app/lib').glob('*.jar'):
        if path.stem not in MODULES:
            shutil.copyfile(path, libs / path.name)
    require(any(libs.glob('ktor-server-core*.jar')), 'Resolve backend dependencies first')
    (module / 'build.gradle.kts').write_text(
        'plugins { alias(libs.plugins.kotlin.serialization) }\n'
        'dependencies { compileOnly(fileTree("../../lib") { include("*.jar"); exclude("app.jar") }) }\n')
    for name, expected in SOURCES.items():
        path = backend / 'messaging/src/main/kotlin' / PACKAGE / f'{name}.kt'
        require(digest(path) == expected, f'Unexpected source {name}. Use the reviewed 74a2775 checkout.')
        source = path.read_text()
        if name == 'MessagingDto':
            # MessageDto and SendMessageRequest come from the installed binary, including extra fields.
            original = source
            source = source.split('// ─')[0]
            for dto in sorted(DTOS):
                start = original.index(f'@Serializable\ndata class {dto}(')
                source += original[start:original.index('\n\n', start)] + '\n\n'
        (dest / path.name).write_text(source)
    subprocess.run(['patch', '-p1', '--batch', '--fuzz=0', '-i', str(HERE / 'installed.patch')],
                   cwd=dest, check=True)


def unpack(path):
    with ZipFile(path) as jar:
        names = jar.namelist()
        require(len(set(names)) == len(names) and jar.testzip() is None, f'Invalid JAR {path}')
        return {n: jar.read(n) for n in names if not n.endswith('/')}


def package(work, prior):
    before = unpack(prior / 'messaging.jar')
    jar = work / 'compiler/messaging/build/libs/messaging.jar'
    edits = {k: v for k, v in unpack(jar).items() if k.endswith('.class')}
    # This data class shares a source file with MessagingRepository but has no changes.
    edits.pop(f'{PACKAGE}/MembershipRecord.class', None)
    for key in edits:
        name = key.removeprefix(PACKAGE + '/').removesuffix('.class').split('$')[0]
        require(key.startswith(PACKAGE + '/') and name in CLASSES, f'Unexpected compiled class {key}')
    for name in CLASSES:
        require(f'{PACKAGE}/{name}.class' in edits, f'Missing {name}')
    # The precompiled CloudBox integration still invokes the no-cursor overload.
    api = subprocess.check_output(['javap', '-s', '-classpath', str(jar),
                                   'com.mango.backend.messaging.ConversationService'], text=True)
    require('descriptor: (Ljava/util/UUID;ILkotlin/coroutines/Continuation;)Ljava/lang/Object;' in api,
            'Missing legacy list signature for CloudBox')
    # Only selected class families may change. Preserve other entries, including MessageService.
    output = work / 'dist/messaging.jar'
    output.parent.mkdir()
    with ZipFile(output, 'x', compression=ZIP_DEFLATED) as jar:
        for key, payload in sorted({**before, **edits}.items()):
            jar.writestr(ZipInfo(key), payload, compress_type=ZIP_DEFLATED)
    require(unpack(output) == {**before, **edits}, 'Unexpected entry change')
    for name in MODULES:
        require(digest(work / 'lib' / f'{name}.jar') == digest(prior / f'{name}.jar'), 'Inputs changed')
    shutil.copyfile(output, work / 'lib/messaging.jar')
    print(digest(output), ' messaging.jar')


def tests(backend, work):
    project(backend, work / 'checks', 'app')
    app = work / 'checks/app'
    target = app / 'src/test/kotlin/com/mango/backend/app'
    target.mkdir(parents=True)
    cfg = (backend / 'app/build.gradle.kts').read_text()
    deps = cfg[cfg.index('    testImplementation(libs.ktor.server.test.host)'):]
    (app / 'build.gradle.kts').write_text(
        'plugins { alias(libs.plugins.kotlin.serialization) }\ndependencies {\n'
        '    testImplementation(libs.kotlinx.serialization.json)\n'
        '    testImplementation(fileTree("../../lib") { include("*.jar") })\n' +
        deps[:deps.index('\n}')] + '\n}\n')
    source = backend / 'app/src/test/kotlin/com/mango/backend/app'
    for name in ['IntegrationTestBase', 'AuditTestDatabase', 'ChatFavouritesIntegrationTest',
                 'ChatOrganizationIntegrationTest', 'MessagingIntegrationTest', 'GroupsIntegrationTest']:
        shutil.copyfile(source / f'{name}.kt', target / f'{name}.kt')
    shutil.copyfile(HERE.parent / 'return-later/LiveProfileTest.kt', target / 'LiveProfileTest.kt')
    migration = 'db/migration/V045__chat_organization.sql'
    file = app / 'src/test/resources' / migration
    file.parent.mkdir(parents=True)
    shutil.copyfile(backend / 'app/src/main/resources' / migration, file)


if __name__ == '__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['prepare', 'assemble'])
    parser.add_argument('--backend', type=Path, required=True)
    parser.add_argument('--prior', type=Path, required=True)
    parser.add_argument('--work', type=Path, required=True)
    args = parser.parse_args()
    work = args.work.resolve()
    prior = args.prior.resolve()
    backend = args.backend.resolve()
    require(digest(prior / 'messaging.jar') == INSTALLED, 'Unreviewed messaging.jar')
    require(not work.is_relative_to(prior) and not prior.is_relative_to(work), 'Use a separate directory')
    if args.action == 'prepare':
        require(not work.exists(), 'Use a new working directory')
        prepare(backend, work, prior)
    else:
        package(work, prior)
        tests(backend, work)
