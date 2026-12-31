'use strict'
const MealView=(()=>{
 const el=id=>document.getElementById(id)
 const fields={food:'Food',ingredients:'Ingredients · separate with commas',portion:'Portion eaten',kcal:'Calories (kcal)',carbs_g:'Carbs (g)',protein_g:'Protein (g)',fat_g:'Fat (g)',fiber_g:'Fiber (g)'}
 const stamp=at=>new Date(at).toLocaleString('en-US',{month:'short',day:'numeric',hour:'numeric',minute:'2-digit'})
 let rows=[],current=null,timer
 const form=el('mealReview')
 for(const [k,name] of Object.entries(fields)){
   const label=document.createElement('label'),input=document.createElement('input')
   label.textContent=name
   input.name=k
   if(['food','ingredients','portion'].includes(k)){input.maxLength=k==='ingredients'?2050:250;input.required=k==='food'}
   else {input.type='number';input.min=0;input.placeholder='Unknown'}
   label.append(input);el('mealFields').append(label)
 }
 function draw(m){
   current=m
   const n=m.nutrition
   const show=i=>{
     el('mealPhoto').src='meal-photo/'+m.id+'/'+i
     el('mealPhoto').alt=m.photos>1?'Your meal, photo '+(i+1)+' of '+m.photos:'Your meal'
     ;[...el('mealThumbs').children].forEach((b,j)=>b.setAttribute('aria-pressed',i===j))
   }
   el('mealThumbs').hidden=!(m.photos>1)
   el('mealThumbs').replaceChildren(...Array.from({length:m.photos>1?m.photos:0},(_,i)=>{
     const b=document.createElement('button'),img=document.createElement('img')
     b.type='button';b.setAttribute('aria-label','Show photo '+(i+1));img.alt='';img.src='meal-photo/'+m.id+'/'+i
     b.append(img);b.onclick=()=>show(i);return b
   }))
   show(0)
   el('mealTime').textContent=stamp(m.at)
   el('mealFood').textContent=n?.food||({pending:'Waiting for an agent',claimed:'Claimed for analysis'}[m.status]||'Meal')
   el('mealPortion').textContent=n?.portion?'Portion · '+n.portion:''
   el('mealNote').textContent=m.note
   el('mealIngredients').textContent=n?.ingredients?.length?(m.status==='reviewed'?'Ingredients · ':'Possible ingredients · ')+n.ingredients.join(', '):''
   const source=m.provenance?[m.provenance.agent,m.provenance.model].join(' · '):'Previous estimate'
   el('mealMeta').textContent=m.status==='estimated'?source+' · '+n.confidence+' confidence in food identification':
     m.status==='reviewed'?'Reviewed':m.status==='claimed'?'An agent reserved this meal. Your own edits take priority.':
       document.body.dataset.device==='phone'?'Saved on this phone. Allow meal analysis in Sharing → Edit permissions and ask your assistant to analyze pending meals, or enter the details below.':'Saved on Mac. Connect a meal analysis agent through MCP or enter the details yourself.'
   el('mealEdit').textContent=n?'Review estimate':'Enter details'
   el('mealNutrients').replaceChildren()
   for(const [key,label] of Object.entries(fields)){
     form.elements[key].value=n?.[key]??''
     if(['food','ingredients','portion'].includes(key))continue
     const item=document.createElement('div'),v=document.createElement('b')
     v.textContent=n?.[key]??'—'
     item.append(v,label);el('mealNutrients').append(item)
   }
   for(const role of ['before','after']){
     const r=m[role]
     el('meal'+role).textContent=r?r.mg_dl:'—'
     el('meal'+role+'At').textContent=r?Math.abs(r.minutes)+' min '+role+(r.time_only?' · time only':''):'No match'
   }
   const change=m.delta_mg_dl
   el('mealDelta').textContent=change==null?'—':(change>0?'+':'')+change
   el('mealDeltaNote').textContent=change==null?'Needs both checks':
     m.before.time_only||m.after.time_only?'Tentative match':'Paired readings'
 }
 async function load(keep=true){
    clearTimeout(timer)
    if(!form.hidden||el('meals').hidden)return
    if(!rows.length)el('mealError').textContent='Loading meals…'
    try{
      const res=await fetch('meal-data',{cache:'no-store'})
      if(!res.ok)throw Error()
      const data=await res.json()
      if(!form.hidden||el('meals').hidden)return
      rows=data.meals
      const menu=el('mealList')
      const prev=keep?menu.value:''
      const selected=rows.find(m=>m.id===prev)||rows[0]
      el('mealEmpty').hidden=!!selected
      el('mealDetail').hidden=!selected
      if(selected){
        menu.replaceChildren(...rows.map(m=>new Option(stamp(m.at)+' · '+(m.nutrition?.food||'Meal'),m.id)))
        menu.value=selected.id
        if(JSON.stringify(selected)!==JSON.stringify(current))draw(selected)
        el('mealCount').textContent=rows.filter(m=>m.delta_mg_dl!=null).length+' of '+rows.length+' meals shown have both readings'
      }
      el('mealError').textContent=''
    }catch{el('mealError').textContent='Couldn’t load meals. Check the local viewer.'}
    if(!el('meals').hidden)timer=setTimeout(()=>load(),rows.some(m=>m.status==='pending'||m.status==='claimed')?6000:30000)
 }
 function editing(on){
   form.hidden=!on
   el('mealList').disabled=on
   el('mealEdit').hidden=on
   el('mealError').textContent=''
 }
 async function submit(nutrition){
   const id=current.id
   try{
     const res=await fetch('meal-review',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id,nutrition})})
     if(!res.ok)throw Error()
     editing(false);current=null;await load()
   }catch{el('mealError').textContent='Couldn’t save. Check names and whole-number quantities.'}
 }
 el('mealList').onchange=e=>draw(rows.find(m=>m.id===e.target.value))
 el('mealEdit').onclick=()=>editing(true)
 el('mealCancel').onclick=()=>{editing(false);draw(current);load()}
 form.onsubmit=e=>{
   e.preventDefault()
   const n={confidence:current.nutrition?.confidence||'low'}
   if(n.confidence==='unknown')n.confidence='low'
   for(const k of Object.keys(fields)){
     const v=form.elements[k].value.trim()
     n[k]=k==='ingredients'?v.split(',').map(x=>x.trim()).filter(Boolean):k==='food'||k==='portion'?v:v===''?null:Number(v)
   }
   submit(n)
 }
 return {open:()=>load(false)}
})()
