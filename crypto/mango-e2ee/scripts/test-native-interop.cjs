// NATIVE_MLS_CLI points to the compiled Rust transition_cli executable.
// On Windows, set NATIVE_MLS_WSL=Ubuntu and use the Linux path for NATIVE_MLS_CLI.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const {spawn}=require('node:child_process');
const {createInterface}=require('node:readline');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const assert=require('node:assert/strict');
const root=path.resolve(__dirname,'..');
let native,readline,pending=[];
function startNative() {
  const binary=process.env.NATIVE_MLS_CLI;if(!binary)throw Error('Set NATIVE_MLS_CLI');
  native=process.env.NATIVE_MLS_WSL ? spawn('wsl.exe',['-d',process.env.NATIVE_MLS_WSL,'--',binary],{windowsHide:true}) : spawn(binary,[],{windowsHide:true});
  readline=createInterface({input:native.stdout});
  readline.on('line',line=>{const next=pending.shift();if(next)next.resolve(JSON.parse(line));});
  native.on('error',error=>{pending.splice(0).forEach(p=>p.reject(error));});
  native.on('exit',code=>{pending.splice(0).forEach(p=>p.reject(Error('Native core exited: '+code)));});
}
function nativeCall(request) {return new Promise((resolve,reject)=>{pending.push({resolve,reject});native.stdin.write(JSON.stringify(request)+'\n');});}
const server=http.createServer(async(req,res)=>{
  if(req.url==='/'){res.setHeader('Content-Type','text/html');res.end('<!doctype html><title>Local MLS interoperability</title>');return;}
  try {const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error('path');res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));} catch {res.writeHead(404);res.end();}
});
(async()=>{
  startNative();await new Promise(r=>server.listen(0,'127.0.0.1',r));
  const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
  try {
    const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
    await page.evaluate(async()=>{const core=await import('/build/web/mango_e2ee.js');await core.default();window.transition=core.transition;});
    const wasmCall=req=>page.evaluate(req=>JSON.parse(window.transition(JSON.stringify(req))),req);
    function client(engine) {return {state:null,async call(command,args={}) {const result=await engine({state:this.state,command,args});assert.equal(result.ok,true,result.error);if(result.state)this.state=result.state;return result.output;}};}
    const a=client(nativeCall),b=client(wasmCall);
    const ai=await a.call('new_device',{account_id:'alice',device_id:'native-phone'});
    const bi=await b.call('new_device',{account_id:'bob',device_id:'web-browser'});
    await a.call('trust_device',{identity:bi.identity,confirmed_fingerprint:bi.fingerprint});
    await b.call('trust_device',{identity:ai.identity,confirmed_fingerprint:ai.fingerprint});
    await a.call('create',{group_id:'interop-chat'});
    const kp=await b.call('key_package');const change=await a.call('add',{group_id:'interop-chat',key_packages:[kp.key_package]});
    await a.call('commit_accepted',{group_id:'interop-chat'});await b.call('join',{group_id:'interop-chat',welcome:change.welcome});
    const fromNative=await a.call('send',{group_id:'interop-chat',plaintext:Buffer.from('Native → Web: приватно').toString('base64')});
    assert.equal(Buffer.from((await b.call('receive',{group_id:'interop-chat',ciphertext:fromNative.ciphertext})).plaintext,'base64').toString(),'Native → Web: приватно');
    // Restart the native process; the host's durable snapshot is the only input.
    native.stdin.end();await new Promise(r=>native.once('exit',r));startNative();
    const fromWeb=await b.call('send',{group_id:'interop-chat',plaintext:Buffer.from('Web → Native: после перезапуска').toString('base64')});
    assert.equal(Buffer.from((await a.call('receive',{group_id:'interop-chat',ciphertext:fromWeb.ciphertext})).plaintext,'base64').toString(),'Web → Native: после перезапуска');
    const bytes=Buffer.alloc(65_537);for(let i=0;i<bytes.length;i++)bytes[i]=i%251;
    const encrypted=await a.call('attachment_encrypt',{group_id:'interop-chat',attachment_id:'voice',plaintext:bytes.toString('base64')});
    const decrypted=await b.call('attachment_decrypt',{group_id:'interop-chat',attachment_id:'voice',...encrypted});
    assert.deepEqual(Buffer.from(decrypted.plaintext,'base64'),bytes);
    const history=JSON.stringify({version:1,account_id:'alice',records:[{id:'legacy-1',group_id:'interop-chat',content:'Private history'}]});
    const key=await a.call('recovery_key');const archive=await a.call('history_encrypt',{account_id:'alice',archive_id:'backup-1',key:key.key,plaintext:Buffer.from(history).toString('base64')});
    const recovered=await b.call('history_decrypt',{account_id:'alice',archive_id:'backup-1',key:key.key,...archive});
    assert.equal(recovered.read_only,true);assert.equal(Buffer.from(recovered.plaintext,'base64').toString(),history);
    const full=JSON.stringify({version:2,account_id:'alice',records:[{id:'m',group_id:'interop-chat',content:'Reading record'}],blobs:[{groupId:'interop-chat',id:'voice',ciphertext:encrypted.ciphertext}]});
    const sealed=await b.call('history_encrypt',{account_id:'alice',archive_id:'backup-2',key:key.key,plaintext:Buffer.from(full).toString('base64')});
    const unpacked=await a.call('history_decrypt',{account_id:'alice',archive_id:'backup-2',key:key.key,...sealed});
    assert.equal(Buffer.from(unpacked.plaintext,'base64').toString(),full);
    const blob=JSON.parse(Buffer.from(unpacked.plaintext,'base64').toString()).blobs[0];
    assert.deepEqual(Buffer.from((await a.call('attachment_decrypt',{group_id:'interop-chat',attachment_id:'voice',key:encrypted.key,nonce:encrypted.nonce,ciphertext:blob.ciphertext})).plaintext,'base64'),bytes);
    console.log(JSON.stringify({passed:5,checks:['Native MLS → browser WASM','Browser WASM → restarted native MLS process','Native-encrypted attachment decrypted in browser','Native-encrypted readonly recovery archive decrypted in browser','Browser v2 archive and embedded file restored by native core']},null,2));
  } finally {native.stdin.end();await browser.close();server.close();}
})().catch(error=>{console.error(error.message);native?.kill();server.close();process.exitCode=1;});
