// Breaks of the chart, each alone, against render.sh. The unbroken chart is first.
import fs from 'node:fs';import {spawnSync} from 'node:child_process';import {G} from './mutants.mjs';
const run=id=>{const r=spawnSync('bash',['deploy/helm/spire/tests/render.sh'],{encoding:'utf8',maxBuffer:1<<28}),text=r.stdout+r.stderr;
  const bad=text.split('\n').filter(l=>/^\s*FAIL /.test(l)),ok=(text.match(/^\s*PASS /gm)??[]).length;
  console.log(`RESULT ${id} ${bad.length?'CAUGHT':r.status===0&&ok?'SURVIVED':'UNCLEAR code='+r.status} ${bad.length}/${ok+bad.length}`);
  for(const l of bad.slice(0,8))console.log(`  BY ${id} ${l.trim().slice(0,300)}`);
  if(!bad.length&&r.status!==0)console.log(text.slice(-3000));return bad.length||r.status;};
if(run('BASELINE:chart'))process.exit(1);
for(const m of G.chart){const keep=[];for(const [f,o,n] of m.edits){const s=fs.readFileSync(f,'utf8');if(s.split(o).length!==2)throw new Error(m.id);keep.push([f,s]);fs.writeFileSync(f,s.replace(o,()=>n));}
  run(m.id);for(const [f,s] of keep)fs.writeFileSync(f,s);}
