const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict'),path=require('node:path');
const listeners={},requests=[];
const context={access:'fixture',me:{id:'fixture'},location:{origin:'https://messenger.example'},Date,URL,Error,TypeError,
 window:{addEventListener:(name,handler)=>listeners[name]=handler},
 api:(url,body,method)=>{requests.push({url:'/v1'+url,body,method});return Promise.resolve();}};
vm.runInNewContext(fs.readFileSync(path.join(__dirname,'../backend/app/src/main/resources/web/error-report.js'),'utf8'),context);
const error=new TypeError('Private message must never be sent');
error.stack='TypeError\n at test (https://messenger.example/web/app.js:123:4)\n at external (https://external.example/user/file.js:1:1)';
listeners.error({error});
assert.equal(requests[0].url,'/v1/diagnostics/events');
assert.equal(requests[0].method,'POST');
assert.deepEqual(JSON.parse(JSON.stringify(requests[0].body)),{source:'web',event:{type:'TypeError',component:'web',frames:['/web/app.js:123:4']}});
context.access=null;listeners.error({error});assert.equal(requests.length,1);
console.log('Browser error endpoint, metadata filtering and login gate PASS');
