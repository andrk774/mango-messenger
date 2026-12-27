"""Build the return-later update on the installed Messenger profile without discarding its additions."""
from hashlib import sha256
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile
import argparse
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
BACKEND = HERE.parents[2] / 'backend'
SRC = BACKEND / 'messaging/src/main/kotlin/com/mango/backend/messaging'
RES = BACKEND / 'app/src/main/resources'
WORK = BACKEND / 'app/build/return-later-compat'
LIB = BACKEND / 'app/build/install/app/lib'
PACKAGE = 'com/mango/backend/messaging/'
MIGRATION = 'db/migration/V044__chat_return_later.sql'
EXPECTED = {
    'app.jar': '18b530772c245c8fe52b3bec253a3b9583809c89600c21b309999f89472e0b32',
    'messaging.jar': 'ea174bfda1b9bfa660d7f1a8b9a4af695703467eccff052fcd7993faf6608d02',
}


def check(condition, message):
    if not condition:
        raise ValueError(message)


def verify(prior):
    for name, digest in EXPECTED.items():
        check(sha256((prior / name).read_bytes()).hexdigest() == digest,
              f'Unexpected {name}. Review this deployment independently.')


def text(path):
    return path.read_text(encoding='utf-8-sig')


def between(source, start, end):
    check(source.count(start) == 1, start)
    return source[source.index(start):source.index(end, source.index(start))]


def once(source, old, new):
    check(source.count(old) == 1, old)
    return source.replace(old, new)


def prepare(prior):
    """Compile narrowly against the actual extra methods in the installed messaging module."""
    project = WORK / 'compiler'
    package = project / 'messaging/src/main/kotlin' / PACKAGE
    package.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(BACKEND / 'build.gradle.kts', project / 'build.gradle.kts')
    (project / 'gradle').mkdir(exist_ok=True)
    shutil.copyfile(BACKEND / 'gradle/libs.versions.toml', project / 'gradle/libs.versions.toml')
    settings = text(BACKEND / 'settings.gradle.kts').split('include(":common")')[0]
    (project / 'settings.gradle.kts').write_text(settings + 'include(":messaging")\n', encoding='utf-8')
    (project / 'messaging/build.gradle.kts').write_text(
        'plugins { alias(libs.plugins.kotlin.serialization) }\n'
        'dependencies { compileOnly(files("../prior.jar")); compileOnly(fileTree("../../../install/app/lib") {'
        ' include("*.jar"); exclude("messaging.jar", "app.jar") }) }\n', encoding='utf-8')
    shutil.copyfile(prior / 'messaging.jar', project / 'prior.jar')
    shutil.copyfile(SRC / 'ConversationService.kt', package / 'ConversationService.kt')
    dto = text(SRC / 'MessagingDto.kt')
    prefix = dto.split('// ─')[0]
    request = between(dto, '@Serializable\ndata class ReturnLaterRequest(', '\n\n')
    conversation = between(dto, '@Serializable\ndata class ConversationDto(', '\n\n')
    (package / 'MessagingDto.kt').write_text(prefix + request + '\n\n' + conversation + '\n', encoding='utf-8')
    shutil.copyfile(HERE / 'ReminderRoute.kt', package / 'ReminderRoute.kt')


def extend_web(prior):
    """Use production as the base: its topic, draft, profile, effects and saved-reply tools are independent."""
    original = prior['web/workspace.js'].decode('utf-8')
    client = text(RES / 'web/workspace.js')
    css = text(RES / 'web/workspace.css')
    clock = between(client, 'later:', "chat:'M21 11a8")
    reminder = between(client, ' // This is a sibling of the chat button.', " const filterBar=node(")
    row = between(client, "   const row=node('div',undefined,'chat-row');", '\n  if(!visible.length)')
    result = once(original, 'const paths={chat:', 'const paths={' + clock + 'chat:')
    result = once(result, " const filterBar=node(", reminder + " const filterBar=node(")
    result = once(result, "['unread','Непрочитанные'],", "['unread','Непрочитанные'],['later','Вернуться'],")
    result = once(result, "&&(filter!=='unread'||c.unreadCount>0)",
                  "&&(filter!=='unread'||c.unreadCount>0)&&(filter!=='later'||c.returnLater)")
    result = once(result, 'content);list.append(b);}', 'content);\n' + row)
    result = once(result, "filter==='unread'?'Всё прочитано':",
                  "filter==='unread'?'Всё прочитано':filter==='later'?'Напоминаний пока нет':")
    result = once(result, "filter==='favourites'?'Откройте чат",
                  "filter==='later'?'Нажмите на часы рядом с чатом. Отметку увидите только вы. Статус прочтения сохранится.':"
                  "filter==='favourites'?'Откройте чат")
    style = css[css.index('.chat-row{position:relative}'):]
    style = once(style, '#chat-list .chat-row>.chat-item', '#chats-screen #chat-list .chat-row>.chat-item')
    style += '.chat-row>.selected+.chat-reminder[aria-pressed=false]{color:white}\n'
    return {
        'web/workspace.js': result.encode('utf8'),
        'web/workspace.css': prior['web/workspace.css'] + b'\n' + style.encode('utf8'),
        MIGRATION: (RES / MIGRATION).read_bytes(),
    }


def unpack(path):
    with ZipFile(path) as archive:
        names = archive.namelist()
        check(len(set(names)) == len(names) and archive.testzip() is None, f'Bad ZIP: {path.name}')
        return {n: archive.read(n) for n in names if not n.endswith('/')}


