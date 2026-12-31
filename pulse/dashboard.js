'use strict'
const $=id=>document.getElementById(id)
const icons={
 meals:'M4 3v5q0 3 3 3t3-3V3 M7 3v18 M18 3q-5 2-4 10h4 M18 3v18',
 composition:'M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z M7 8Q12 4 17 8L15 12H9Z M12 12L13 9',
 phone:'M8 2H16Q18 2 18 4V20Q18 22 16 22H8Q6 22 6 20V4Q6 2 8 2Z M10 18H14',
 overview:'M3 4h7v7H3z M14 4h7v5h-7z M3 15h7v6H3z M14 13h7v8h-7z',
 timeline:'M2 12h5l3-8 4 16 3-8h5',
 trends:'M3 20V4 M3 20h18 M6 15l5-6 4 3 6-8 M16 4h5v5',
 ecg:'M2 12h5l3-9 4 18 3-9h5',
 archive:'M3 7h18v13H3z M2 3h20v4H2z M9 11h6',
 quality:'M12 2l9 4v5q-1 7-9 11-8-4-9-11V6z M8 12l3 3 5-6',
 journal:'M5 3h14v18H5z M9 3v18 M12 8h4 M12 12h4',
 devices:'M3 4h14v12H3z M1 20h10 M14 10h8v12h-8z M17 19h2',
 calendar:'M3 5h18v16H3z M7 3v4 M17 3v4 M3 10h18',
 back:'M15 6l-6 6 6 6',next:'M9 6l6 6-6 6',
 lock:'M5 10h14v11H5z M8 10V7a4 4 0 0 1 8 0v3 M12 15v2',
 reload:'M20 10a8 8 0 1 0-1 7 M20 4v6h-6',
 sound:'M3 10v4 M7.5 6v12 M12 3v18 M16.5 7v10 M21 10v4',
 moon:'M20.5 14.5A9 9 0 0 1 9 3a9.2 9.2 0 1 0 11.5 11.5z',
 heart:'M12 21C10 19 2 14 2 8.5A5.5 5.5 0 0 1 12 5.5a5.5 5.5 0 0 1 10 3C22 14 14 19 12 21Z M3 12h5l2-3 3 6 2-3h5',
 oxygen:'M12 2Q4 12 5 16a7.2 7.2 0 0 0 14 0Q20 12 12 2Z M9 15q0 2 2 3'
}
function setIcons(root=document){
 for(const el of root.querySelectorAll('[data-icon]')){
  const size=el.closest('#rail nav,.cards')?19:16
  el.innerHTML='<svg aria-hidden="true" viewBox="0 0 24 24" width="'+size+'" height="'+size+'" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="'+icons[el.dataset.icon]+'"/></svg>'
 }
}
const onPhone=document.body.dataset.device==='phone'
const views={
 overview:['Overview',''],
 timeline:['Timeline',''],
 trends:['Trends',''],
 quality:['Data quality',''],
 archive:['Recordings',''],
 meals:['Meals',''],
 composition:['Body composition',''],
 phone:['Phone use',''],
 ecg:['ECG research','Research only'],
 journal:['Journal',''],
 devices:['Data sources','']
}
const sectionMenu=$('dashboardSection')
for(const [id,[name]] of Object.entries(views))sectionMenu.add(new Option(name,id))
sectionMenu.onchange=()=>{location.hash=sectionMenu.value}
$('nav').innerHTML=Object.entries(views).map(([id,[name]])=>
 (id==='overview'?'<small>Night review</small>':id==='archive'?'<small>Library</small>':'')+
 '<a href="#'+id+'"><span data-icon="'+id+'"></span>'+name+'</a>').join('')
