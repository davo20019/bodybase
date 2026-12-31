'use strict'
const BodyView=(()=>{
 const el=id=>document.getElementById(id)
 const metrics={
  kg:['Weight','kg',2],resistance_1:['Resistance 1','Ω',0],resistance_2:['Resistance 2','Ω',0],
  bmi:['BMI','',1],fat_pct:['Body fat','%',1],fat_kg:['Fat mass','kg',2],lean_kg:['Fat-free mass','kg',2],
  water_pct:['Water','%',1],skeletal_pct:['Skeletal muscle','%',1],muscle_kg:['Muscle mass','kg',2],
  bone_kg:['Bone mass','kg',2],protein_pct:['Protein','%',1],bmr:['Resting energy','kcal/day',0]
 }
 const keys=Object.keys(metrics)
 const display=(r,k)=>Number.isFinite(r[k])?r[k].toFixed(metrics[k][2]):'—'
 const stamp=t=>new Date(t).toLocaleString('en-US',{month:'short',day:'numeric',year:'numeric',hour:'numeric',minute:'2-digit',second:'2-digit'})
 const picker=el('weighDate'), metric=el('bodyMetric'), note=el('bodyNotice'), editor=el('bodyEditor')
 const birth=el('bodyBirthDate')
 let rows=[],profile=null,model='',days=30,setup=false,revision=0
 function ageOn(iso,day){
  const [year,month,date]=iso.split('-').map(Number)
  const m=day.getMonth()+1
  return day.getFullYear()-year-Number(m<month||m===month&&day.getDate()<date)
 }
 function updateAge(){
  const today=new Date()
  const age=birth.value?ageOn(birth.value,today):null
  const invalid=age!==null&&(age<18||age>120)
  const limit='Estimates are available for ages 18–120.'
  birth.setCustomValidity(invalid?limit:'')
  el('bodyAgeHint').textContent=age===null||invalid?limit:'Age today · '+age+' years'
 }
 function tiles(id,r,list){
  el(id).innerHTML=list.map(k=>'<div><small>'+metrics[k][0]+'</small><strong>'+display(r,k)+' <em>'+metrics[k][1]+'</em></strong></div>').join('')
 }
 function select(){
  const r=rows[Number(picker.value)]
  if(!r)return
  const age=profile?.date_of_birth?ageOn(profile.date_of_birth,new Date(r.at)):null
  el('bodyModel').textContent=profile?model+(profile.athlete?' · Athlete':' · Standard')+
    (age===null||age<0?'':' · Age at weigh-in '+age):'Calculated locally'
  tiles('measured',r,keys.slice(0,3))
  tiles('derived',r,keys.slice(3).filter(k=>Number.isFinite(r[k])))
  el('bodyDevice').textContent=[r.protocol?'QN '+r.protocol:'',r.battery_pct!=null?'Battery reported '+r.battery_pct+'%':'',r.firmware?'Firmware '+r.firmware:''].filter(Boolean).join('  ·  ')
  const signal=r.resistance_1||r.resistance_2
  el('bodyQuality').textContent=r.invalid?'The raw file failed validation. Only weight is available.':
   !r.protocol?'Weight only. This weigh-in has no raw sensor file.':
   r.encoded?'The scale encoded its resistance fields. The raw message is preserved.':
   signal?'Resistance comes from the scale’s foot electrodes. Both fields are from one weigh-in.':
   'The scale did not return usable resistance. Weight was saved.'
  el('bodyExplain').textContent=!profile?'Choose Set up estimates to calculate body composition here. No account required.':
   !signal?'BMI uses height and weight. Other estimates require a usable resistance reading.':
   age!==null&&(age<18||age>120)?'Only BMI is shown for weigh-ins outside ages 18–120.':
   r.fat_pct==null?'The formula returned an unusable result. Check your details.':
   'These numbers describe overlapping parts of the body. Water, muscle and bone are already included in fat-free mass.'
  for(const tr of el('bodyHistory').rows)tr.classList.toggle('selected',tr.dataset.index===picker.value)
 }
 function plot(){
  const k=metric.value
  for(const b of el('bodySpan').children)b.setAttribute('aria-pressed',String(Number(b.value)===days))
  const cutoff=new Date()
  cutoff.setHours(0,0,0,0);cutoff.setDate(cutoff.getDate()-days+1)
  const recent=rows.filter(r=>r.at>=cutoff.getTime())
  const points=recent.filter(r=>Number.isFinite(r[k]))
  const plot=el('bodyPlot'), change=el('bodyChange')
  if(!points.length){plot.innerHTML='';change.textContent='No readings for this metric in the selected period.';return}
  const a=points[0],b=points.at(-1), delta=b[k]-a[k],unit=metrics[k][1]
  const w=Math.max(350,plot.clientWidth||700),height=175
  const lo=Math.min(...points.map(r=>r[k])),hi=Math.max(...points.map(r=>r[k]))
  const margin=Math.max((hi-lo)*0.16,Math.pow(10,-metrics[k][2]))
  const x=r=>a.at===b.at?w/2:58+(w-111)*(r.at-a.at)/(b.at-a.at)
  const y=r=>12+(height-24)*(hi+margin-r[k])/(hi-lo+2*margin)
  let svg='<svg viewBox="0 0 '+w+' 210" role="img" aria-label="'+metrics[k][0]+' by weigh-in time">'
  for(const f of [0,.5,1]){
   const pos=12+(height-24)*f,mark=hi+margin-f*(hi-lo+2*margin)
   svg+='<path d="M54 '+pos+' H'+(w-14)+'" stroke="#2c4054"/><text x="46" y="'+(pos+4)+'" text-anchor="end">'+mark.toFixed(metrics[k][2])+'</text>'
  }
  const color=keys.indexOf(k)<3?'#92edd4':'#c5c6ff'
  let pen='M',path=''
  for(const r of recent){
   if(!Number.isFinite(r[k])){pen='M';continue}
   path+=pen+x(r)+' '+y(r);pen='L'
  }
  svg+='<path d="'+path+'" fill="none" stroke="'+color+'" stroke-width="2.5"/>'
  for(const r of points)svg+='<circle cx="'+x(r)+'" cy="'+y(r)+'" r="4.6" fill="'+color+'" stroke="#111f2f" stroke-width="1.5"><title>'+stamp(r.at)+' · '+display(r,k)+' '+unit+'</title></circle>'
  for(const r of a===b?[a]:[a,b]){
   const sameDay=new Date(a.at).toDateString()===new Date(b.at).toDateString()
   const label=sameDay?new Date(r.at).toLocaleTimeString('en-US'):new Date(r.at).toLocaleDateString('en-US',{month:'short',day:'numeric'})
   svg+='<text x="'+x(r)+'" y="197" text-anchor="middle">'+label+'</text>'
  }
  plot.innerHTML=svg+'</svg>'
  change.textContent=points.length===1?'One reading. Another is needed to show a change.':
    points.length+' readings  ·  First to last  '+(delta>0?'+':'')+delta.toFixed(metrics[k][2])+' '+(unit==='%'?'percentage points':unit)
 }
 function render(data){
  const old=rows[Number(picker.value)]?.at
  rows=data.rows;profile=data.profile;model=data.model
  note.textContent=data.issues?'Some files could not be verified. Their affected fields are omitted.':''
  if(profile&&!profile.date_of_birth)note.textContent+=' Age is approximate. Choose Edit details to add your date of birth.'
  el('bodySetup').textContent=profile?'Edit details':'Set up estimates'
  el('bodyResults').hidden=picker.hidden=!rows.length
  if(!rows.length){note.textContent+=' Waiting for your first accepted weigh-in.';return}
  picker.replaceChildren()
  const list=[]
  for(let i=rows.length-1;i>=0;i--){
   const r=rows[i]
   picker.add(new Option((i===rows.length-1?'Latest  ·  ':'')+stamp(r.at),String(i)))
   list.push('<tr data-index="'+i+'"><td><button type="button">'+stamp(r.at)+'</button></td>'+
      ['kg','resistance_1','resistance_2','fat_pct','lean_kg'].map(k=>'<td>'+display(r,k)+'</td>').join('')+'</tr>')
  }
  const idx=rows.findIndex(r=>r.at===old)
  if(idx>=0)picker.value=String(idx)
  el('bodyHistory').innerHTML=list.join('')
  const current=metric.value
  metric.replaceChildren()
  for(const k of keys)if(rows.some(r=>Number.isFinite(r[k])))metric.add(new Option(metrics[k].filter((v,i)=>i<2&&v).join(' · '),k))
  if(rows.some(r=>Number.isFinite(r[current])))metric.value=current
  select();plot()
 }
 async function load(p){
  const rev=++revision
  if(!rows.length&&p===undefined)note.textContent='Loading weigh-ins…'
  try{
   const response=p===undefined?await fetch('body-data'):await fetch('body-profile',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(p)})
   if(!response.ok)throw Error()
   const data=await response.json()
   if(rev!==revision)return
   render(data)
   if(p!==undefined){
    editor.hidden=true
    el('bodyForm').reset()
    updateAge()
   }
  }catch(e){note.textContent=p===undefined?'Could not open scale history. Reopen BodyReadout Dashboard.':'Could not save. Check the form and try again.'}
 }
 function open(){
  if(!setup){
   setup=true
   picker.onchange=select;metric.onchange=plot
   el('bodyHistory').onclick=e=>{
    const row=e.target.closest('tr')
    if(row){picker.value=row.dataset.index;select();picker.focus();picker.scrollIntoView({block:'center'})}
   }
   for(const d of [7,30,90,365]){
    const b=document.createElement('button')
    b.textContent=d+'d';b.value=d;b.onclick=()=>{days=d;plot()}
    el('bodySpan').append(b)
   }
   birth.oninput=updateAge
   el('bodySetup').onclick=()=>{
    editor.hidden=!editor.hidden
    if(editor.hidden)return
    el('heightCm').value=profile?.height_cm??''
    birth.value=profile?.date_of_birth??''
    updateAge()
    el('bodySex').value=profile?.sex??''
    el('bodyMode').value=profile?.athlete?'athlete':'standard'
    el('forgetBody').hidden=!profile
    if(profile&&!profile.date_of_birth)birth.focus()
    else el('heightCm').focus()
   }
   el('bodyForm').onsubmit=e=>{
    e.preventDefault()
    load({height_cm:el('heightCm').valueAsNumber,date_of_birth:birth.value,sex:el('bodySex').value,athlete:el('bodyMode').value==='athlete'})
   }
   el('forgetBody').onclick=()=>load(null)
   window.addEventListener('resize',()=>{if(!el('composition').hidden&&rows.length)plot()})
  }
  load()
 }
 return {open}
})()
