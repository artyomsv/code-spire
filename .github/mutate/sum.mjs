import fs from 'node:fs';
for(const m of fs.readdirSync('.'))for(const task of ['test','kindTest','openClusterTest']){
  const d=`${m}/build/test-results/${task}`;if(!fs.existsSync(d))continue;
  let total=0,skipped=0,failed=0,suites=0;
  for(const f of fs.readdirSync(d).filter(f=>f.endsWith('.xml'))){suites++;
    for(const x of fs.readFileSync(`${d}/${f}`,'utf8').matchAll(/<testcase name="([^"]*)" classname="([^"]*)"[^>]*?(\/>|>([\s\S]*?)<\/testcase>)/g)){
      const body=x[4]??'',name=`${x[2].split('.').pop()}.${x[1]}`;total++;
      if(/<skipped/.test(body)){skipped++;console.log('SKIP',m,name);}
      if(/<failure|<error/.test(body)){failed++;console.log('FAIL',m,name,'::',(body.match(/<(?:failure|error) message="([^"]*)"/)?.[1]??'').replace(/&#10;/g,' ').slice(0,600));}
    }}
  console.log(`COUNT ${m} ${task} suites=${suites} tests=${total} failed=${failed} skipped=${skipped}`);
}