const fmt=(day,options={month:'short',day:'numeric',year:'numeric'})=>new Date(day+'T12:00:00').toLocaleDateString('en-US',options)
const clock=t=>new Date(t).toLocaleTimeString('en-US',{hour:'numeric',minute:'2-digit'})
const num=n=>Number.isFinite(n)?Number(n.toFixed(1)):'—'
const elapsed=sec=>{
 if(sec==null)return '—'
 const s=Math.round(sec)
 return s>=3600?Math.floor(s/3600)+'h '+Math.floor(s%3600/60)+'m':s>=60?Math.floor(s/60)+'m '+s%60+'s':num(sec)+'s'
}
let at=-1
const defaultView=/^(watch|phone)-/.test(location.pathname.split('/').at(-1))?'timeline':'overview'
let view
function go(day){
 if(!day)return
 location.href='day-'+day+'#'+view
}
function nightPicker(){
 at=nights.findIndex(row=>row.id===night?.id)
 $('night').replaceChildren()
 nights.forEach(row=>$('night').add(new Option(fmt(row.date,{weekday:'short',month:'short',day:'numeric',year:'numeric'}),row.date)))
 if(night&&at===-1)$('night').add(new Option(night.extras?.optical?.validation?'Breathing check':night.extras?.optical?'PPG battery test':night.phoneOnly?'Audio session':'Watch session',''))
 $('night').value=nights[at]?.date||''
 $('previous').disabled=at<=0
 $('next').disabled=at<0||at>=nights.length-1
}
nightPicker()
$('previous').onclick=()=>go(nights[at-1]?.date)
$('next').onclick=()=>go(nights[at+1]?.date)
$('night').onchange=e=>go(e.target.value)
$('reload').onclick=()=>location.reload()
$('soundSlot').append($('liveSound'))
$('timelinePanel').insertAdjacentHTML('beforeend','<div id="more"><a href="#timeline">Explore full timeline →</a><a href="#timeline" id="eventLink">Review sound events →</a></div>')
$('eventLink').onclick=()=>setTimeout(()=>$('soundPanel').scrollIntoView({block:'start'}),60)
// The summary index has one row per wake date. Leave absent dates in the calendar.
function weekChart(d){
 const sleep=Number.isFinite(d.watchSummary?.minutes)
 const title=sleep?'Sleep time':'Recording time'
 const end=new Date(d.date+'T00:00:00Z')
 const rows=new Map(nights.map(n=>[n.date,n]))
 const days=Array.from({length:7},(_,i)=>{
  const date=new Date(end.valueOf()-(6-i)*86400000).toISOString().slice(0,10)
  const row=rows.get(date)
  const value=sleep?row?.sleep:row?.span
  const seconds=Number.isFinite(value)?value*(sleep?60:.001):null
  const partial=seconds!==null&&(!row.final||row.interrupted||row.parts>0)
  const label=seconds===null?(row?'No sleep data':'No recording'):elapsed(seconds)+(row.interrupted?' · Interrupted':partial?' · Partial':'')
  return {date,row,seconds,label,partial}
 })
 const count=days.filter(day=>day.seconds!==null).length
 $('weekName').textContent=title+' · 7 days'
 $('weekUnit').textContent=title
 $('weekKey').hidden=!days.some(day=>day.partial)
 $('allTrends').onclick=()=>{$('measure').value=sleep?'sleep':'span'}
 $('weekRange').textContent=fmt(days[0].date,{month:'short',day:'numeric'})+' – '+
    fmt(d.date,{month:'short',day:'numeric'})+' · '+count+' of 7 days with data'
 const graph=$('weekPlot'), table=$('weekRows')
 graph.replaceChildren();table.replaceChildren()
 const peak=Math.max(...days.map(day=>day.seconds||0))
 const step=peak<=3600?900:3600
 const maximum=2*step*Math.max(1,Math.ceil(peak/(2*step)))
 const axis=document.createElement('div')
 axis.className='weekAxis'
 axis.setAttribute('aria-hidden','true')
 for(const n of [maximum,maximum/2,0]){
  const tick=document.createElement('span')
  tick.textContent=step===900?n/60+'m':n/3600+'h'
  axis.append(tick)
 }
 graph.append(axis)
 function select(index){
  const item=days[index]
  graph.querySelectorAll('button').forEach((b,i)=>b.setAttribute('aria-pressed',i===index))
  $('weekReading').textContent=fmt(item.date,{weekday:'short',month:'short',day:'numeric'})+' · '+item.label
  $('openNight').hidden=!item.row||item.date===d.date
  if(item.row)$('openNight').href='day-'+item.date+'#overview'
 }
 days.forEach((item,index)=>{
  const button=document.createElement('button')
  button.type='button'
  button.setAttribute('aria-label',fmt(item.date)+', '+title+', '+item.label)
  button.onclick=()=>select(index)
  const track=document.createElement('span'),bar=document.createElement('i')
  track.className='weekTrack'
  if(item.seconds===null){
   track.textContent='—'
   track.classList.add('missing')
  }else if(item.seconds===0)track.textContent='0'
  else{
   bar.style.height=100*item.seconds/maximum+'%'
   if(item.partial)bar.className='partial'
   track.append(bar)
  }
  const label=document.createElement('span')
  label.textContent=fmt(item.date,{weekday:'short'})
  button.append(track,label)
  graph.append(button)
  const row=table.insertRow()
  row.insertCell().textContent=fmt(item.date)
  row.insertCell().textContent=item.label
 })
 select(6)
}

function phoneSummary(d){
 const sleep=Number.isFinite(d.watchSummary?.minutes)
 $('durationLabel').textContent=sleep?'Sleep time · Samsung Health':'Recording time · Includes awake time'
 $('title').textContent=elapsed(sleep?d.watchSummary.minutes*60:d.span/1000)
 $('subtitle').textContent='Recorded '+clock(d.base)+' – '+clock(d.base+d.span)
 const info=[]
 if(d.interrupted)info.push('Interrupted recording')
 else if(!d.final)info.push('Missing stop time')
 if(d.parts)info.push(d.parts+' missing '+(d.parts===1?'batch':'batches'))
 const quality=$('nightQuality')
 quality.classList.toggle('incomplete',info.length>0)
 if(Number.isFinite(d.coverage))info.push(d.coverage+'% pulse coverage')
 quality.textContent=info.join(' · ')
 const link=document.createElement('span')
 link.textContent='Data quality →'
 quality.append(link)
}

