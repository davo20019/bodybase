'use strict'
const PhoneView=(()=>{
 const el=id=>document.getElementById(id)
 const make=(tag,text)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;return n}
 const time=m=>m==null?'—':m<60?m+' min':Math.floor(m/60)+' h '+m%60+' min'
 const label=day=>fmt(day,{weekday:'short',month:'short',day:'numeric'})
 const clockOf=text=>clock(new Date(text))
 let chosen
 function apps(day){
  chosen=day.date
  el('phoneDay').textContent=label(day.date)+(day.whole_day?'':' so far')
  el('phoneTotal').textContent=time(day.minutes)+' · '+day.unlocks+(day.unlocks===1?' unlock':' unlocks')
  el('phoneApps').replaceChildren(...day.apps.map(a=>{const r=make('tr');r.append(make('td',a.app),make('td',time(a.minutes)));return r}))
  for(const b of el('phoneDays').children)b.setAttribute('aria-pressed',b.dataset.day===day.date)
 }
 async function open(){
  if(el('phoneDetail').hidden)el('phoneError').textContent='Loading phone use…'
  try{
   const res=await fetch('phone-data',{cache:'no-store'})
   if(!res.ok)throw Error()
   const data=await res.json(),days=data.by_day
   el('phoneError').textContent=''
   el('phoneEmpty').hidden=!!days.length
   el('phoneDetail').hidden=!days.length
   if(!days.length)return
   el('phoneAverage').textContent=data.average_minutes==null?'The average appears after the first whole day.':
    'Average '+time(data.average_minutes)+' a day over '+data.whole_days+(data.whole_days===1?' whole day':' whole days')
   const most=Math.max(1,...days.map(d=>d.minutes))
   el('phoneDays').replaceChildren(...days.slice(0,14).map(d=>{
    const b=make('button'),bar=make('i')
    b.type='button';b.dataset.day=d.date
    bar.style.width=Math.max(1,d.minutes/most*100)+'%'
    b.append(make('span',label(d.date)),bar,make('span',time(d.minutes)));b.onclick=()=>apps(d);return b
   }))
   apps(days.find(d=>d.date===chosen)||days[0])
   const nights=data.by_night
   el('phoneNightEmpty').hidden=!!nights.length
   el('phoneNightTable').hidden=!nights.length
   el('phoneNights').replaceChildren(...nights.map(n=>{
    const r=make('tr')
    r.append(...[label(n.woke_on),clockOf(n.asleep_from)+' – '+clockOf(n.woke_at),time(n.hour_before_sleep_minutes),
     (n.hour_before_sleep_apps||[]).slice(0,3).map(a=>a.app).join(', ')||'—',time(n.during_sleep_minutes)].map(t=>make('td',t)))
    return r
   }))
  }catch{el('phoneError').textContent='Couldn’t load phone use. Refresh to try again.'}
 }
 return {open}
})()
