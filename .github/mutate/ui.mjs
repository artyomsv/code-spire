// Breaks of the dashboard, each alone, with the one test file that covers it. The unbroken code is first.
import fs from 'node:fs';import {spawnSync} from 'node:child_process';import {G} from './mutants.mjs';
const run=id=>{const r=spawnSync('npx',['vitest','run','src/components/work-items/DeliveryEvidence.test.tsx','--reporter=json','--outputFile=/tmp/ui.json'],{cwd:'spire-ui',encoding:'utf8'});
  let j;try{j=JSON.parse(fs.readFileSync('/tmp/ui.json','utf8'));}catch{console.log(`RESULT ${id} UNCLEAR ${r.stdout}${r.stderr}`);return 1;}fs.rmSync('/tmp/ui.json');
  const all=j.testResults.flatMap(f=>f.assertionResults),bad=all.filter(t=>t.status==='failed');
  console.log(`RESULT ${id} ${bad.length?'CAUGHT':all.length&&r.status===0?'SURVIVED':'UNCLEAR'} ${bad.length}/${all.length}`);
  for(const t of bad)console.log(`  BY ${id} ${t.title} :: ${(t.failureMessages[0]??'').slice(0,200).replace(/\n/g,' ')}`);return bad.length||r.status;};
if(run('BASELINE:ui'))process.exit(1);
for(const m of G.ui){const [f,o,n]=m.edits[0],s=fs.readFileSync(f,'utf8');if(s.split(o).length!==2)throw m.id;fs.writeFileSync(f,s.replace(o,()=>n));run(m.id);fs.writeFileSync(f,s);}