function summary(d){
 const w=d.watchSummary, recorded=elapsed(d.span/1000), ox=d.oxygen_summary
 const oxygen=w?.oxygenAveragePct??ox?.intervals.average_pct??ox?.individual.average_pct
 const count=d.series?.length||d.oxygen?.length||ox?.intervals.count||ox?.individual.count
 const groups=d.episodeCount??d.episodes.length
 const compact=onPhone&&at>=0
 const baseline=d.reference!=null&&d.hr!=null&&d.baselineEligible
 const pulseNote=baseline?num(d.reference)+' bpm median · '+d.prior+' prior nights':d.hr==null?'No pulse data':'Excludes marked awake time'
 const kind=(d.series?.length||ox?.intervals.count)?'interval':'sample'
 const oxygenNote=w?.oxygenAveragePct!=null?'Samsung sleep average':
  ox?.intervals.average_pct!=null?'Interval average · '+num(ox.intervals.coverage_pct)+'% covered':
  ox?.individual.average_pct!=null?'Sample average · '+ox.individual.count+' readings':
  ox?.individual.possible_summary_count?'Sleep start only':count?'No average · '+count+' '+kind+(count===1?'':'s'):'No oxygen data'
 const rows=[
 ['moon','#c1afff',w?.minutes!=null?'Sleep time':'Recording',w?.minutes!=null?elapsed(w.minutes*60):recorded,'',w?.minutes!=null?'Samsung Health':'Includes awake time','quality'],
 ['heart','#97eed5','Median pulse',num(d.hr),d.hr!=null?'bpm':'',d.phoneOnly?'Phone session':pulseNote,'timeline'],
 ['oxygen','#8fcaff','Blood oxygen',num(oxygen),oxygen!=null?'%':'',oxygenNote,'quality'],
 ['sound','#ffc185','Possible snoring',elapsed(d.snore),'',d.micSecs?groups+' sound '+(groups===1?'group':'groups'):'No usable audio','timeline']]
 if(compact){
  rows.shift()
  weekChart(d)
 }
 $('cards').innerHTML=rows.map(([icon,color,label,value,unit,note,link])=>
  '<a href="#'+link+'" style="--tone:'+color+'"><b><span data-icon="'+icon+'"></span>'+label+'</b><strong>'+value+' <span>'+unit+'</span></strong><small>'+note+'</small></a>').join('')
 if(compact){
  $('cards').lastElementChild.onclick=$('eventLink').onclick
  return
 }
 const signal=d.phoneOnly?'Phone audio only':d.coverage+'% pulse coverage'
 const missing=d.phoneOnly?'':[
  d.interrupted?'Interrupted recording':'',
  d.parts?d.parts+' missing watch batches':!d.final?'Waiting for the final watch batch':d.interrupted?'':'All watch batches received'
 ].filter(Boolean).join(' · ')
 $('quick').innerHTML='<article><h2><span data-icon="quality"></span>Recording quality</h2><p><b>'+signal+'</b> · '+d.micGaps.length+' sound gaps over 5 s</p>'+
 (d.phoneOnly?'':'<div class="progress"><div style="width:'+d.coverage+'%"></div></div><p>'+missing+'</p>')+'<a href="#quality">Review gaps →</a></article>'+
 '<article><h2><span data-icon="sound"></span>Sound events</h2><p>'+$('summary').textContent+'</p><a href="#timeline" id="goSounds">Compare events →</a></article>'
 $('goSounds').onclick=$('eventLink').onclick
}
let loadingDetails=false,refreshFailed=false
function route(keepPosition=false){
 const linked=/^#ecg:([a-f0-9-]{36})$/.exec(location.hash)
 const target=linked?'ecg':location.hash.slice(1)
 view=Object.hasOwn(views,target)?target:defaultView
 const overview=view==='overview',timeline=view==='timeline',quality=view==='quality'
 const details=!!night?.overviewOnly&&(timeline||quality||view==='trends')
 if(details&&!preparing&&!loadingDetails&&!refreshFailed)loadDetails()
 const showNight=!!night && (overview||timeline||quality)
 const compact=!!(onPhone&&overview&&night&&at>=0)
 document.body.classList.toggle('nightSummary',compact)
 for(const id of ['durationLabel','timelineLink','weekPanel','nightQuality'])$(id).hidden=!compact
 $('otherHistory').hidden=!onPhone
 $('selector').hidden=!night||!['overview','timeline','quality','journal','trends'].includes(view)
 sectionMenu.value=view
 $('sectionLabel').textContent=views[view][0]
 document.title='BodyReadout Dashboard · '+views[view][0]
 $('title').textContent=overview?(night?(night.phoneOnly?'Phone audio':'Morning of ' + fmt(night.date,{month:'long',day:'numeric'})):'Welcome to BodyReadout Dashboard'):views[view][0]
 $('subtitle').textContent=showNight?((overview?'':fmt(night.date)+'   ·   ')+clock(night.base)+' – '+clock(night.base+night.span)+'   ·   '+elapsed(night.span/1000)+' recorded'):views[view][1]
 if(compact)phoneSummary(night)
 $('hero').hidden=overview&&!night
 document.body.classList.toggle('overview',overview)
 document.body.classList.toggle('timelineView',timeline)
 for(const a of $('nav').querySelectorAll('a')){
  if(a.hash==='#'+view)a.setAttribute('aria-current','page')
  else a.removeAttribute('aria-current')
 }
 $('nightLoading').hidden=!(overview||timeline||quality||view==='trends')||
  !(refreshFailed||details||(preparing&&!night))
 $('empty').hidden=preparing||!!night||!(overview||timeline||quality)
 $('report').hidden=!showNight||compact||details
 $('cards').hidden=!(overview&&night)
 $('quick').hidden=compact||$('cards').hidden
 $('timelinePanel').hidden=quality
 $('soundPanel').hidden=!timeline
 $('report').querySelector('.cols').hidden=!quality
 $('baseline').hidden=view!=='trends'||!night||night.phoneOnly||at<0
 $('edit').hidden=!(quality&&night?.final)
 for(const name of ['devices','trends','archive','journal','ecg','meals','phone','composition'])$(name).hidden=view!==name
 if(!timeline){document.dispatchEvent(new Event('stop-replay'))}
 if(innerWidth<991)$('nav').querySelector('[aria-current]').scrollIntoView({block:'nearest',inline:'nearest'})
 if(overview&&night)lake()
 if(timeline||(overview&&!compact))document.dispatchEvent(new Event('timeline-visible'))
 if(view==='devices'){checkStatus();document.dispatchEvent(new Event('devices-visible'))}
 if(['archive','journal'].includes(view))document.dispatchEvent(new Event('archive-visible'))
 else $('libraryStatus').hidden=true
 if(view==='ecg' && typeof ECGView!=='undefined')ECGView.open(linked?.[1])
 if(view==='meals')MealView.open()
 if(view==='phone')PhoneView.open()
 if(view==='composition')BodyView.open()
 if(view==='trends'){
  $('trends').hidden=preparing||details
  if(!preparing&&!details)trends()
 }
 if(keepPosition!==true)window.scrollTo(0,0)
}
window.addEventListener('hashchange',route)

