"""Build the six web resources for the installed Messenger profile.

Run with the directory of prior web assets and a separate output directory.
Read the organizer from its release commit and append the current checkout’s chat tools.
No application, network or database operations are performed.
"""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[3]
WEB = 'backend/app/src/main/resources/web'
REVISION = '74a2775c92b8c12a4840f46080c82a1d61abac72'
BLOCKS = {
    'media.js': '// Mango chat extras',
    'app.js': '// Mango chat toolkit',
    'style.css': '/* Mango chat extras */',
    'workspace.css': '/* Mango toolkit */',
}
PRIOR = {
    'media.js': 'e4dbf5e2dbbc538cc3b4f79a7df32c16209b6398ef4c993936d6a2a044fb956f',
    'style.css': 'aa583eff579ed543d6cdda431aeb4614405228e9e4c105b0a8eee34399709684',
    'app.js': '2df4c961c4aafbcd0500e784343d39a0cedbfa732a1c50830c41101be487f941',
    'workspace.js': 'c66a9d92fb0a18003dcfa0f62eb5c65747455811b787cb9fc326be972e804d6e',
    'chat-live.js': '19a6fb7b4d5f29c7bc0b9641d9f3032417b0c52992c65ca4061ec8146c35bca9',
    'workspace.css': '7f8bd11c97a61193e7676c2e212501206313fb0b2064ad00f970c515f49e1c3c',
}


def once(s, old, new):
    if not old or s.count(old) != 1:
        raise ValueError(f'Unexpected patch anchor {old[:70]!r}')
    return s.replace(old, new)


def section(s, start, end):
    i = s.index(start)
    return s[i:s.index(end, i + len(start))]


def app(old, src):
    result = once(old, section(old, 'async function loadChats()', 'function renderChats()'),
                  section(src, 'let chatListRequest=', 'function renderChats()'))
    # Keep topic-specific drafts, sync, automatic subtitles and the installed composer.
    switch = section(result, 'window.mangoAutomatic?.stop();resetMedia();replyDraft=null;', 'await loadMessages(true);}')
    result = once(result, section(result, 'async function openChat(c)', 'async function loadMessages('),
                  section(src, 'async function openChat(c)', ' resetMedia();replyDraft=null;') +
                  ' ' + switch + section(src, ' await loadInitialHistory();\n}', 'async function loadMessages('))
    result = once(result, "screen==='chats'&&!chatSecurity.hidden()&&\n",
                  "screen==='chats'&&!chatSecurity.hidden()&&\n"
                  "     $('messages').getClientRects().length&&!document.querySelector('dialog[open]')&&\n")
    result = once(result, "toast('Черновики этой вкладки очищены')",
                  "renderChats();toast('Черновики этой вкладки очищены')")
    result = once(result, "textContent='';await loadMessages(true);return;",
                  "textContent='';renderChats();await loadMessages(true);return;")
    result = once(result, "$('message-text').value='';$('pending-hint').textContent='';return;",
                  "$('message-text').value='';$('pending-hint').textContent='';renderChats();return;")
    return once(result, ' title.maxLength=200;', ' title.maxLength=128;')


def live(old, src):
    result = once(old, section(old, '// Search uses', 'const originalChatMembers='),
                  section(src, '// Search reads', 'const originalChatMembers='))
    return once(result, 'function clearUnavailableChat(){',
                section(src, 'function clearUnavailableChat(){', ' resetMedia();replyDraft=null;'))


def workspace(old, src):
    result = once(old, 'chats.slice(0,12)', 'chats.filter(c=>!c.isArchived).slice(0,12)')
    # Retain the installed avatar/profile renderer. Extend the existing single folder
    # selector rather than starting a second organizer or disrupting group topics.
    result = once(result, section(result, ' const paths={later:', ' function icon(kind)'),
                  section(src, ' const paths={', ' function icon(kind)'))
    result = once(result, section(result, ' async function toggleFavourite()', ' const heading=document.'),
                  section(src, ' async function savePreference(', ' // Folder rules belong'))
    result = once(result, section(result, ' const listButton=btn(', ' function refreshHeader()'),
                  section(src, ' const showChatList=', ' function refreshHeader()'))
    result = once(result, section(result, ' function included(c)', ' const topicBar='),
                  section(src, ' function inFolder(c,f)', ' function resetOrganization()'))
    result = once(result, section(result, ' function editFolder(folder)', ' async function switchTopic('),
                  section(src, ' function syncFolders(', " window.addEventListener('focus'") +
                  section(src, ' function editFolder(folder,initialChat)', " drawFolders('');\n const heading="))
    result = once(result, section(result, ' renderChats=function(){loadFavourites()', '  updateProfile();'),
                  section(src, ' renderChats=function(){\n  loadFavourites();', "  const account=$('account');iconButton"))
    result = once(result, section(result, " $('chat-filter').oninput=renderChats;", ' const oldOpen=openChat;'),
                  section(src, " const findChat=$('chat-filter');", ' const oldOpen=openChat;'))
    result = once(result, 'favourites.clear();resetOrganization();return oldLogout();',
                  "favourites.clear();resetOrganization();$('chat-filter').value='';filterBar.scrollLeft=0;return oldLogout();")
    result = once(result, section(result, ' function hasDraft(c){', ' function matches(c,key,query)'),
                  """ function hasDraft(c){
  const editing=c.id===selected?.id?draftKey(c.id,activeTopic):null;
  if(editing&&$('message-text').value.trim())return true;
  for(const [key,text] of drafts){
   if(key!==editing&&(key===c.id||key.startsWith(c.id+'/'))&&text?.trim())return true;
  }
  return false;
 }
""")
    # The installed overflow menu lives in a separate closure from the chat list.
    result = once(result, ' function organizationButton(chat){',
                  ' window.mangoOrganizeSelected=()=>selected&&organizeChat(selected);\n function organizationButton(chat){')
    result = once(result, "  forward('Участники',",
                  "  if(selected)box.append(btn('Папки, закрепление и архив',()=>{toggleMenu(false);window.mangoOrganizeSelected();}));\n"
                  "  forward('Участники',")
    # Keep the saved-message preview helper result(m), replace only the prior search.
    result = once(result, section(result, ' function kind(m,filter){', ' function exportChat(){'),
                  " $('chat-search').addEventListener('click',()=>shut());\n")
    result = once(result, section(result, ' const oldRender=renderChats;\n renderChats=function(){\n  oldRender();\n  const groups=', ' const key=()=> \'mango.saved.'),
                  '')  # The new renderer already adds the group icon.
    return result


