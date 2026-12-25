// Repeats one unstable test class beside CPU load, and keeps each round's durations and CheckRead warnings.
import fs from 'node:fs';import {spawn,spawnSync} from 'node:child_process';
const ROUNDS=25,BUDGET_MS=35*60_000,STALL_S=15,CLASS='WorkReviewRecheckIT';
const began=Date.now(),left=()=>BUDGET_MS-(Date.now()-began);
const DIR='spire-orchestrator/build/test-results/test';
function gradle(...args){
  for(;;){
    const r=spawnSync('timeout',['-k','15',String(Math.max(30,Math.floor(left()/1000))),'./gradlew',...args,'--console=plain'],{encoding:'utf8',maxBuffer:1<<28});
    const text=(r.stdout??'')+(r.stderr??'');
    if(!/status code 429/.test(text)||left()<150_000)return {code:r.status,text};
    console.log('AGAIN 429');spawnSync('sleep',['60']);
  }
}
const compiled=gradle(':spire-orchestrator:testClasses');
if(compiled.code!==0){console.log(compiled.text.slice(-6000));console.log('NO RESULT: compile failed');process.exit(1);}
const load=[1,2].map(()=>spawn('sh',['-c','while :; do :; done'],{stdio:'ignore'}));
const rounds=[];let longest=0;
for(let n=1;n<=ROUNDS&&left()>Math.max(90_000,longest*1.2);n++){
  fs.rmSync(DIR,{recursive:true,force:true});
  const t0=Date.now(),r=gradle(':spire-orchestrator:test','--rerun','--tests','*.'+CLASS);
  longest=Math.max(longest,Date.now()-t0);
  const tests=[],warns=[];
  for(const f of fs.existsSync(DIR)?fs.readdirSync(DIR).filter(f=>f.endsWith('.xml')):[]){
    const x=fs.readFileSync(`${DIR}/${f}`,'utf8');
    fs.mkdirSync('rounds',{recursive:true});fs.writeFileSync(`rounds/${String(n).padStart(2,'0')}-${f}`,x);
    for(const m of x.matchAll(/<testcase name="([^"]*)"[^>]*? time="([^"]*)"[^>]*?(?:\/>|>([\s\S]*?)<\/testcase>)/g)){
      const why=/<(?:failure|error)[^>]*? message="([^"]*)"/.exec(m[3]??'');
      tests.push({name:m[1],s:Number(m[2]),red:/<failure|<error/.test(m[3]??''),why:(why?.[1]??'').replace(/&#10;/g,' ').slice(0,300)});
    }
    for(const line of x.split('\n'))if(line.includes('failed checks: the read of'))warns.push(line.replace(/\x1b\[[0-9;]*m/g,'').trim());
  }
  const state=!tests.length?'NO RESULT':tests.some(t=>t.red)||r.code!==0?'RED':'GREEN';
  const stalls=tests.filter(t=>t.s>STALL_S);
  rounds.push({n,state,tests,warns,stalls});
  console.log(`ROUND ${n} ${state} code=${r.code} tests=${tests.length} round=${Math.round((Date.now()-t0)/1000)}s stalls=${stalls.length} warnings=${warns.length}`);
  for(const t of tests)console.log(`  TIME ${n} ${t.s.toFixed(1)}s ${t.name}${t.red?' RED :: '+t.why:''}`);
  for(const w of warns)console.log(`  WARN ${n} ${w}`);
  if(state==='NO RESULT')console.log(r.text.slice(-2500));
}
load.forEach(l=>l.kill('SIGKILL'));
const count=s=>rounds.filter(r=>r.state===s).length;
const lines=[`SUMMARY rounds=${rounds.length} of ${ROUNDS} green=${count('GREEN')} red=${count('RED')} noresult=${count('NO RESULT')}`];
const slow={};for(const r of rounds)for(const t of r.tests)slow[t.name]=Math.max(slow[t.name]??0,t.s);
for(const [name,s] of Object.entries(slow))lines.push(`SUMMARY slowest ${s.toFixed(1)}s ${name}`);
for(const r of rounds)for(const t of r.stalls)lines.push(`SUMMARY STALL round ${r.n} ${t.s.toFixed(1)}s ${t.name} ${t.red?'red':'green'}`);
const reads={};for(const r of rounds)for(const w of r.warns){const k=w.replace(/^.*?failed checks/,'failed checks').replace(/after \d+ ms/,'after N ms');reads[k]=(reads[k]??0)+1;}
for(const [k,c] of Object.entries(reads))lines.push(`SUMMARY WARN x${c} ${k}`);
lines.push(`SUMMARY stalls=${rounds.reduce((a,r)=>a+r.stalls.length,0)} warnings=${rounds.reduce((a,r)=>a+r.warns.length,0)}`);
console.log(lines.join('\n'));
if(process.env.GITHUB_STEP_SUMMARY)fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY,'```\n'+lines.join('\n')+'\n```\n');
// A red round is a finding, not a fault of this job.
process.exit(rounds.length&&count('NO RESULT')<rounds.length?0:1);