async function checkStatus(){
 const target=$('receivers')
 if(!target.textContent)target.textContent='Checking recent files…'
 try{
  const res=await fetch('devices')
  if(!res.ok)throw Error()
  const data=await res.json()
  const state=v=>v==null?['Unknown','warn']:v?['On','on']:['Off','off']
  const ago=t=>{
   if(t==null)return 'No data'
   const m=Math.max(0,Math.round((Date.now()-t)/60000))
   const rel=m<1?'Just now':m<60?m+'m ago':m<1440?Math.round(m/60)+'h ago':Math.round(m/1440)+'d ago'
   return rel+' · '+new Date(t).toLocaleString('en-US',{dateStyle:'medium',timeStyle:'short'})
  }
  if(onPhone)target.textContent='Watch receiver is managed in Devices.'
  else target.innerHTML=[['Galaxy Watch','watch'],['Pixel','pixel']].map(([name,key])=>{
   const [label,cls]=state(data[key])
   return '<article><h2>'+name+'</h2><div class="state '+cls+'"><i class="dot"></i>'+label+'</div></article>'
  }).join('')
  $('arrivals').innerHTML=[['Watch recording','batch'],['Phone sound scores','sound'],['Phone audio','audio'],['Health imports','health']].map(([label,key])=>
   '<div class="row"><span>'+label+'</span><b>'+ago(data[key])+'</b></div>').join('')
 }catch{
  target.innerHTML=onPhone?'Could not check recent files. Try refreshing.':'<article>Mac status unavailable. Reopen BodyReadout Dashboard.</article>'
  $('arrivals').textContent=''
 }
}
setInterval(()=>{if(view==='devices'&&!document.hidden)checkStatus()},15000)

