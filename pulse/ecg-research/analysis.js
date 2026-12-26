// SPDX-License-Identifier: MIT
// Offline research on Samsung's ten-sample ECG packets. No diagnostic classes.
'use strict'
const PulseECG = (() => {
  const hz = 500, group = 10, minRun = 10 * hz
  const median = xs => {
    const a = [...xs].sort((x,y)=>x-y), mid = a.length>>1
    return (a[mid]+a[(a.length-1)>>1])/2
  }
  // Symmetric moving average with truncated boundaries. Trim boundaries before detection.
  function average(xs, radius) {
    const sum = [0]
    for (const x of xs) sum.push(sum.at(-1)+x)
    return xs.map((_,i)=>{
      const l = Math.max(0,i-radius), r = Math.min(i+radius+1,xs.length)
      return (sum[r]-sum[l])/(r-l)
    })
  }
  function centered(xs,radius) {
    const base = average(xs,radius)
    return xs.map((x,i)=>x-base[i])
  }
  function candidates(raw,offset) {
    const smooth = average(average(raw,3),3)
    const band = centered(smooth,30)
    const sorted = band.map(Math.abs).sort((a,b)=>a-b)
    const q = p => sorted[Math.floor(p*sorted.length)]
    const threshold = Math.max(0.045,6*q(.50),.60*q(.99))
    const signed = [...band].sort((a,b)=>a-b)
    const qIndex=Math.floor(signed.length*.005)
    const polarity = -signed[qIndex]>signed.at(-1-qIndex)?-1:1
    const peaks = []
    for (let i=125;i<band.length-125;i++) {
      const x = polarity*band[i]
      if (x<threshold || x<=polarity*band[i-1] || x<polarity*band[i+1]) continue
      const last = peaks.at(-1)
      if (last!==undefined && i-last<140) {
        if (x>polarity*band[last]) peaks[peaks.length-1]=i
      } else peaks.push(i)
    }
    if (peaks.length<6 || peaks.at(-1)-peaks[0]<.7*raw.length) return []
    // Reject noise bursts and sparse activity. Never synthesize missing beats.
    const magnitudes = peaks.map(i=>Math.abs(band[i]))
    if (median(magnitudes)<7*q(.50) || Math.max(...magnitudes)>3*median(magnitudes)) return []
    const pattern=Array.from({length:61},(_,j)=>median(peaks.map(i=>band[i+j-30])))
    const norm = xs=>Math.sqrt(xs.reduce((a,x)=>a+x*x,0))
    const similarity=peaks.map(i=>{
      const b=band.slice(i-30,i+31)
      return b.reduce((a,x,j)=>a+x*pattern[j],0)/(norm(b)*norm(pattern)||1)
    })
    if (median(similarity)<.78 || similarity.some(c=>c<.4)) return []
    return peaks.map(i=>i+offset)
  }
  function analyze(rows) {
    if (!rows.length || rows.length%group || rows.length>30000) throw Error('Incomplete ECG packets')
    const raw=[], runs=[], filtered=Array(rows.length).fill(null)
    let previous, breaks=0, contact=0
    for (let i=0;i<rows.length;i+=group) {
      const [stamp,, ,seq,lead]=rows[i]
      if (!Number.isInteger(seq)||seq<0||seq>255||!Number.isInteger(lead)||lead<0)
        throw Error('Missing packet metadata')
      for (let j=0;j<group;j++) {
        const row=rows[i+j]
        if (row.length!==5||!row.every(Number.isFinite)||row[0]!==stamp||row[1]!==0||
            (j>0&&(row[3]!==-1||row[4]!==-1))) throw Error('Unexpected sample layout')
        raw.push(row[2])
      }
      const gap=i>0 && seq!==(previous+1)%256
      if (gap) breaks++
      previous=seq
      if (!i||gap||runs.at(-1).lead!==lead) runs.push({start:i,end:i,lead,gap})
      runs.at(-1).end+=group
      if (lead===0) contact+=group
    }
    const spans=[]
    for (const {start,end,lead} of runs) {
      if (lead!==0) continue
      const segment=raw.slice(start,end)
      const y=centered(average(average(segment,3),3),100)
      for (let j=106;j<segment.length-106;j++) filtered[start+j]=y[j]
      // Exclude acquisition transients, flat sections and large steps in half-second windows.
      let active=null
      for (let i=Math.max(5*hz,start+hz); i+250<=end-106; i+=250) {
        const part=raw.slice(i,i+250)
        const range=Math.max(...part)-Math.min(...part)
        if (range<.015||range>2.5||Math.abs(median(part.slice(0,50))-median(part.slice(-50)))>1) {
          active=null
          continue
        }
        if (!active) { active={start:i,end:i}; spans.push(active) }
        active.end=i+250
      }
    }
    const span=spans.sort((a,b)=>(b.end-b.start)-(a.end-a.start))[0]
    const result={hz,raw,filtered,contact,breaks,runs,span:null,peaks:[],rr:[],bpm:null,medianMs:null}
    if (breaks) return {...result,reason:'Packet sequence interrupted. Timing estimates withheld.'}
    if (!span||span.end-span.start<minRun)
      return {...result,reason:'No continuous 10-second segment passed the contact and stability checks.'}
    const peaks=candidates(raw.slice(span.start,span.end),span.start)
    if (!peaks.length) return {...result,reason:'No consistent set of candidate peaks. Timing estimates withheld.'}
    const rr=peaks.slice(1).map((p,i)=>(p-peaks[i])*1000/hz)
    const medianMs=median(rr)
    return {...result,span,peaks,rr,medianMs,bpm:Math.round(60000/medianMs)}
  }
  return {analyze}
})()
if (typeof module!=='undefined') module.exports=PulseECG
