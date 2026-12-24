// Exercise the bundled document offline using a MessageChannel equivalent to the WebView port.
const {chromium}=require('playwright-core');
const fs=require('fs'), assert=require('node:assert/strict');
(async()=>{
 const data=fs.readFileSync(0,'utf8');
 const browser=await chromium.launch({channel:'chrome',headless:true});
 try{
 const page=await browser.newPage({viewport:{width:395,height:730},isMobile:true,hasTouch:true,userAgent:'Mozilla/5.0 (Linux; Android 15; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.0.0 Mobile Safari/537.36'});
 const url=process.env.PANEL_URL;
 assert.equal(url,'https://appassets.androidplatform.net/assets/panel.html');
 await page.route('**/*',r=>r.request().url()===url?r.fulfill({
   contentType:'text/html; charset=utf-8',body:fs.readFileSync('app/src/main/assets/panel.html','utf8')
 }):r.abort());
 page.setDefaultTimeout(9000);
 async function mount(data,zeroViewport=false){
 const response=await page.goto(url);
 assert.equal(response.status(),200);
 assert.equal(page.url(),url);
 if(zeroViewport)await page.addStyleTag({content: '#th-orb-prism-sr{height:0!important} #th-orb-prism-sr .pv3-panel{max-height:0!important}'});
 await page.evaluate(data=>{
   const {port1,port2}=new MessageChannel();
   window.handle=port1;
   window.statuses=[];
   port1.onmessage=e=>{
     if(e.data.startsWith('draft:'))window.draft=JSON.parse(e.data.slice(6));
     else window.statuses.push(e.data);
   };
   window.postMessage(data,location.origin,[port2]);
 },data);
 await page.waitForFunction(()=>window.statuses.some(s=>['visible','empty','scriptError'].includes(s)));
 return page.evaluate(()=>window.statuses);
 }
 const statuses=await mount(data);
 assert.ok(statuses.includes('visible'),statuses);
 assert.equal(page.frames().length,1);
 const frame=page;
 await frame.getByText('GLM模式',{exact:true}).first().waitFor();
 await page.screenshot({path:'build/qa/check.png'});
 assert(await frame.locator('.pv2-orb').count());
 const before=await frame.evaluate(()=>getPreset().prompt_order[0].order.filter(x=>x.enabled).map(x=>x.identifier).join(','));
 await frame.getByText('GLM模式',{exact:true}).first().tap();
 await page.waitForFunction(before=>window.draft?.preset.prompt_order[0].order.filter(x=>x.enabled).map(x=>x.identifier).join(',')!==before && !!window.draft,before);
 const id=JSON.parse(data).preset.prompts[0].identifier;
 await frame.evaluate(async id=>{await updatePresetWith('in_use',p=>{p.prompts.find(x=>x.identifier===id).enabled=true;return p});replaceVariables({written:true},{type:'preset'})},id);
 await page.waitForFunction(()=>window.draft?.vars.preset?.written);
 const saved=await page.evaluate(()=>window.draft);
 assert(saved.preset.prompts.find(x=>x.identifier===id).enabled);
 assert.notEqual(saved.preset.prompt_order[0].order.filter(x=>x.enabled).map(x=>x.identifier).join(','),before);
 const original=JSON.parse(data);
 await page.setViewportSize({width:351,height:702});
 const reloaded=await mount(JSON.stringify({...original,...saved}),true);
 assert(reloaded.includes('visible'));
 const panel=page.locator('.pv3-panel');
 assert((await panel.boundingBox()).height>490);
 await page.getByText('设定',{exact:true}).first().tap();
 await page.getByText('视角',{exact:true}).first().waitFor();
 await page.setViewportSize({width:351,height:430});
 await page.waitForFunction(()=>document.querySelector('.pv3-panel').clientHeight<400);
 assert((await panel.boundingBox()).height>200);
 await page.setViewportSize({width:351,height:702});
 await page.waitForFunction(()=>document.querySelector('.pv3-panel').clientHeight>490);
 await page.waitForFunction(()=>getVariables({type:'preset'}).written===true);
 const html=await mount(JSON.stringify({...original,script:{html:"<button id='check'>保存</button>"}}));
 assert(html.includes('visible'));
 const delayed=await mount(JSON.stringify({...original,script:{code:"setTimeout(()=>document.body.innerHTML='<button>Ready</button>',850)"}}));
 assert(delayed.includes('visible'));
 const empty=await mount(JSON.stringify({...original,script:{code:"void 0"}}));
 assert(empty.includes('empty'));
 process.stdout.write(JSON.stringify(saved));
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