// The chart, detail cards and MCP use the same summary fields.
const measures = {
 sdk_rmssd_ms:['HRV · watch minutes','ms'],
 batch_rmssd_ms:['HRV · watch batches','ms'],
 shared_rmssd_ms:['HRV · shared','ms'],
 optical_prv_ms:['Optical pulse variability','ms'],
 awakenings:['Sleep interruptions',''],
 awake_min:['Time awake','min'],
 longest_sleep_min:['Longest sleep stretch','min'],
 moving_pct:['Movement','%'],
 motion_breath_sd:['Breathing variability · motion','br/min'],
 shared_breath_sd:['Breathing variability · shared','br/min'],
 wave_swing_counts:['Pulse wave amplitude','counts'],
 wave_period_ms:['Pulse wave period','ms'],
 oxygen_falls_per_hour:['Oxygen dips','/h'],
 score:['Recovery estimate','/100'],
 wrist_c:['Wrist temperature','°C']
}
for(const [k,[label]] of Object.entries(measures))$('measure').add(new Option(label,k))
function showInsights(){
 const target=$('signalReview'), row=nights[at]||nights.at(-1)
 const m=row?.metrics, r=row?.recovery
 const v=(n,u='')=>Number.isFinite(n)?(Number(n.toFixed(2))+(u?' '+u:'')):'—'
 const card=(label,value,info)=>'<div><small>'+label+'</small><strong>'+value+'</strong><p>'+info+'</p></div>'
 if(!m||!Object.keys(m).length){
  target.textContent='Nightly metrics need a complete recording of at least two hours with sufficient pulse samples.'
 }else{
  const timing = [['SDK minutes',m.sdk_rmssd_ms,m.sdk_minutes],['SDK batches',m.batch_rmssd_ms,m.sdk_batches],['Health Connect',m.shared_rmssd_ms,m.shared_samples]]
  const groups=timing.filter(([,val])=>Number.isFinite(val))
  const info=groups.map(([name,val,count])=>name+' · '+v(val,'ms')+' ('+count+')').join(' · ')
  const score=Number.isFinite(r.score)
  target.innerHTML='<div class="row"><h2>Night signals</h2><span class="eyebrow">'+fmt(row.date)+'</span></div>'+
    '<div class="signalGrid">'+
    card('Beat variability · RMSSD',groups.length?v(groups[0][1],'ms'):'Awaiting HRV',info||'No qualifying watch intervals or shared HRV.')+
    card('Optical PRV · experimental',v(m.optical_prv_ms,'ms'),m.optical_minutes+' quiet minutes. Kept separate from HRV.')+
    card('Sleep interruptions',v(m.awakenings),m.awakenings==null?'Sleep stages unavailable.':v(m.awake_min,'min awake')+' · '+v(m.longest_sleep_min,'min longest sleep stretch'))+
    card('Minutes with movement',v(m.moving_pct,'%'),v(m.active_minutes)+' of '+m.motion_minutes+' usable minutes · '+v(m.movement_bouts)+' groups')+
    card('Breathing variation · experimental',v(m.motion_breath_sd,'br/min'), 'Standard deviation across '+m.motion_breath_samples+' motion estimates. '+(m.shared_breath_samples?'Shared SD '+v(m.shared_breath_sd,'br/min'):'No shared rates.'))+
    card('Pulse wave · experimental',v(m.wave_period_ms,'ms'),v(m.wave_swing_counts,'counts of swing')+' · '+m.wave_minutes+' usable minutes')+
    card('Oxygen interval changes',m.oxygen_pairs?m.oxygen_falls+' of '+m.oxygen_pairs:'No comparable pairs', 'Adjacent averages down 3+ points. '+(m.oxygen_pairs?v(m.oxygen_change_min,'min compared')+'. ':'')+'Brief dips cannot be counted.')+
    card('Recovery · experimental',score?v(r.score,'/100'):'Building baseline',r.timing?(score?'Compared with '+r.prior_nights+' prior nights.':r.prior_nights+' of 7 comparable prior nights.')+' '+(r.timing==='sdk'?'SDK timing.':'Optical timing.'):'Needs reliable pulse, movement and timing.')+
    '</div>'
 }
 const reference=$('rolling')
 reference.hidden=!bodyMetrics.windows
 if(bodyMetrics.windows){
  const stat=(k,w)=>{const s=bodyMetrics.windows[w][k];return '<td>'+v(s.median)+(s.nights?' <small>('+s.nights+')</small>':'')+'</td>'}
  const names={hr:'Overnight pulse · bpm',sdk_rmssd_ms:'HRV · ms',batch_rmssd_ms:'HRV batches · ms',shared_rmssd_ms:'Shared HRV · ms',optical_prv_ms:'Optical PRV · ms',oxygen:'Sleep oxygen · %',wrist_c:'Wrist temperature · °C'}
  $('rollingTable').innerHTML='<table><thead><tr><th>Metric</th><th>7d</th><th>30d</th><th>90d</th></tr></thead><tbody>'+
   Object.entries(names).map(([k,n])=>'<tr><td>'+n+'</td>'+[7,30,90].map(w=>stat(k,w)).join('')+'</tr>').join('')+'</tbody></table>'
  $('rollingEnd').textContent='Medians through '+fmt(bodyMetrics.end)
 }
 const sessions=bodyMetrics.training.sessions
 const available=sessions.filter(s=>s.drop_60s!=null||s.drop_120s!=null)
 $('hrrSummary').textContent=bodyMetrics.training.status!=='ok'?bodyMetrics.training.status:
  available.length+' of '+sessions.length+' recent workouts with 1–2 min recovery pulse'
 $('hrrTable').innerHTML=available.length?'<table><thead><tr><th>Workout end</th><th>End pulse</th><th>Drop at 1 min</th><th>Drop at 2 min</th></tr></thead><tbody>'+
 available.map(s=>'<tr><td>'+new Date(s.ended).toLocaleString()+'</td><td>'+v(s.end_bpm,'bpm')+'</td><td>'+v(s.drop_60s,'bpm')+'</td><td>'+v(s.drop_120s,'bpm')+'</td></tr>').join('')+'</tbody></table>':''
}

