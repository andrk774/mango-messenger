'use strict';
const {test}=require('node:test');const assert=require('node:assert/strict');const vm=require('node:vm');const fs=require('node:fs');
const source=fs.readFileSync('backend/app/src/main/resources/web/federated-auth.js','utf8');
async function run(state,{attempted=false,manual=false,auto=true}={}) {
 const redirects=[];const storage=new Map(attempted?[['mango-auto-login-attempted','1']]:[]);
 const element=()=>({style:{},before(){},append(){}});
 const context={document:{createElement:element,getElementById:element,querySelectorAll:()=>[]},fetch:async()=>({ok:true,json:async()=>({autoLogin:auto,mango:true,localLogin:true})}),window:{mangoInitialSession:Promise.resolve(state)},location:{search:manual?'?manual':'',assign:u=>redirects.push(u)},URLSearchParams,sessionStorage:{getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v)}};
 await vm.runInNewContext(source,context);return redirects;
}
test('auto SSO once only after anonymous restore',async()=>assert.deepEqual(await run('anonymous'),['/v1/auth/oidc/mango/start']));
for(const [name,state,options] of [['session','authenticated',{}],['network error','error',{}],['prior attempt','anonymous',{attempted:true}],['manual fallback','anonymous',{manual:true}],['disabled','anonymous',{auto:false}]])test(name,async()=>assert.deepEqual(await run(state,options),[]));
