/* Read-only UI acceptance against an explicitly selected, already running service. */
'use strict';
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const crypto=require('node:crypto');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const refreshOnly=process.argv.includes('--refresh-only');
const base=(process.env.APP_BASE_URL||'').replace(/\/$/,'');
assert.match(base,/^https?:\/\/(127\.0\.0\.1|localhost):\d+$/,'APP_BASE_URL must select the candidate loopback service');
assert.ok(process.env.DEMO_PASSWORD,'Set DEMO_PASSWORD; the script never prints it');
const out=path.resolve(__dirname,'../verification/terra-ui');
fs.mkdirSync(out,{recursive:true});
const report={started_at:new Date().toISOString(),base_url:base,mode:refreshOnly?'refresh-race-only':'full-ui',browser:'Microsoft Edge headless',viewports:[390,768,1440],business_mutations_allowed:false,results:[],errors:[],blocked_requests:[],screenshots:[],coverage:{}};
let browser,currentPage;
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const safeName=value=>value.replace(/[^a-z0-9-]+/gi,'-').slice(0,100);
async function step(name,fn){
 try{const details=await fn();report.results.push({name,status:'passed',...(details?{details}:{})});console.log('PASS '+name);return true;}
 catch(error){report.results.push({name,status:'failed',error:error.message});console.error('FAIL '+name+': '+error.message);if(currentPage&&!currentPage.isClosed())try{await currentPage.screenshot({path:path.join(out,'failure-'+safeName(name)+'.png'),fullPage:true,animations:'disabled'});}catch{}return false;}
}
function skip(name,reason){report.results.push({name,status:'not_exercised',reason});console.log('NOT EXERCISED '+name+': '+reason);}
async function read(page,url){const response=await page.context().request.get(base+url);assert.equal(response.status(),200,url+' returned '+response.status());return response.json();}
async function settled(page,key){
 await page.waitForFunction(expected=>{
  const shell=document.querySelector('.app-shell'),heading=document.querySelector('.page h1');
  return shell&&shell.dataset.page===expected&&heading&&!/正在加载|页面暂时无法打开|合同不存在/.test(heading.textContent);
 },key);
 if(['contracts','my-contracts','tasks','reports'].includes(key))await page.locator(key==='my-contracts'?'#my-contract-results .pagination':'#'+(key==='contracts'?'contract':key)+'-results .pagination').waitFor();
 await pause(80);
}
async function visit(page,hash){await page.goto(base+'/#'+hash);await settled(page,hash.split('/')[0]);}
async function fit(page,label){
 const value=await page.evaluate(()=>{
  const width=document.documentElement.clientWidth,scroll=document.documentElement.scrollWidth;
  return{width,scroll,overflow:scroll-width,offenders:[...document.querySelectorAll('body *')].filter(el=>{const r=el.getBoundingClientRect(),s=getComputedStyle(el);return r.right>width+2&&s.position!=='fixed'&&r.width>0&&!el.closest('.table-wrap,.tabs,.sidebar');}).slice(0,8).map(el=>({tag:el.tagName,class:el.className,right:Math.round(el.getBoundingClientRect().right)}))};
 });
 assert.ok(value.overflow<=1,label+' has full-page horizontal overflow: '+JSON.stringify(value));return value;
}
async function screenshot(page,name){const file=name+'.png';await page.screenshot({path:path.join(out,file),fullPage:true,animations:'disabled'});report.screenshots.push(file);}
function fingerprint(data){
 const view={totals:data.totals,contracts:data.contracts.map(c=>[c.id,c.status,c.version_count,c.updated_at]),reports:data.reports.map(r=>[r.id,r.version_id]),tasks:data.tasks.map(t=>[t.id,t.status,t.assignee_id]),notifications:data.notifications.map(n=>[n.id,n.is_read])};
 return crypto.createHash('sha256').update(JSON.stringify(view)).digest('hex');
}
async function attachGuards(page,role){
 page.on('pageerror',error=>report.errors.push({role,type:'pageerror',message:error.message,url:page.url()}));
 page.on('console',message=>{if(message.type()==='error'&&/Refused|Content Security Policy|CSP/.test(message.text()))report.errors.push({role,type:'console',message:message.text(),url:page.url()});});
 page.on('dialog',dialog=>dialog.dismiss());
 await page.route('**/*',async route=>{
  const request=route.request(),url=new URL(request.url()),method=request.method();
  if(url.origin!==base){report.blocked_requests.push({role,method,url:request.url(),reason:'unexpected external request'});return route.abort();}
  if(!['GET','HEAD','OPTIONS'].includes(method)&&!(['POST'].includes(method)&&['/api/login','/api/logout','/api/drafts/preview'].includes(url.pathname))){
   report.blocked_requests.push({role,method,url:request.url(),reason:'business mutation or model call blocked'});return route.abort();
  }
  return route.continue();
 });
}
async function login(page,role){
 await page.goto(base);await page.locator('#login-form').waitFor();
 await page.locator('#login-username').fill(role);await page.locator('#login-password').fill(process.env.DEMO_PASSWORD);
 await page.locator('#login-form button[type=submit]').click();await settled(page,'dashboard');
}
async function inspectDetails(page,bootstrap){
 const details=[];
 for(const contract of bootstrap.contracts.slice(0,50))details.push(await read(page,'/api/contracts/'+contract.id));
 return details;
}
async function dimensions(page,name){for(const width of report.viewports){await page.setViewportSize({width,height:width===1440?1000:844});await fit(page,name+' '+width+'px');}}
async function visualPair(page,name){await page.setViewportSize({width:1440,height:1000});await fit(page,name+' desktop');await screenshot(page,name+'-desktop');await page.setViewportSize({width:390,height:844});await fit(page,name+' mobile');await screenshot(page,name+'-mobile');await page.setViewportSize({width:1440,height:1000});}
async function refreshNavigationRace(page){
 await visit(page,'dashboard');let release,markHeld,captured=false;
 const gate=new Promise(resolve=>release=resolve),held=new Promise(resolve=>markHeld=resolve);
 const handler=async route=>{if(captured)return route.fallback();captured=true;const response=await route.fetch();markHeld();await gate;await route.fulfill({response});};
 await page.route('**/api/bootstrap',handler);
 try{
  await page.locator('[data-action="refresh-dashboard"]').click();await Promise.race([held,pause(10000).then(()=>{throw new Error('The refresh bootstrap response was not captured');})]);
  await page.locator('.sidebar a[href="#contracts"]').click();await settled(page,'contracts');
  const delayedResponse=page.waitForResponse(response=>new URL(response.url()).pathname==='/api/bootstrap');release();await(await delayedResponse).finished();await pause(120);
  assert.equal(await page.locator('.page h1').innerText(),'合同管理','A delayed dashboard refresh replaced the selected contract-management page');
  assert.equal(await page.locator('#contract-query').count(),1);assert.equal(new URL(page.url()).hash,'#contracts');
  return{delayed_refresh_released_after:'contract-management rendered',final_page:'合同管理'};
 }finally{release();await page.unroute('**/api/bootstrap',handler);}
}
async function inspectRole(role){
 const context=await browser.newContext({viewport:{width:1440,height:1000},timezoneId:'Asia/Shanghai',ignoreHTTPSErrors:true});
 const page=await context.newPage();currentPage=page;page.setDefaultTimeout(15000);await attachGuards(page,role);
 if(!await step(role+' login',()=>login(page,role))){await context.close();return;}
 const before=await read(page,'/api/bootstrap');assert.equal(before.user.username,role);
 if(refreshOnly){
  await step('delayed dashboard refresh does not overwrite navigation',()=>refreshNavigationRace(page));
  await step(role+' business data unchanged',async()=>assert.equal(fingerprint(await read(page,'/api/bootstrap')),fingerprint(before)));
  await step(role+' logout',async()=>{await page.locator('[data-action="logout"]').click();await page.locator('#login-form').waitFor();assert.equal((await context.request.get(base+'/api/me')).status(),401);});
  await context.close();currentPage=null;return;
 }
 const links=await page.locator('.sidebar .nav-item').evaluateAll(items=>items.map(a=>({href:a.getAttribute('href'),label:a.textContent.trim()})));
 report.coverage[role]={navigation:links,contract_count:before.contracts.length,totals:before.totals};
 await step(role+' role navigation',async()=>{assert.equal(links.some(a=>a.href==='#team'),role==='admin');assert.equal(links.some(a=>a.href==='#audit'),role==='admin');assert.equal(await page.locator('[data-action="new-contract"]').count()>0,role!=='reviewer');});
 for(const width of report.viewports){
  await page.setViewportSize({width,height:width===1440?1000:844});
  for(const link of links)await step(role+' navigation '+link.href+' '+width+'px',async()=>{await visit(page,link.href.slice(1));return fit(page,role+' '+link.href+' '+width+'px');});
 }
 await page.setViewportSize({width:1440,height:1000});await visit(page,'dashboard');
 await step(role+' account menu',async()=>{
  await page.locator('[data-action="account-menu"]').click();await page.locator('#account-menu:not([hidden])').waitFor();
  assert.equal(await page.locator('[data-action="account-menu"]').getAttribute('aria-expanded'),'true');
  await page.locator('#account-menu a[href="#my-contracts"]').click();await settled(page,'my-contracts');
  await page.locator('[data-action="account-menu"]').click();await page.locator('#account-menu a[href="#settings"]').click();await settled(page,'settings');
  await page.locator('[data-action="account-menu"]').click();await page.locator('.page h1').click();assert.equal(await page.locator('#account-menu').isHidden(),true);
 });
 await step(role+' mobile navigation',async()=>{await page.setViewportSize({width:390,height:844});await visit(page,'dashboard');await page.locator('button[data-action="menu"]').click();await page.locator('.sidebar.open').waitFor();await page.locator('.sidebar a[href="#contracts"]').click();await settled(page,'contracts');assert.equal(await page.locator('.sidebar.open').count(),0);await fit(page,'mobile navigation');await page.setViewportSize({width:1440,height:1000});});
 await step(role+' contract search and status filter',async()=>{
  await visit(page,'contracts');const term=before.contracts[0]?.title||'TERRA-NO-CONTRACT-EXPECTED';
  const queryResponse=page.waitForResponse(r=>r.url().includes('/api/lists/contracts?')&&new URL(r.url()).searchParams.get('q')===term);
  await page.locator('#contract-query').fill(term);const queried=await(await queryResponse).json();await page.locator('.pagination').filter({hasText:'共 '+queried.total+' 条'}).waitFor();
  if(before.contracts.length)assert.ok(queried.items.some(c=>c.id===before.contracts[0].id));
  await page.locator('[data-action="clear-filters"]').click();await page.waitForFunction(()=>document.querySelector('#contract-query')?.value==='');await page.locator('#contract-results .pagination').waitFor();
  const state=before.contracts[0]?.status||'draft',statusResponse=page.waitForResponse(r=>r.url().includes('/api/lists/contracts?')&&new URL(r.url()).searchParams.get('status')===state);
  await page.locator('#contract-status').selectOption(state);const filtered=await(await statusResponse).json();assert.ok(filtered.items.every(c=>c.status===state));
  await page.locator('[data-action="clear-filters"]').click();await page.waitForFunction(()=>document.querySelector('#contract-query')?.value==='');await page.locator('#contract-results .pagination').waitFor();
  const globalResponse=page.waitForResponse(r=>r.url().includes('/api/lists/contracts?')&&new URL(r.url()).searchParams.get('q')===term);
  await page.locator('.top-search').fill(term);await page.locator('#global-search').press('Enter');const global=await(await globalResponse).json();assert.equal(global.total,queried.total);assert.equal(await page.locator('#contract-query').inputValue(),term);
  return{matching_contracts:queried.total,status:state,filtered_contracts:filtered.total};
 });
 if(role==='demo')await step('dashboard screenshots',async()=>{await visit(page,'dashboard');await visualPair(page,'dashboard');});
 if(role==='demo')await step('delayed dashboard refresh does not overwrite navigation',()=>refreshNavigationRace(page));
 if(role==='reviewer')await step('reviewer drafting remains unavailable',async()=>{await visit(page,'drafts');assert.equal(await page.locator('#draft-form').count(),0);assert.match(await page.locator('.page').innerText(),/只对项目负责人和管理员开放|复核员/);});
 else if(links.some(a=>a.href==='#drafts'))await step(role+' draft preview without saving',async()=>{
  await visit(page,'drafts');await page.locator('#draft-party_a').fill('虚构甲方');await page.locator('#draft-party_b').fill('虚构乙方');await page.locator('#draft-scope').fill('虚构测试服务');
  const response=page.waitForResponse(r=>r.url().endsWith('/api/drafts/preview')&&r.request().method()==='POST');await page.locator('#draft-form button[type=submit]').click();const result=await(await response).json();
  assert.equal(result.template_id,'SERVICE_DEMO_V1');assert.ok(result.missing.length>0);await page.locator('#draft-content').waitFor();assert.equal(await page.locator('#draft-content').inputValue(),result.content);assert.equal(await page.locator('#draft-confirm').isChecked(),false);await dimensions(page,'draft preview');if(role==='demo')await visualPair(page,'drafts');return{template:result.template_id,missing_fields:result.missing};
 });
 const details=await inspectDetails(page,before),selected=details.find(d=>d.reports.length)||details[0],versioned=details.find(d=>d.versions.length>1)||selected;
 const analysed=details.find(d=>d.ai_analyses?.some(a=>a.status==='SUCCEEDED'));
 report.coverage[role].details={inspected:details.length,report_contract:selected?.contract.id,version_contract:versioned?.contract.id,analysis_contract:analysed?.contract.id||null};
 if(selected){
  await step(role+' contract detail report and permission controls',async()=>{
   await visit(page,'contract/'+selected.contract.id);await page.locator('#detail-version').waitFor();const editable=role==='admin'||selected.contract.owner_id===before.user.id;
   assert.equal(await page.locator('[data-action="manage-members"]').count()>0,editable);assert.ok(await page.locator('.paragraph').count()>0);
   const reportVersion=selected.reports[0]?.version_id;if(reportVersion)await page.locator('#detail-version').selectOption(String(reportVersion));
   if(reportVersion)assert.equal(await page.locator('.check').count(),5);await dimensions(page,'contract report');if(role==='demo')await visualPair(page,'report');
   return{editable,checks:await page.locator('.check').count(),versions:selected.versions.length};
  });
  if(role==='admin'||selected.contract.owner_id===before.user.id)await step(role+' contract member dialog read-only',async()=>{
   await page.locator('[data-action="manage-members"]').click();await page.locator('[data-testid="contract-members"]').waitFor();await dimensions(page,'member dialog');await page.locator('[data-action="close-modal"]').first().click();
  });
  await step(role+' version history and comparison',async()=>{
   await visit(page,'contract/'+versioned.contract.id);await page.locator('[data-action="detail-tab"][data-id="versions"]').click();await page.locator('tbody tr').first().waitFor();assert.equal(await page.locator('tbody tr').count(),versioned.versions.length);
   if(versioned.versions.length>1){const historical=versioned.versions.at(-1);await page.locator('#detail-version').selectOption(String(historical.id));assert.equal(await page.locator('#detail-version').inputValue(),String(historical.id));}
   await page.locator('[data-action="detail-tab"][data-id="compare"]').click();
   if(versioned.versions.length>1){await page.locator('#diff-results').waitFor();assert.ok(await page.locator('#diff-results .diff').count()>0);}else assert.match(await page.locator('.page').innerText(),/至少创建两个版本后/);
   await dimensions(page,'version comparison');if(role==='demo')await visualPair(page,'compare');
   return{compared_versions:versioned.versions.length>1?2:1,historical_version_available:versioned.versions.length>1};
  });
 }else skip(role+' detail workflows','No accessible existing contracts; the suite never creates data.');
 if(analysed)await step(role+' existing AI analysis without model calls',async()=>{
  await visit(page,'contract/'+analysed.contract.id);const analysis=analysed.ai_analyses.find(a=>a.status==='SUCCEEDED');await page.locator('#detail-version').selectOption(String(analysis.version_id));
  await page.locator('[data-action="detail-tab"][data-id="assistant"]').click();await page.locator('.ai-fact').nth(7).waitFor();assert.equal(await page.locator('.ai-fact').count(),8);assert.equal(await page.locator('.ai-check').count(),5);
  assert.equal(await page.locator('[data-action="ai-review"]').count()>0,role!=='demo'&&analysis.version_id===analysed.versions[0].id&&!(await read(page,'/api/ai-analyses/'+analysis.id)).adoption&&await page.locator('.ai-candidate').count()>0);
  await page.locator('[data-action="ai-locate"]').first().click();await page.locator('.paragraph.highlight').waitFor();await dimensions(page,'AI analysis');if(role==='demo'||!report.screenshots.includes('assistant-desktop.png'))await visualPair(page,'assistant');
  return{analysis_id:analysis.id,version_id:analysis.version_id,facts:8,checks:5};
 });
 else{
  skip(role+' existing AI analysis','No accessible successful AI analysis in the selected service; no model call was made.');
  if(selected)await step(role+' AI empty state',async()=>{await visit(page,'contract/'+selected.contract.id);const tab=page.locator('[data-action="detail-tab"][data-id="assistant"]');if(!await tab.count())return{assistant_enabled:false};await tab.click();await page.locator('#ai-assistant h2').waitFor();await dimensions(page,'AI empty state');if(role==='demo')await visualPair(page,'assistant-empty');return{assistant_enabled:true,existing_analysis:false};});
 }
 await step(role+' business data unchanged',async()=>assert.equal(fingerprint(await read(page,'/api/bootstrap')),fingerprint(before)));
 await step(role+' logout',async()=>{await page.locator('[data-action="logout"]').click();await page.locator('#login-form').waitFor();assert.equal((await context.request.get(base+'/api/me')).status(),401);});
 await context.close();currentPage=null;
}
(async()=>{
 try{
  browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});
  await step('candidate serves the current workspace UI assets',async()=>{
   const context=await browser.newContext({ignoreHTTPSErrors:true});const assets={};
   try{for(const file of ['app.js','style.css','assistant.js']){const response=await context.request.get(base+'/'+file);assert.equal(response.status(),200);const actual=crypto.createHash('sha256').update(await response.body()).digest('hex'),expected=crypto.createHash('sha256').update(fs.readFileSync(path.resolve(__dirname,'../src/main/resources/static',file))).digest('hex');assert.equal(actual,expected,file+' differs from the current workspace source');assets[file]=actual;}}finally{await context.close();}
   report.asset_sha256=assets;return assets;
  });
  if(report.results.some(r=>r.status==='failed'))throw new Error('Candidate UI assets are stale; no login or workflow checks were attempted.');
  for(const role of refreshOnly?['demo']:['demo','reviewer','admin'])await inspectRole(role);
  await step('no script or CSP errors',async()=>assert.deepEqual(report.errors,[]));
  await step('no external requests, business writes, or model calls',async()=>assert.deepEqual(report.blocked_requests,[]));
 }catch(error){report.results.push({name:'suite execution',status:'failed',error:error.stack});console.error(error);}
 finally{
  if(browser)await browser.close();report.finished_at=new Date().toISOString();report.passed=report.results.filter(r=>r.status==='passed').length;report.failed=report.results.filter(r=>r.status==='failed').length;report.not_exercised=report.results.filter(r=>r.status==='not_exercised').length;report.result=report.failed?'FAIL':report.not_exercised?'PASS_WITH_COVERAGE_GAPS':'PASS';
  fs.writeFileSync(path.join(out,refreshOnly?'refresh-race-result.json':'browser-result.json'),JSON.stringify(report,null,2));console.log(JSON.stringify({result:report.result,passed:report.passed,failed:report.failed,not_exercised:report.not_exercised,screenshots:report.screenshots},null,2));if(report.failed)process.exitCode=1;
 }
})();
