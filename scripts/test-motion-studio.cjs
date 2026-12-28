// No account, cookies or network. Exercise the same assets as the Android sheet.
const fs=require('node:fs'),assert=require('node:assert/strict'),{chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const html=fs.readFileSync(process.argv[2]||require('path').resolve(__dirname,'../android/app/src/main/assets/mango-live.html'),'utf8');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH||undefined});
 try{
  const page=await browser.newPage({viewport:{width:320,height:759}});
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  const requests=[];
  await page.route('**/*',r=>{requests.push('network');return r.abort()});
  await page.route('https://fixture.test/',r=>r.fulfill({body:html,contentType:'text/html'}));await page.goto('https://fixture.test/');
  await page.evaluate(()=>{
    window.MangoBridge={send(name,b64){window.out={name,b64}},setLoop(mode){window.selectedMode=mode}};
    window.beginLive('save',false);
  });
  const results=await page.evaluate(async()=>{
    const api=window.MangoLive;
    const v={v:'5.7.4',fr:24,ip:0,op:24,w:128,h:128,assets:[],layers:[{ddd:0,ind:1,ty:4,nm:'Orb',sr:1,
      ks:{o:{a:0,k:100},r:{a:0,k:0},p:{a:1,k:[{t:0,s:[30,64,0],e:[95,64,0],i:{x:.65,y:1},o:{x:.35,y:0}},{t:24,s:[95,64,0]}]},
          a:{a:0,k:[0,0,0]},s:{a:0,k:[100,100,100]}},
      ao:0,shapes:[{ty:'el',p:{a:0,k:[0,0]},s:{a:0,k:[40,40]},d:1},{ty:'fl',c:{a:0,k:[1,.2,.1,1]},o:{a:0,k:100},r:1}],
      ip:0,op:24,st:0,bm:0}]};
    const json=x=>new File([JSON.stringify(x)],'shape.json',{type:'application/json'});
    const frames=async f=>{
      const buf=await f.arrayBuffer();
      const d=new ImageDecoder({type:'image/gif',data:buf});await d.tracks.ready;
      const n=d.tracks.selectedTrack.frameCount;
      const c=document.createElement('canvas');c.width=c.height=256;
      const hashes=[];
      for(const frameIndex of [0,Math.floor(n/2),n-1]){
        const {image}=await d.decode({frameIndex});const ctx=c.getContext('2d');ctx.clearRect(0,0,256,256);ctx.drawImage(image,0,0);image.close();hashes.push(c.toDataURL());
      }
      d.close();return [n,new Set(hashes).size,f.type,buf.byteLength];
    };
    const vector=await api.fromImage(json(v));
    const rejected=[];
    for(const bad of [{...v,assets:[{p:'https://example.invalid/file.png'}]},{...v,w:8000},{...v,layers:[{ty:5}]},{...v,layers:[{ty:4,ks:{x:'alert(0)'}}]}]){
      try{await api.fromImage(json(bad));rejected.push(false)}catch{rejected.push(true)}
    }
    const a=document.createElement('canvas');a.width=a.height=64;
    const ctx=a.getContext('2d');
    const blob=(type)=>new Promise(r=>a.toBlob(r,type));
    // Synthesize two standalone VP8 frames in a WebP animation container.
    const chunk=(tag,arr)=>new Uint8Array([...tag.split('').map(t=>t.charCodeAt(0)),arr.length&255,arr.length>>8,0,0,...arr,...(arr.length%2?[0]:[])]);
    const list=[];
    for(const tone of ['red','blue']){
      ctx.fillStyle=tone;ctx.fillRect(0,0,64,64);
      const encoded=await (await blob('image/webp')).arrayBuffer(),v8=new DataView(encoded);
      // ANMF holds image chunks only. Chrome can prepend a VP8X and a color profile.
      let pos=12;
      while(pos+8<=encoded.byteLength){
        const tag=String.fromCharCode(...new Uint8Array(encoded,pos,4));
        if(['ALPH','VP8 ','VP8L'].includes(tag))break;
        const length=v8.getUint32(pos+4,true);pos+=8+length+(length&1);
      }
      const vp8=new Uint8Array(encoded,pos);
      list.push(chunk('ANMF',[0,0,0,0,0,0,63,0,0,63,0,0,240,0,0,2,...vp8]));
    }
    const webp=new File([chunk('RIFF',[87,69,66,80,...chunk('VP8X',[2,0,0,0,63,0,0,63,0,0]),...chunk('ANIM',[0,0,0,0,0,0]),...list[0],...list[1]])],'two.webp',{type:'image/webp'});
    const all=[vector,await api.fromImage(webp),await api.fromImage(vector),await api.fromImage(await blob('image/png'))];
    return {results:await Promise.all(all.map(frames)),rejected};
  });
  console.log('Lottie, animated WebP, GIF, generated PNG',results);
  assert(results.rejected.every(Boolean));assert(results.results.every(([n,d,m])=>n>1&&d>1&&m==='image/gif'));
  await page.locator('.ml-add').click();await page.waitForFunction(()=>!!window.out,null,{timeout:8000});
  assert.match(await page.evaluate(()=>window.out.name),/^mango-live-kid\.gif$/);
  assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);
  console.log('PASS offline import, multi-frame GIF output, blocked external resources and native delivery');
 }finally{await browser.close()}
})().catch(e=>{console.error(e.stack.slice(0,580));process.exitCode=1});
