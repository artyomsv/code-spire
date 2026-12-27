// Applies each break alone, runs the concerned tests, and prints one RESULT line for each.
import fs from 'node:fs';import {spawnSync,execSync} from 'node:child_process';import {G} from './mutants.mjs';
const list=G[process.argv[2]];
const out=(id,status,rest)=>console.log(`RESULT ${id} ${status} ${rest??''}`);
function xmls(module){const d=`${module}/build/test-results/test`;return fs.existsSync(d)?fs.readdirSync(d).filter(f=>f.endsWith('.xml')).map(f=>fs.readFileSync(`${d}/${f}`,'utf8')):[];}
// A break of the chart meets its script. Its failed checks are the lines that begin with FAIL.
function script(cmd){const r=spawnSync('bash',['-c',cmd],{encoding:'utf8',maxBuffer:1<<28});const text=r.stdout+r.stderr;const lines=text.split('\n');return {code:r.status,text,failed:lines.filter(l=>/^\s*FAIL/.test(l)).map(l=>l.trim()),total:lines.filter(l=>/^\s*(PASS|FAIL)/.test(l)).length};}
// Gradle could not download a plugin, a dependency or itself: nothing was tested.
const NO_DOWNLOAD=/status code (403|429|5\d\d)|Could not (GET|HEAD) '|Could not resolve all|Plugin \[id: .* was not found|Exception in thread "main" java\.(io|net)/;
const NO_CONTAINER=/ContainerLaunchException|Container startup failed/;
function run(tests,limit=1500){
  const first=runOnce(tests,limit);if(!first.noContainer)return first;
  console.log(`AGAIN a test container did not start: ${first.failed[0]}`);return runOnce(tests,limit);
}
function runOnce(tests,limit){
  if(!tests.startsWith(':'))return script(tests);
  const module=tests.split(':')[1];fs.rmSync(`${module}/build/test-results/test`,{recursive:true,force:true});
  let r;for(let n=1;n<=6;n++){r=spawnSync('bash',['.github/mutate/limited.sh',String(limit),'./gradlew','-I','.github/mutate/started.gradle',...tests.trim().split(/\s+/),'--console=plain'],{encoding:'utf8',maxBuffer:1<<28});if(r.status===0||xmls(module).length||!NO_DOWNLOAD.test(r.stdout+r.stderr))break;console.log(`AGAIN a download failed, try ${n}`);if(n<6)spawnSync('sleep',[String(60*n)]);}
  const text=r.stdout+r.stderr;const failed=[];let total=0,noContainer=false;
  for(const x of xmls(module))for(const m of x.matchAll(/<testcase name="([^"]*)" classname="([^"]*)"[^>]*?(\/>|>([\s\S]*?)<\/testcase>)/g)){total++;const c=m[2].split('.').pop();const skip=/<skipped/.test(m[4]??'');if(skip)console.log(`SKIP ${c}.${m[1]}`);if(/LivenessAfterALeave|DrainRequestRaces|DrainScript|DrainBeforeTheFirstCommand|LateCheckTest|StaleManualFix/.test(m[2]))console.log(`RAN ${c}.${m[1]} ${skip?'skipped':/<failure|<error/.test(m[4]??'')?'failed':'ok'}`);const f=(m[4]??'').match(/<failure message="([^"]*)"/);if((f||/<failure|<error/.test(m[4]??''))&&NO_CONTAINER.test(m[4]))noContainer=true;if(f||/<failure|<error/.test(m[4]??''))failed.push(`${m[2].split('.').pop()}.${m[1]} :: ${(f?.[1]??'').replace(/&#10;/g,' ').slice(0,160)}`);}
  if(r.status===124){
    const at=k=>[...text.matchAll(new RegExp('^(\\S+) > (.*) '+k+'\\s*$','gm'))].map(m=>m[1].split('.').pop()+'.'+m[2]);
    const over=new Set([...at('PASSED'),...at('FAILED'),...at('SKIPPED')]);
    return {code:124,text,failed:at('FAILED').map(f=>f+' :: before the limit'),total:at('STARTED').length,noContainer:false,hangs:at('STARTED').filter(t=>!over.has(t)),last:at('STARTED').at(-1),limit};
  }
  return {code:r.status,text,failed,total,noContainer};
}
// The threads that are in our own code, or that hold up a test.
function dump(id){
  if(!fs.existsSync('dumps'))return;
  for(const f of fs.readdirSync('dumps'))for(const t of fs.readFileSync('dumps/'+f,'utf8').split(/\n\n(?=")/))
    if(t.includes('dev.codespire'))console.log('  DUMP '+id+' '+t.split('\n').slice(0,45).join('\n    '));
}
const report=(id,r)=>{
  if(r.hangs){out(id,'HANGS',`after ${r.limit} s, ${r.failed.length} failed before, last started: ${r.last??'none'}, not ended: ${r.hangs.join(', ')||'none'}`);r.failed.forEach(f=>console.log(`  BY ${id} ${f}`));dump(id);if(!r.last)console.log(r.text.slice(-3000));return;}
  if(/Task :\S*compile\S* FAILED/.test(r.text)){out(id,'INVALID',(r.text.match(/error: .*/g)??[]).join(' | '));return;}
  if(r.noContainer){out(id,'UNCLEAR','a test container did not start, twice');r.failed.forEach(f=>console.log(`  BY ${id} ${f}`));return;}
  if(r.failed.length){out(id,'CAUGHT',`${r.failed.length}/${r.total}`);r.failed.forEach(f=>console.log(`  BY ${id} ${f}`));return;}
  if(r.code===0&&r.total>0){out(id,'SURVIVED',`0/${r.total}`);return;}
  out(id,'UNCLEAR',`code=${r.code} total=${r.total}`);console.log(r.text.slice(-3000));
};
const red=new Set();
for(const tests of new Set(list.map(m=>m.tests))){const r=run(tests);report('BASELINE:'+tests.split(' ')[0]+(tests.includes('--tests')?'':':all'),r);if(r.failed.length||r.code!==0){if(!r.failed.length)console.log(r.text.slice(-6000));red.add(tests);}}
for(const m of list){
  if(!m.edits.length)continue;
  if(red.has(m.tests)){out(m.id,'SKIPPED','red baseline');continue;}
  const before={},bad=[];
  for(let [f,o,n] of m.edits){const s=fs.readFileSync(f,'utf8');before[f]??=s;if(s.includes('\r\n')){o=o.replaceAll('\n','\r\n');n=n.replaceAll('\n','\r\n');}const c=s.split(o).length-1;if(c!==1||o===n){bad.push(`${c} matches in ${f}`);continue;}fs.writeFileSync(f,s.replace(o,()=>n));}
  if(bad.length){out(m.id,'INVALID',bad.join('; '));for(const [f,s] of Object.entries(before))fs.writeFileSync(f,s);continue;}
  console.log(`CHANGED ${m.id} `+execSync('git diff --shortstat').toString().trim());
  let r=run(m.tests,480);
  if(m.all&&r.code===0&&!r.failed.length){console.log(`NEAR TESTS MISSED ${m.id} 0/${r.total}, now the whole module`);r=run(m.all);}
  report(m.id,r);
for(const e of [m.expect??[]].flat())console.log(`EXPECTED ${m.id} ${r.failed.some(f=>f.includes(e)||(m.param?.includes(e)&&f.startsWith(e.split('.')[0]+'.[')))?'seen':'NOT seen'}: ${e}`);
  if(m.count)console.log(`COUNT ${m.id} ${r.failed.length} failed, wanted ${m.count}`);
  for(const [f,s] of Object.entries(before))fs.writeFileSync(f,s);
}
console.log('LEFT ['+execSync('git status --porcelain -uno').toString().trim()+']');

if(red.size)process.exit(1);