let period='day'
function bucket(day){
 if(period==='day')return day
 if(period==='month')return day.slice(0,7)+'-01'
 const d=new Date(day+'T00:00:00Z')
 d.setUTCDate(d.getUTCDate()-(d.getUTCDay()+6)%7)
 return d.toISOString().slice(0,10)
}
let loadingMetrics=false
async function loadMetrics(){
 if(loadingMetrics)return
 loadingMetrics=true
 try{
  bodyMetrics=await readJSON('trend-metrics')
  showInsights()
 }catch{
  $('signalReview').textContent='Couldn’t load comparisons. Refresh to try again.'
 }finally{loadingMetrics=false}
}
function trendMultiples(){
 const host=$('trendMultiples')
 if(!host)return
 const recent=nights.slice(-14)
 if(!recent.length){host.hidden=true;return}
 host.hidden=false
 const hasSleep=recent.some(n=>Number.isFinite(n.sleep))
 const specs=[
  [hasSleep?'sleep':'span',hasSleep?'Sleep':'Recorded','#c1afff',v=>elapsed(v*(hasSleep?60:.001))],
  ['hr','Median pulse','#97eed5',v=>num(v)+' bpm'],
  ['oxygen','Blood oxygen','#8fcaff',v=>num(v)+'%'],
  ['rate','Snoring','#ffc185',v=>num(v)+' s/h']
 ]
 const active=$('measure').value
 host.innerHTML=specs.map(([key,label,tone,format])=>{
  const vals=recent.map(n=>n[key]).filter(Number.isFinite)
  const latest=vals.at(-1)
  const lo=vals.length?Math.min(...vals):0,hi=vals.length?Math.max(...vals):1,span=Math.max(.001,hi-lo)
  const pts=recent.map((n,i)=>{
   const v=n[key];if(!Number.isFinite(v))return null
   const x=recent.length===1?50:4+92*i/(recent.length-1),y=26-22*(v-lo)/span
   return x.toFixed(1)+','+y.toFixed(1)
  })
  let d='',on=false
  for(const p of pts){if(!p){on=false;continue}d+=(on?'L':'M')+p+' ';on=true}
  return '<button type="button" class="mini'+(active===key?' active':'')+'" data-metric="'+key+'" style="--tone:'+tone+'">'+
   '<small>'+label+'</small><strong>'+(latest==null?'—':format(latest))+'</strong>'+
   '<svg viewBox="0 0 100 30" aria-hidden="true">'+(d?'<path d="'+d+'" fill="none" stroke="'+tone+'" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>':'')+'</svg>'+
   '</button>'
 }).join('')
 for(const b of host.querySelectorAll('button')){
  b.onclick=()=>{$('measure').value=b.dataset.metric;trends()}
 }
}
function trends(){
 trendMultiples()
 if(bodyMetrics)showInsights()
 else{
  $('signalReview').textContent='Loading comparisons…'
  loadMetrics()
 }
 const groups=new Map()
 for(const n of nights){
  const key=bucket(n.date)
  if(!groups.has(key))groups.set(key,[])
  groups.get(key).push(n)
 }
 const daily=period==='day',monthly=period==='month',field=$('measure').value
 const rows=Array.from(groups,([key,entries])=>{
  function middle(field){
   const values=entries.map(e=>field==='score'?e.recovery?.score:(e[field]??e.metrics?.[field])).filter(Number.isFinite).sort((a,b)=>a-b)
   const i=values.length>>1
   return values.length?((values[i]+values[(values.length-1)>>1])/2):null
  }
  return {key,[field]:middle(field),count:entries.length,span:middle('span'),hr:middle('hr'),coverage:middle('coverage'),rate:middle('rate'),oxygen:middle('oxygen'),sleep:middle('sleep'),partial:entries.filter(n=>n.parts||!n.final||n.interrupted).length}
 })
 for(const b of $('periods').children)b.setAttribute('aria-pressed',b.dataset.period===period)
 $('trendHint').textContent=rows.length?(daily?'Select a date to review that night.':(monthly?'Monthly':'Weekly, starting Monday')+' medians of available nights. Blank values are excluded.'):'Your first night will appear here after it syncs.'
 const label=key=>fmt(key,monthly?{month:'short',year:'2-digit'}:{month:'short',day:'numeric'})
 const recent=rows.slice(-12)
 const high=Math.max(1,...recent.map(r=>r[field]??0))
 function measure(value){
  if(value==null)return '—'
  if(field==='sleep'||field==='span')return elapsed(value*(field==='sleep'?60:.001))
  if(measures[field])return Number(value.toFixed(2))+' '+measures[field][1]
  return num(value)+({hr:' bpm',oxygen:'%',coverage:'%',rate:' s/h'}[field]||'')
 }
 $('trendChart').innerHTML=recent.map(r=>{
  const v=r[field],text=measure(v),height=v==null||v===0?0:Math.max(2,v/high*128)
  const bar='<span>'+text+'</span><i style="height:'+height+'px"></i><small>'+label(r.key)+'</small>'
  return daily?'<a class="column" href="day-'+r.key+'" title="'+fmt(r.key)+'">'+bar+'</a>':'<div class="column">'+bar+'</div>'
 }).join('')
 if(recent.length&&!recent.some(row=>row[field]!=null))$('trendChart').textContent='No shared readings for this metric in the displayed period.'
 $('trendChart').scrollLeft=$('trendChart').scrollWidth
 const cells=rows.reverse().map(r=>{
  const date=monthly?fmt(r.key,{month:'short',year:'numeric'}):fmt(r.key)
  return '<tr><td>'+(daily?'<a href="day-'+r.key+'">'+date+' →</a>':date)+'</td><td>'+r.count+'</td><td>'+elapsed(r.span/1000)+'</td><td>'+elapsed(r.sleep==null?null:r.sleep*60)+'</td><td>'+num(r.hr)+'</td><td>'+num(r.oxygen)+'</td><td>'+num(r.rate)+'</td><td>'+num(r.coverage)+'%</td><td>'+r.partial+'</td></tr>'
 }).join('')
 $('trendTable').innerHTML=!rows.length?'':'<table><thead><tr><th>'+(daily?'Wake date':monthly?'Month':'Week of')+'</th><th>Nights</th><th>Recorded</th><th>Sleep</th><th>Pulse · bpm</th><th>SpO₂ · %</th><th>Snore s/h</th><th>Pulse coverage</th><th>Incomplete</th></tr></thead><tbody>'+cells+'</tbody></table>'
}
if(onPhone){
 $('trends').prepend($('comparisons'))
 $('trendDetails').open=false
}
$('measure').onchange=trends
$('trendTable').parentElement.insertAdjacentHTML('beforeend','<p class="hint">Sleep and oxygen use Samsung sleep summaries. Snoring shows matched seconds per usable audio hour. Incomplete counts missing watch batches or a missing stop marker.</p>')
for(const b of $('periods').children)b.onclick=()=>{period=b.dataset.period;trends()}

