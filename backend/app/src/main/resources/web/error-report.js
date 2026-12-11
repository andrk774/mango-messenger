/* Code locations only: no messages, conversation URLs or account identifiers. */
(() => {
  let budget=5,reset=Date.now();
  const send=(error,fallback='Error')=>{
    if(!access||!me)return;
    if(Date.now()-reset>=60000){reset=Date.now();budget=5}if(budget--<=0)return;
    const names=['Error','TypeError','ReferenceError','SyntaxError','RangeError','URIError'];
    const type=error instanceof Error&&names.includes(error.name)?error.name:fallback,frames=[];
    for(const line of String(error instanceof Error?error.stack||'':'').split('\n')){
      const match=line.match(/(https?:\/\/[^\s)]+):(\d+):(\d+)\)?$/);if(!match)continue;
      try{const url=new URL(match[1]);if(url.origin===location.origin&&/^\/web\/[a-zA-Z0-9_-]{1,80}\.js$/.test(url.pathname))frames.push(url.pathname+':'+match[2]+':'+match[3])}catch{}
    }
    void api('/v1/diagnostics/events',{source:'web',event:{type,component:'web',frames:frames.slice(0,12)}},'POST').catch(()=>{});
  };
  window.addEventListener('error',e=>{if(e.error)send(e.error)});
  window.addEventListener('unhandledrejection',e=>send(e.reason,'UnhandledRejection'));
})();
