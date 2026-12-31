// SPDX-License-Identifier: MIT
// BodyReadout Dashboard dashboard adapter. All analysis stays in this web view.
const ECGView=(()=>{
  const root=document.getElementById('ecg')
  const node=id=>root.querySelector('#'+id)
  let selected, ticket=0
  const seconds=n=>(n/500).toFixed(2)+' s'
  function show(a,rows){
    const box=node('ecgResult')
    const n=a.raw.length,ok=a.bpm!==null
    const stats=[['Contact',seconds(a.contact)],['Packet breaks',String(a.breaks)],['Peak candidates',ok?a.peaks.length:'—'],
      ['Median interval',ok?a.medianMs+' ms':'—'],['Estimated rate',ok?a.bpm+' bpm':'—']]
    box.innerHTML='<div class="ecStats">'+stats.map(([k,v])=>'<div><small>'+k+'</small><strong>'+v+'</strong></div>').join('')+'</div>'+
     '<p class="ecNote" role="status"></p>'+
     '<div class="row"><h2>Waveform</h2><div class="keys"><button id="ecClean">Filtered</button><button id="ecRaw">Raw</button></div></div>'+
     '<div class="row ecLegend"><small><i></i>Contact &nbsp; <i class="off"></i>Lead off &nbsp; <i class="peak"></i>Candidate peak</small><small id="ecRange"></small></div>'+
     '<canvas id="ecPlot" height="245" role="img" aria-label="Voltage in millivolts by elapsed seconds"></canvas>'+
     '<div id="ecRead" aria-live="off"></div><div class="row"><div class="keys" id="ecZoom"></div><div class="keys"><button id="ecPrev" aria-label="Earlier segment">← Earlier</button><button id="ecNext" aria-label="Later segment">Later →</button></div></div>'+
     '<input type="range" id="ecPos" min="0" step="1" aria-label="Position in ECG recording">'+
     '<small id="ecCaption"></small><div id="ecRR"></div>'+
     '<details><summary>Signal checks and methods</summary><p>The watch sends ten samples per packet. Only the first carries the sequence number and contact flag. Time is reconstructed at 500 Hz from the packet order. Timing stops at sequence breaks.</p>'+
     '<p>The filtered view smooths twice over 7 samples and subtracts a centered 201-sample mean within continuous contact. The raw view preserves the signal, including startup drift. Timing uses a separate 61-sample baseline and a 280 ms minimum peak spacing.</p>'+
     '<p>Analysis excludes the first 5 seconds and selects the longest stable segment of at least 10 seconds. The first and last 250 ms of that segment are excluded from peak detection. Repeated peak shapes must pass consistency checks. The displayed rate is 60,000 divided by the median interval in milliseconds.</p>'+
     '<p>Research estimates can include false or missed peaks. No AFib classification or diagnostic interpretation is performed.</p></details>'+
     '<details id="ecRows"><summary>Inspect recorded samples</summary><p>Watch timestamps repeat within packets. A dash marks a field carried by the packet’s first sample.</p><div class="scroll"></div></details>'
    const note=node('ecgResult').querySelector('.ecNote')
    note.textContent=ok?'Timing uses '+seconds(a.span.start)+' to '+seconds(a.span.end)+' of this recording. The full trace is preserved.':a.reason
    if(!ok)note.classList.add('caution')
    const canvas=node('ecPlot'),pos=node('ecPos')
    let raw=!ok,width=ok?Math.min(3000,n):n,left=ok?Math.min(n-width,a.span.start):0,hover=null
    const colors=['#92edd4','#ffb57a','#b9a2ff']
    const btn=(text,fn)=>{let b=document.createElement('button');b.textContent=text;b.onclick=fn;return b}
    const buttons=[1000,3000,n].filter((v,i)=>i===2||v<n)
    for(const w of buttons)node('ecZoom').append(btn(w===n?'Full':(w/500)+' s',()=>{
      let center=left+width/2
      if(width===n&&a.span)center=(a.span.start+a.span.end)/2
      width=w;position(center-w/2)
    }))
    function position(i){
      left=Math.max(0,Math.min(n-width,Math.round(i)));hover=null;draw()
    }
    node('ecPrev').onclick=()=>position(left-width*.8)
    node('ecNext').onclick=()=>position(left+width*.8)
    pos.oninput=()=>position(Number(pos.value))
    node('ecClean').onclick=()=>{raw=false;draw()}
    node('ecRaw').onclick=()=>{raw=true;draw()}
    node('ecClean').disabled=!a.filtered.some(Number.isFinite)
    const x0=66
    function draw(){
      const w=canvas.clientWidth,h=canvas.clientHeight,dpr=window.devicePixelRatio||1
      if(w<=x0+28||!h)return
      const values=raw?a.raw:a.filtered,end=left+width
      canvas.width=Math.round(w*dpr);canvas.height=Math.round(h*dpr)
      const ctx=canvas.getContext('2d');ctx.scale(dpr,dpr)
      const low=values.slice(left,end).filter(Number.isFinite)
      let lo=low.length?Math.min(...low):-1,hi=low.length?Math.max(...low):1
      const margin=Math.max(.01,(hi-lo)*.12)
      hi+=margin;lo-=margin
      const x=i=>x0+(w-x0-18)*(i-left)/width,y=v=>19+(h-54)*(hi-v)/(hi-lo)
      ctx.font='12px system-ui';ctx.lineWidth=1
      for(const run of a.runs){
        if(run.end<=left||run.start>=end)continue
        ctx.fillStyle=run.lead?'#432f27':'#102937'
        ctx.fillRect(x(Math.max(left,run.start)),18,x(Math.min(end,run.end))-x(Math.max(left,run.start)),h-52)
      }
      for(let k=0;k<=4;k++){
        const v=lo+(hi-lo)*k/4,yp=y(v)
        ctx.fillStyle='#a4bbcc';ctx.textAlign='right';ctx.fillText(v.toFixed(2),x0-9,yp+4)
        ctx.fillStyle='#304450';ctx.fillRect(x0,yp,w-x0-18,.6)
      }
      ctx.fillStyle='#a4bbcc';ctx.fillText('mV',x0-9,11)
      const ticks=Math.max(2,Math.floor((w-x0)/95))
      for(let k=0;k<=ticks;k++){
        const i=left+k*width/ticks
        ctx.fillStyle='#a4bbcc';ctx.textAlign=k===ticks?'right':k?'center':'left'
        ctx.fillText((i/500).toFixed(2)+' s',x(i),h-9)
        ctx.fillStyle='#304450';ctx.fillRect(x(i),18,.6,h-52)
      }
      for(const r of a.runs){
        if(r.end<=left||r.start>=end)continue
        ctx.lineWidth=1.45;ctx.strokeStyle=colors[r.lead?1:0];ctx.beginPath()
        let move=true
        for(let j=Math.max(left,r.start);j<Math.min(end,r.end);j++){
          if(!Number.isFinite(values[j])){move=true;continue}
          if(move)ctx.moveTo(x(j),y(values[j]));else ctx.lineTo(x(j),y(values[j]))
          move=false
        }
        ctx.stroke()
        if(r.gap&&r.start>=left){ctx.fillStyle='#ff7b77';ctx.fillRect(x(r.start),18,2,h-52)}
      }
      for(const i of a.peaks)if(i>=left&&i<end){
        ctx.beginPath();ctx.fillStyle=colors[2];ctx.arc(x(i),y(values[i]),3.9,0,Math.PI*2);ctx.fill()
      }
      if(hover!==null){
        ctx.fillStyle='#e8f3fc';ctx.fillRect(x(hover),18,1,h-52)
        node('ecRead').textContent=(hover/500).toFixed(3)+' s   ·   '+(Number.isFinite(values[hover])?values[hover].toFixed(4)+' mV':'No filtered sample')+'   ·   '+(rows[hover-hover%10][4]===0?'Contact':'Lead off')
        return
      }
      node('ecRead').textContent=!low.length?'No filtered samples in this section. Switch to Raw.':'Move over the trace to inspect a sample.'
      node('ecCaption').textContent=n.toLocaleString()+' samples   ·   500 Hz   ·   '+seconds(n)+' recorded   ·   '+(100*a.contact/n).toFixed(1)+'% contact'
      node('ecRange').textContent=seconds(left)+' – '+seconds(end)
      node('ecClean').setAttribute('aria-pressed',!raw);node('ecRaw').setAttribute('aria-pressed',raw)
      ;[...node('ecZoom').children].forEach((b,k)=>b.setAttribute('aria-pressed',buttons[k]===width))
      pos.max=n-width;pos.value=left;pos.disabled=width===n;pos.setAttribute('aria-valuetext',seconds(left))
      node('ecPrev').disabled=!left;node('ecNext').disabled=end===n
      if(node('ecRows').open)renderRows()
    }
    function renderRows(){
      node('ecRows').querySelector('.scroll').innerHTML='<table><thead><tr><th>Elapsed (s)</th><th>Watch (ms)</th><th>Raw (mV)</th><th>Packet</th><th>Lead off</th></tr></thead><tbody>'+
        rows.slice(left,left+width).map(([ms,,v,seq,lead],j)=>'<tr><td>'+((left+j)/500).toFixed(3)+'</td><td>'+ms+'</td><td>'+v+'</td><td>'+(seq<0?'—':seq)+'</td><td>'+(lead<0?'—':lead)+'</td></tr>').join('')+'</tbody></table>'
    }
    node('ecRows').ontoggle=()=>{if(node('ecRows').open)renderRows()}
    canvas.onpointermove=e=>{
      const k=Math.floor((e.clientX-canvas.getBoundingClientRect().left-x0)/(canvas.clientWidth-x0-18)*width)
      hover=k<0||k>=width?null:left+k;draw()
    }
    canvas.onpointerleave=()=>{hover=null;draw()}
    if(ok){
      const rr=node('ecRR')
      rr.innerHTML='<h3>Candidate intervals</h3><p>Choose an interval to inspect its two peaks.</p><div></div>'
      a.rr.forEach((ms,j)=>{
        const b=btn(ms+' ms',()=>{width=Math.min(n,1000);position((a.peaks[j]+a.peaks[j+1]-width)/2)})
        b.title=seconds(a.peaks[j])+' – '+seconds(a.peaks[j+1])
        rr.lastChild.append(b)
      })
    }
    if(observer)observer.disconnect()
    observer=new ResizeObserver(draw);observer.observe(canvas);draw()
  }
  let observer
  async function request(url){
    const r=await fetch(url,{cache:'no-store'})
    if(!r.ok)throw Error('Unable to load ECG')
    return r.json()
  }
  async function load(id){
    const key=++ticket
    selected=id
    const box=node('ecgResult');box.textContent='Reading waveform…'
    try{
      const data=await request('lab/'+encodeURIComponent(id))
      if(key!==ticket)return
      show(PulseECG.analyze(data),data)
    }catch{if(key===ticket)box.textContent='Could not verify the ECG packet layout. Estimates withheld.'}
  }
  async function open(id){
    const key=++ticket
    root.innerHTML='<div class="row"><select id="ecPick" aria-label="ECG recording"></select><button id="ecLatest">Check for new ECG</button></div><article id="ecgResult" aria-live="polite">Checking watch recordings…</article>'
    const pick=node('ecPick')
    node('ecLatest').onclick=()=>open(null)
    try{
      const list=await request('ecg-list')
      if(key!==ticket)return
      if(!list.length){pick.hidden=true;node('ecgResult').textContent='No ECG received. On the watch, scroll to ECG waveform.';return}
      for(const r of list)pick.add(new Option(new Date(r.at).toLocaleString('en-US',{dateStyle:'medium',timeStyle:'medium'}),r.id))
      const choice=id===undefined?selected:id
      if(id&&!list.some(r=>r.id===id)){
        pick.hidden=true
        node('ecgResult').textContent='This linked ECG is unavailable. Reopen the cuff reading after sync.'
        return
      }
      if(list.some(r=>r.id===choice))pick.value=choice
      pick.onchange=()=>load(pick.value)
      await load(pick.value)
    }catch{if(key===ticket)node('ecgResult').textContent='Reopen BodyReadout Dashboard to connect to the updated viewer.'}
  }
  return {open,select:id=>{selected=id}}
})()
