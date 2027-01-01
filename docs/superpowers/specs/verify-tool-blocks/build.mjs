import fs from 'node:fs'; const [,,css,dir,out]=process.argv; const r=f=>fs.readFileSync(f,'utf8');
fs.writeFileSync(out,`<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Verify tools mock</title>
<meta name="claude:search" content="Clickable mock of four app screens for choosing build tools per check command, saving an image registry login, approving a plan and reading the verify result. Switch screens and states with the buttons at the top. All data is example data.">
<style>${r(css)}\n${r(dir+'/extra.css')}</style></head><body>${r(dir+'/body.html')}</body></html>`);
