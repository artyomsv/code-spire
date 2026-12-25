// Applies each break alone, runs the concerned tests, and prints one RESULT line for each.
import fs from 'node:fs';import {spawnSync,execSync} from 'node:child_process';import {G} from './mutants.mjs';
const list=G[process.argv[2]];
const out=(id,status,rest)=>console.log(`RESULT ${id} ${status} ${rest??''}`);
function xmls(module){const d=`${module}/build/test-results/test`;return fs.existsSync(d)?fs.readdirSync(d).filter(f=>f.endsWith('.xml')).map(f=>fs.readFileSync(`${d}/${f}`,'utf8')):[];}
function run(tests){
  const module=tests.split(':')[1];fs.rmSync(`${module}/build/test-results/test`,{recursive:true,force:true});
  let r;for(let n=1;n<=3;n++){r=spawnSync('timeout',['-k','20',tests.includes('--tests')?'1800':'3000','./gradlew',...tests.trim().split(/\s+/),'--console=plain'],{encoding:'utf8',maxBuffer:1<<28});if(!/status code 429/.test(r.stdout+r.stderr))break;console.log('AGAIN 429');spawnSync('sleep',['90']);}
  const text=r.stdout+r.stderr;const failed=[];let total=0;
  for(const x of xmls(module)){const u=/<testsuite name="([^"]*)"[^>]*? time="([^"]*)"/.exec(x);if(u)console.log(`TOOK ${u[2]}s ${u[1].split('.').pop()}`);}
  for(const x of xmls(module))for(const m of x.matchAll(/<testcase name="([^"]*)" classname="([^"]*)"[^>]*?(\/>|>([\s\S]*?)<\/testcase>)/g)){total++;const c=m[2].split('.').pop();const skip=/<skipped/.test(m[4]??'');if(skip)console.log(`SKIP ${c}.${m[1]}`);if(/LivenessAfterALeave|DrainRequestRaces|DrainScript|DrainBeforeTheFirstCommand|LateCheckTest|StaleManualFix/.test(m[2]))console.log(`RAN ${c}.${m[1]} ${skip?'skipped':/<failure|<error/.test(m[4]??'')?'failed':'ok'}`);const f=(m[4]??'').match(/<failure message="([^"]*)"/);if(f||/<failure|<error/.test(m[4]??''))failed.push(`${m[2].split('.').pop()}.${m[1]} :: ${(f?.[1]??'').replace(/&#10;/g,' ').slice(0,160)}`);}
  return {code:r.status,text,failed,total};
}
const report=(id,r)=>{
  if(/Task :\S*compile\S* FAILED/.test(r.text)){out(id,'INVALID',(r.text.match(/error: .*/g)??[]).join(' | '));return;}
  if(r.failed.length){out(id,'CAUGHT',`${r.failed.length}/${r.total}`);r.failed.forEach(f=>console.log(`  BY ${id} ${f}`));return;}
  if(r.code===0&&r.total>0){out(id,'SURVIVED',`0/${r.total}`);return;}
  out(id,'UNCLEAR',`code=${r.code} total=${r.total}`);console.log(r.text.slice(-3000));
};
const red=new Set();
for(const tests of new Set(list.map(m=>m.tests))){const r=run(tests);report('BASELINE:'+tests.split(' ')[0]+(tests.includes('--tests')?'':':all'),r);if(r.failed.length||r.code!==0){if(!r.failed.length)console.log(r.text.slice(-6000));red.add(tests);}}
for(const m of list){
  if(!m.edits.length)continue;
  if(red.has(m.tests)){out(m.id,'SKIPPED','red baseline');continue;}
  const before={};
  for(const [f,o,n] of m.edits){before[f]??=fs.readFileSync(f,'utf8');const s=fs.readFileSync(f,'utf8');if(s.split(o).length!==2)throw new Error('COUNT '+m.id);fs.writeFileSync(f,s.replace(o,()=>n));}
  report(m.id,run(m.tests));
  for(const [f,s] of Object.entries(before))fs.writeFileSync(f,s);
}
console.log('LEFT ['+execSync('git status --porcelain -uno').toString().trim()+']');

if(red.size)process.exit(1);
