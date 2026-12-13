const {test}=require('node:test');
const assert=require('node:assert/strict');
const source=require('node:fs').readFileSync('backend/app/src/main/resources/admin/app.js','utf8');
const checks=require('node:vm').runInNewContext(source.slice(source.indexOf('async function setupChecks'),source.indexOf('function setupGuide'))+';setupChecks');
test('standalone checks use one read per endpoint and preserve partial results',async()=>{
 const calls=[];
 const rows=await checks(false,async path=>{
  calls.push(path);
  if(path==='/admin/settings')throw Error('not available');
  return {localLogin:true,mode:'off',meeting_notes:false};
 });
 assert.equal(calls.length,3);
 assert.match(rows[0].text,/Локальный вход включён/);
 assert.match(rows[2].text,/Не удалось/);
 assert.match(rows[3].text,/итоги выключены/);
});
test('Mango checks distinguish identity and model',async()=>{
 const rows=await checks(true,async()=>({mango:false,mode:'gateway',model:'a',key_set:true}));
 assert.match(rows[0].text,/Проверьте/);
 assert.match(rows[3].text,/Mango AI/);
});
