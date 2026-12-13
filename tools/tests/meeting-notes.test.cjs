'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const source=fs.readFileSync('backend/app/src/main/resources/web/app.js','utf8');
const code=source.slice(source.indexOf('function meetingNotes('),source.indexOf('function showMeetingNotes('));
const notes=vm.runInNewContext(code+';meetingNotes');
test('decisions and action items keep their source, never auto-create tasks',()=>{
 const first={id:'1',body:'Мы решили встретиться на вокзале'};
 const second={id:'2',body:'Нужно заказать билеты'};
 const result=notes([first,second,{body:'Agreed on Friday'},{body:'TODO: reserve seats'}]);
 assert.equal(result.decisions.length,2);
 assert.equal(result.tasks.length,2);
 assert.equal(result.decisions[0],first);
 assert.equal(result.tasks[0],second);
});
test('exclude encrypted, recovered, system and deleted messages',()=>{
 const input=[{encrypted:true},{historyOrigin:'legacy'},{type:'SYSTEM'},{deletedAt:'2026-12-12'}];
 const result=notes(input.map(m=>({...m,body:'Решили, нужно сделать'})));
 assert.equal(result.tasks.length+result.decisions.length+result.other.length,0);
});