// A deterministic lakeshore, drawn locally at the current display scale.
function lake(){
 const c=$('lake'),w=c.clientWidth,h=c.clientHeight
 if(!w||!h)return
 const ratio=Math.min(2,devicePixelRatio)
 c.width=w*ratio;c.height=h*ratio
 const ctx=c.getContext('2d')
 ctx.scale(ratio,ratio)
 let seed=447
 function random(){seed=(seed*16807)%2147483647;return seed/2147483647}
 const x=w*(w<550?.84:.77),y=h*.33
 function fill(gradient,stops){
  stops.forEach((color,i)=>gradient.addColorStop(i/(stops.length-1),color))
  ctx.fillStyle=gradient;ctx.fillRect(0,0,w,h)
 }
 fill(ctx.createLinearGradient(0,0,0,h),['#102237','#1d4861','#5499a3','#14374d'])
 fill(ctx.createRadialGradient(x,y,0,x,y,h*.88),['#82ffda72','#48ede029','#22667300'])
 for(let i=0;i<w/3;i++){
  ctx.fillStyle='rgba(215,249,255,'+random()*.82+')'
  const px=random()*w,py=random()*h*.56
  ctx.fillRect(px,py,1.5,1.5)
  if(i%16===1){ctx.fillRect(px-2,py+.45,5,.6);ctx.fillRect(px+.45,py-2,.6,5)}
 }
 const radius=Math.min(24,w*.052)
 ctx.fillStyle='#bdffea';ctx.shadowColor='#9efce4';ctx.shadowBlur=22
 ctx.beginPath();ctx.arc(x,y,radius,-.05,Math.PI*1.53);ctx.bezierCurveTo(x-radius*.52,y-radius*.32,x+radius*.32,y+radius*.48,x+radius,y-radius*.05);ctx.fill()
 ctx.shadowBlur=0
 function pine(px,base,size){
  ctx.beginPath();ctx.moveTo(px,base-size)
  for(const dir of [1,-1]){
   for(let i=1;i<=10;i++){
    ctx.lineTo(px+dir*(.09+.08*random())*size*i/10,base-size+i*size/10)
    ctx.lineTo(px+dir*.035*size*i/10,base-size+(i-.7)*size/10)
   }
   ctx.lineTo(px,base);ctx.lineTo(px,base-size)
  }
  ctx.fill()
 }
 for(let k=0;k<3;k++){
  ctx.fillStyle=['#315d73','#20435a','#102e44'][k]
  for(let i=0;i<w;i++){
   const distance=Math.abs(x-i)
   const top=h*(.59+k*.08)-Math.min(distance,165)*.19+Math.sin(i*.037+k*3)*6+Math.cos(i*.083+k)*3+random()*3
   ctx.fillRect(i,top,1.15,h*.748-top)
   if(k===2&&distance>48&&i%2===0)pine(i,top+1,random()*12)
  }
 }
 for(let i=0;i<220;i++){
  const t=random()
  ctx.fillStyle='rgba(155,244,225,'+(1-t)*random()*.74+')'
  ctx.fillRect(x+(random()-.55)*(19+60*t),h*(.75+.25*t),2+random()*14,.8)
 }
 for(let i=0;i<w;i++){
  const f=Math.min(1,Math.max(0,(Math.abs(x-i)/w-.085)*6))
  if(f===0)continue
  ctx.fillStyle='#0c2234'
  const base=h*(.755+Math.pow(f,.82)*.38+f*.024*Math.sin(i*.05))
  ctx.fillRect(i,Math.min(h*.748,base-21*f),1.3,base-Math.min(h*.748,base-21*f)+1)
  if(i%3===0)pine(i,base-4*f,f*(32+random()*71))
 }
 fill(ctx.createLinearGradient(0,0,w*.74,0),['#112438','#112438fb','#112438eb','#11243889','#11243800'])
}
$('trends').append($('baseline'))
$('baseline').querySelector('h2').textContent='Personal baseline'
async function readJSON(path){
 const response=await fetch(path,{cache:'no-store'})
 if(!response.ok)throw Error()
 return response.json()
}
function showProgress(status){
 const row=status.preview
 if(row){
  $('nightPreview').hidden=false
  $('previewDate').textContent=(status.saved?'Last saved · ':'Preview · ')+fmt(row.date)
  const values=[row.sleep==null?'Recording '+elapsed(row.span/1000):'Sleep '+elapsed(row.sleep*60)]
  if(row.hr!=null)values.push('Median pulse '+num(row.hr)+' bpm')
  $('previewValues').textContent=values.join('   ·   ')
 }
 if(status.total){
  $('nightProgress').max=status.total
  $('nightProgress').value=status.done
  $('loadStatus').textContent=status.done===status.total?'Finishing your history…':
   'Preparing night recordings · '+status.done+' of '+status.total
 }else $('loadStatus').textContent='Checking for night recordings…'
}
function failedRefresh(){
 refreshFailed=true
 $('loadStatus').textContent=night?'Couldn’t refresh. Showing the saved overview.':'Couldn’t refresh night history. Other sections are still available.'
 $('nightProgress').hidden=true
 $('retryNight').hidden=false
 $('retryNight').onclick=()=>location.reload()
 route(true)
}
function applyNight(data){
 nights=data.nights
 night=data.night
 nightPicker()
 if(night){
  if(!night.overviewOnly)startNight(night)
  summary(night)
  setIcons($('cards'));setIcons($('quick'))
 }
 document.dispatchEvent(new Event('night-ready'))
}
async function loadDetails(){
 loadingDetails=true
 $('loadStatus').textContent='Opening night details…'
 $('nightPreview').hidden=true
 try{
  applyNight(await readJSON('night-report'))
  if(['timeline','quality','trends','overview'].includes(view))route(true)
 }catch{failedRefresh()}
 finally{loadingDetails=false}
}
async function loadHistory(){
 try{
  let status=await readJSON('night-progress')
  while(status.state==='loading'){
   showProgress(status)
   if(night)$('durationLabel').textContent='Saved overview · Checking for updates…'
   await new Promise(resolve=>setTimeout(resolve,500))
   status=await readJSON('night-progress')
  }
  if(status.state!=='ready')throw Error()
  const data=await readJSON('night-overview')
  preparing=false
  if(!night||JSON.stringify(data.nights)!==JSON.stringify(nights))applyNight(data)
  if(['overview','trends','quality','timeline'].includes(view))route(true)
  else if(view==='journal')$('selector').hidden=!night
 }catch{failedRefresh()}
}
if(night){
 if(!night.overviewOnly)startNight(night)
 summary(night)
}
document.addEventListener('keydown',e=>{
 if(e.target&&/^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName))return
 if((e.metaKey||e.ctrlKey)&&e.key.toLowerCase()==='k'){
  e.preventDefault()
  sectionMenu.focus()
  return
 }
 if(e.metaKey||e.ctrlKey||e.altKey)return
 if(e.key==='ArrowLeft'&&!$('previous').disabled)$('previous').click()
 else if(e.key==='ArrowRight'&&!$('next').disabled)$('next').click()
})
setIcons()
route()
if(preparing)loadHistory()
new ResizeObserver(()=>{if(view==='overview')lake()}).observe($('hero'))