def build_jar(prior, dest, edits):
    """Verify every entry of the packaged JAR, not just the new endpoint."""
    with ZipFile(prior) as original, ZipFile(dest, 'x', compression=ZIP_DEFLATED) as result:
        for item in original.infolist():
            result.writestr(item, edits[item.filename] if item.filename in edits else original.read(item))
        for name in sorted(edits.keys() - set(original.namelist())):
            result.writestr(name, edits[name])
    old = unpack(prior)
    packaged = unpack(dest)
    check(packaged == {**old, **edits}, f'Unexpected diff: {dest}')
    print(f'{dest.name}: {sum(old.get(k) != v for k, v in packaged.items())} changed or added, no entries removed')


def assemble(prior, output, asm, java):
    check(asm and asm.is_file(), 'Pass --asm with the ASM 9.9 core JAR')
    check(sha256(asm.read_bytes()).hexdigest() == '03d99a74ad1ee5c71334ef67437f4ef4fe3488caa7c96d8645abc73c8e2017d4', 'Unexpected ASM binary')
    check(not output.exists(), 'Use a fresh output directory')
    check(output.resolve() != prior, 'Do not overwrite production inputs')
    patched = WORK / 'adapted'
    subprocess.run([java, '--class-path', str(asm), str(HERE / 'ExtendRoutes.java'),
                    str(prior / 'messaging.jar'), str(patched)], check=True)
    compiled = unpack(WORK / 'compiler/messaging/build/libs/messaging.jar')
    edits = {name: value for name, value in compiled.items() if name.endswith('.class')}
    for name in edits:
        check(name.startswith(PACKAGE) and name[len(PACKAGE):].split('$')[0].split('.')[0] in
              {'ConversationDto', 'ConversationService', 'ReturnLaterRequest', 'ReminderRouteKt'}, name)
    for simple in ['ConversationService', 'ConversationDto', 'ReturnLaterRequest', 'ReminderRouteKt']:
        check(PACKAGE + simple + '.class' in edits, simple)
    for simple in ['MessagingRepository', 'MessagingRoutesKt']:
        name = PACKAGE + simple + '.class'
        edits[name] = (patched / name).read_bytes()
    web = extend_web(unpack(prior / 'app.jar'))
    output.mkdir(parents=True)
    build_jar(prior / 'app.jar', output / 'app.jar', web)
    build_jar(prior / 'messaging.jar', output / 'messaging.jar', edits)
    checksums = ''.join(sha256((output / n).read_bytes()).hexdigest() + '  ' + n + '\n' for n in EXPECTED)
    (output / 'SHA256SUMS').write_text(checksums, encoding='ascii')
    print(checksums)


def prepare_tests(output):
    """Ensure the test JVM loads both assembled JARs, not IDE output or the pristine main branch."""
    project = WORK / 'checks'
    app = project / 'app'
    target = app / 'src/test/kotlin/com/mango/backend/app'
    target.mkdir(parents=True, exist_ok=True)
    (project / 'gradle').mkdir(exist_ok=True)
    shutil.copyfile(BACKEND / 'build.gradle.kts', project / 'build.gradle.kts')
    shutil.copyfile(BACKEND / 'gradle/libs.versions.toml', project / 'gradle/libs.versions.toml')
    settings = text(BACKEND / 'settings.gradle.kts').split('include(":common")')[0]
    (project / 'settings.gradle.kts').write_text(settings + 'include(":app")\n', encoding='utf-8')
    config = text(BACKEND / 'app/build.gradle.kts')
    deps = between(config, '    testImplementation(libs.ktor.server.test.host)', '\n}')
    script = '''plugins { alias(libs.plugins.kotlin.serialization) }
dependencies {
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(fileTree("../tested") { include("*.jar") })
    testImplementation(fileTree("../../../install/app/lib") { include("*.jar"); exclude("messaging.jar", "app.jar") })
''' + deps + '\n}\n'
    (app / 'build.gradle.kts').write_text(script, encoding='utf-8')
    (project / 'tested').mkdir(exist_ok=True)
    for jar in EXPECTED:
        shutil.copyfile(output / jar, project / 'tested' / jar)
    for source in ['IntegrationTestBase.kt', 'AuditTestDatabase.kt', 'ChatFavouritesIntegrationTest.kt',
                   'MessagingIntegrationTest.kt']:
        shutil.copyfile(BACKEND / 'app/src/test/kotlin/com/mango/backend/app' / source, target / source)
    shutil.copyfile(HERE / 'LiveProfileTest.kt', target / 'LiveProfileTest.kt')
    for entry, data in unpack(output / 'app.jar').items():
        if entry.startswith(('web/', 'admin/')):
            path = (WORK / 'resources' / entry).resolve()
            check(path.is_relative_to((WORK / 'resources').resolve()), entry)
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)



def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['prepare', 'assemble'])
    parser.add_argument('--prior', type=Path, required=True)
    parser.add_argument('--output', type=Path, default=WORK / 'dist')
    parser.add_argument('--asm', type=Path)
    parser.add_argument('--java', default='java')
    args = parser.parse_args()
    prior = args.prior.resolve()
    verify(prior)
    if args.action == 'prepare':
        prepare(prior)
    else:
        assemble(prior, args.output.resolve(), args.asm, args.java)
        prepare_tests(args.output.resolve())


if __name__ == '__main__':
    main()