def styles(old, src):
    additions = src[src.index('/* Chat organization.'):].rstrip()
    # Keep the production palette, including the system's dark theme.
    return old.rstrip() + '\n\n' + additions + """
#chats-screen .chat-filters .org-filters{background:var(--mx-paper);box-shadow:-7px 0 10px var(--mx-paper)}
#chats-screen .chat-filters button:not([aria-pressed=true]):not(:hover),
#chats-screen .chat-sidebar>.organizer select,
#chat-list .chat-item:not(.selected) .chat-item-bottom .preview:not(.org-draft),
#chat-list .chat-item:not(.selected) time{color:var(--mx-muted)}
#chats-screen .chat-filters button:is(:hover,[aria-pressed=true]),
#chats-screen .chat-sidebar>.organizer button{color:var(--mx-action)}
#chats-screen .chat-sidebar>.organizer{background:var(--mx-paper);color:var(--mx-muted)}
#chats-screen .chat-sidebar>.organizer button:hover,#chats-screen .chat-filters .org-filters:hover,
#chat-list .chat-row:has(.org-pin) .chat-item:not(.selected,:hover){background:var(--mx-soft)}
#chats-screen #chat-list .chat-item-top>svg{flex:none;width:16px;height:16px}
#chats-screen .chat-filters button{flex:none}
@media(prefers-color-scheme:dark){
 #chat-list .chat-item:not(.selected) .org-draft{color:#ffb794}
 #chat-list .chat-row:has(.org-pin)+.chat-row:not(:has(.org-pin)){border-color:var(--mx-line)}
 #chat-list .chat-item:not(.selected) .org-pin{color:var(--mx-action)}
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('prior', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    assets = {}
    manifest = {}
    for name, transform in [('app.js', app), ('workspace.js', workspace),
                            ('chat-live.js', live), ('workspace.css', styles),
                            ('media.js', None), ('style.css', None)]:
        raw = (args.prior / name).read_bytes()
        if sha256(raw).hexdigest() != PRIOR[name]:
            raise ValueError(f'{name} differs from reviewed profile')
        src = subprocess.check_output(['git', 'show', f'{REVISION}:{WEB}/{name}'], cwd=ROOT).decode()
        result = transform(raw.decode(), src) if transform else raw.decode()
        if name in BLOCKS:
            marker = BLOCKS[name]
            current = (ROOT / WEB / name).read_text()
            if current.count(marker) != 1 or marker in result:
                raise ValueError(f'Unexpected tools block in {name}')
            if name == 'app.js':
                result = once(result, 'function resetHistoryPage(){historyPage=',
                              'function resetHistoryPage(){clearTimeout(historyPage.expiryTimer);historyPage=')
                timing = section(current, '// The server owns deletion.', " const list=$('messages'),nearBottom=")
                result = once(result, 'function renderMessages(scroll){\n', timing)
                anchor = '  const text=m.deletedAt?'
                expiry = section(current, '  if(m.expiresAt&&!m.deletedAt)', anchor)
                result = once(result, anchor, expiry + anchor)
            result = result.rstrip() + '\n\n' + current[current.index(marker):]
        data = result.encode()
        assets[name] = data
        manifest['web/' + name] = [PRIOR[name], sha256(data).hexdigest()]
    web = args.output / 'web'
    web.mkdir(exist_ok=False, parents=True)
    for name, data in assets.items():
        (web / name).write_bytes(data)
    with (args.output / 'manifest.json').open('x') as fp:
        json.dump(manifest, fp, indent=2)
        fp.write('\n')


if __name__ == '__main__':
    main()
