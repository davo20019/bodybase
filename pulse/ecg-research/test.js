// SPDX-License-Identifier: MIT
const assert = require('node:assert/strict')
const {analyze} = require('./analysis')
function signal({sign=1,period=400,on=()=>true,seed=6,noise=.015,flat=false}={}) {
  const rows=[]
  for(let i=0;i<14500;i++){
    const j=Math.floor(i/10)
    const k=i%period-period/2
    seed=(1664525*seed+1013904223)>>>0
    const value=flat?0:sign*(.62*Math.exp(-k*k/70)-.23*Math.exp(-((k-12)**2)/60)+
       .14*Math.exp(-((k-115)**2)/1000))
    const drift=flat?0:.12*Math.sin(i/410)
    rows.push([100+j*20,0,175+drift+value+noise*(seed/2**32-.5),i%10?-1:j%256,i%10?-1:on(i)?0:5])
  }
  return rows
}
for(const period of [250,400,500,600]){
  for(const sign of [1,-1]){
    const rows=signal({sign,period})
    const a=analyze(rows)
    assert.equal(a.breaks,0)
    assert.equal(a.medianMs,period*2)
    assert.equal(a.bpm,Math.round(30000/period))
    assert(a.peaks.every(i=>Math.abs(i%period-period/2)<=2))
    assert(a.rr.every(ms=>Math.abs(ms-2*period)<=4))
    assert.equal(a.raw[500],rows[500][2])
  }
}
const brief=analyze(signal({on:i=>i>=10&&i<360}))
assert.equal(brief.contact,350)
assert.equal(brief.bpm,null)
assert.equal(brief.filtered[360],null)
const split=analyze(signal({on:i=>i<6100||i>=7000}))
assert(split.peaks.every(i=>i>7000))
assert.equal(split.bpm,75)
for(const noise of [0,.2])assert.equal(analyze(signal({flat:true,noise})).bpm,null)
const dropout=signal()
dropout.splice(4500,10)
assert.equal(analyze(dropout).breaks,1)
assert.equal(analyze(dropout).bpm,null)
dropout.pop()
assert.throws(()=>analyze(dropout))
const wrong=signal()
wrong[101][4]=0
assert.throws(()=>analyze(wrong))
wrong[101][4]=-1
wrong[231][2]=NaN
assert.throws(()=>analyze(wrong))
console.log('ECG simulation checks passed')
