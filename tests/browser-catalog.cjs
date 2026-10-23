/* A1 acceptance: real Java/MySQL pages, delayed responses, no external model. */
'use strict';
const fs=require('node:fs');
const path=require('node:path');
const {spawn,spawnSync}=require('node:child_process');
const assert=require('node:assert/strict');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const prefix=process.env.BROWSER_EVIDENCE_PREFIX||'phase6-a1';assert.match(prefix,/^phase[0-9]+(?:-[a-z0-9]+)*$/);
const root=path.resolve(__dirname,'..'),out=path.join(root,'verification',prefix);
assert.equal(process.env.RUN_BROWSER_TESTS,'true','Explicit test reset opt-in required');
const db=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(\d+)\/zhishen_test(?:\?.*)?$/);
assert.ok(db,'Only local zhishen_test is allowed');
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD,'Database credentials required');
fs.mkdirSync(out,{recursive:true});
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','review_requests','favorites','audit','sessions','notifications','comments','tasks','reports','versions','contracts','projects','users'];
const sql=tables.map(t=>'DELETE FROM '+t+';'+(['review_worker_health','model_cost_ledger','model_daily_usage','favorites','sessions'].includes(t)?'':'ALTER TABLE '+t+' AUTO_INCREMENT=1;')).join('\n');
const reset=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h',db[1],'-P',db[2],'-u',process.env.DB_USER,'zhishen_test'],{input:sql,encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});
assert.equal(reset.status,0,'Isolated test schema reset failed');
const log=fs.createWriteStream(path.join(out,'server.log'));
const server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',path.join(root,'target','contract-site-6.0.0.jar')],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,REVIEW_PROVIDER:'mock',REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',MODEL_COST_ENABLED:'false',MODEL_API_KEY:'',DEEPSEEK_API_KEY:'',DEMO_ENABLED:'true',DEMO_PASSWORD:'Demo2026!!',SERVER_PORT:'0'}});
server.stdout.pipe(log);server.stderr.pipe(log);
const results=[],errors=[];
let browser,page,failure,base;
const released=[];
async function bounded(promise,label){
 let timer;
 try{return await Promise.race([promise,new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error(label+' timeout')),15000);})]);}
 finally{clearTimeout(timer);}
}
async function step(name,fn){await fn();results.push({name,status:'passed'});console.log('PASS '+name);}
async function pagination(type,total,current,pages){
 const id=type==='contracts'?'contract-results':type+'-results';
 await page.locator('#'+id+' .pagination').filter({hasText:`共 ${total} 条 · 第 ${current} / ${pages} 页`}).waitFor();
}
async function navigate(type){await page.goto(base+'/#'+type);await page.locator('#'+(type==='contracts'?'contract-results':type+'-results')+' .pagination').waitFor();}
async function search(type,value,total,current=1,pages=Math.max(1,Math.ceil(total/8))){
 await page.locator('#'+(type==='contracts'?'contract':type)+'-query').fill(value);
 await pagination(type,total,current,pages);
}
async function api(method,url,data){
 const me=await (await page.request.get(base+'/api/me')).json();
 const r=await page.request.fetch(base+url,{method,data,headers:{'X-CSRF-Token':me.csrf}});
 assert.equal(r.status(),200,method+' '+url);
 return r.json();
}
async function holdNext(type,params,fail=false){
 let arrive,release,finished;
 const arrived=new Promise(resolve=>arrive=resolve),gate=new Promise(resolve=>release=resolve),done=new Promise(resolve=>finished=resolve);
 released.push(release);
 const handler=async route=>{
  const url=new URL(route.request().url());
  if(!Object.entries(params).every(([k,v])=>url.searchParams.get(k)===v))return route.continue();
  const response=await route.fetch();
  arrive();await gate;
  try{if(fail)await route.fulfill({status:500,contentType:'application/json',body:JSON.stringify({error:{message:'Delayed test error'}})});else await route.fulfill({response});}
  finally{finished();}
 };
 await page.route('**/api/lists/'+type+'?*',handler);
 return {arrived:()=>bounded(arrived,'Delayed request'),release:async()=>{
  const response=page.waitForResponse(r=>{const u=new URL(r.url());return u.pathname==='/api/lists/'+type&&Object.entries(params).every(([k,v])=>u.searchParams.get(k)===v);});
  release();await bounded(done,'Delayed response');await (await response).finished();
  await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
  await page.unroute('**/api/lists/'+type+'?*',handler);
 }};
}
(async()=>{
 try{
  base=await new Promise((resolve,reject)=>{
   let text='';const timer=setTimeout(()=>reject(new Error('Java startup timeout')),60000);
   server.stdout.on('data',data=>{text+=data;const m=text.match(/Tomcat started on port (\d+)/);if(m){clearTimeout(timer);resolve('http://127.0.0.1:'+m[1]);}});
   server.on('error',reject);server.on('exit',code=>reject(new Error('Java exited '+code)));
  });
  browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});
  const context=await browser.newContext({viewport:{width:1440,height:1080},timezoneId:'Asia/Shanghai'});
  page=await context.newPage();page.setDefaultTimeout(15000);
  page.on('pageerror',error=>errors.push(error.message));
  page.on('console',message=>{if(message.type()==='error'&&/Refused|Content Security Policy/.test(message.text()))errors.push(message.text());});
  await page.goto(base);await page.locator('#login-username').fill('demo');await page.locator('#login-password').fill('Demo2026!!');
  await page.locator('#login-form button[type=submit]').click();await page.locator('.stats').waitFor();
  const fixtures=[];let pid;
  await step('Create 17 fictional contracts, reports and pending tasks through HTTP',async()=>{
   const bootstrap=await api('GET','/api/bootstrap');pid=(await api('POST','/api/projects',{name:'A1 Browser Project'})).id;
   for(let i=0;i<17;i++){
    const cid=(await api('POST','/api/contracts',{title:'A1 Contract '+String(i).padStart(2,'0'),category:'其他',project_id:pid,content:bootstrap.templates[0].content})).id;
    await api('POST','/api/contracts/'+cid+'/review',{});
    await api('POST','/api/contracts/'+cid+'/tasks',{title:'A1 Task '+String(i).padStart(2,'0'),assignee_id:3,due_date:'2099-01-01'});
    const detail=await api('GET','/api/contracts/'+cid);fixtures.push({cid,tid:detail.tasks[0].id});
   }
  });
  for(const type of ['contracts','tasks','reports']){
   await step(type+': first, middle, last pages and stable order',async()=>{
    await navigate(type);await search(type,'A1',17);
    if(type==='contracts')await page.locator('#contract-sort').selectOption('created');
    else await page.locator(`[data-list="${type}"][data-filter="sort"]`).selectOption('created');
    const action=type==='contracts'?'page':'list';
    assert.equal(await page.locator(`[data-action="${action}-prev"]`).isDisabled(),true);
    await page.locator(`[data-action="${action}-next"]`).click();await pagination(type,17,2,3);
    await page.locator(`[data-action="${action}-next"]`).click();await pagination(type,17,3,3);
    assert.equal(await page.locator(`[data-action="${action}-next"]`).isDisabled(),true);
    await page.locator(`[data-action="${action}-prev"]`).click();await pagination(type,17,2,3);
   });
  }
  await step('Task project/status/search/due sorting and keyboard controls',async()=>{
   await navigate('tasks');await search('tasks','A1',17);
   await page.locator('[data-list="tasks"][data-filter="project_id"]').selectOption(String(pid));
   await page.locator('[data-list="tasks"][data-filter="sort"]').selectOption('due');
   const response=page.waitForResponse(r=>r.url().includes('/api/lists/tasks?')&&new URL(r.url()).searchParams.get('direction')==='asc');
   await page.locator('[data-list="tasks"][data-filter="direction"]').selectOption('asc');assert.equal((await response).status(),200);
   await page.locator('.task-card').filter({hasText:'A1 Task 00'}).waitFor();
   await page.locator('[data-action="task-filter"][data-id="cancelled"]').click();await pagination('tasks',0,1,1);
   await page.locator('[data-action="task-filter"][data-id="all"]').click();await pagination('tasks',17,1,3);
   await page.locator('#tasks-query').focus();await page.locator('#tasks-query').press('Control+A');await page.locator('#tasks-query').pressSequentially('A1 Contract 03');
   await pagination('tasks',1,1,1);assert.match(await page.locator('.task-card h3').innerText(),/A1 Task 03/);
   assert.equal(await page.locator('#tasks-query').evaluate(el=>document.activeElement===el),true);
   await page.locator('[data-action="clear-list-filters"]').click();await pagination('tasks',18,1,3);
  });
  await step('Report source/project/search/title sorting and empty results',async()=>{
   await navigate('reports');await search('reports','A1',17);
   await page.locator('[data-list="reports"][data-filter="project_id"]').selectOption(String(pid));
   await page.locator('[data-list="reports"][data-filter="status"]').selectOption('http');await pagination('reports',0,1,1);
   await page.locator('[data-list="reports"][data-filter="status"]').selectOption('mock');await pagination('reports',17,1,3);
   await page.locator('[data-list="reports"][data-filter="sort"]').selectOption('title');
   await page.locator('[data-list="reports"][data-filter="direction"]').selectOption('asc');
   await page.locator('#reports-results h3').filter({hasText:'A1 Contract 00'}).waitFor();
   await search('reports','missing-report',0);await page.locator('#reports-results .empty').waitFor();
   await page.locator('[data-action="clear-list-filters"]').click();await pagination('reports',20,1,3);
  });
  for(const type of ['contracts','tasks','reports']){
   await step(type+': delayed old search cannot replace newer results',async()=>{
    await navigate(type);await search(type,'baseline-no-match',0);
    const delayed=await holdNext(type,{q:'A1'});
    await page.locator('#'+(type==='contracts'?'contract':type)+'-query').fill('A1');await delayed.arrived();
    await search(type,'A1 Contract 03',1);await delayed.release();
    await pagination(type,1,1,1);
   });
  }
  await step('Delayed task response after navigation cannot corrupt report state',async()=>{
   await navigate('tasks');await search('tasks','baseline-no-match',0);
   const delayed=await holdNext('tasks',{q:'A1'});
   await page.locator('#tasks-query').fill('A1');await delayed.arrived();
   await navigate('reports');await search('reports','A1',17);
   await delayed.release();
   await page.locator('[data-action="list-next"]').click();await pagination('reports',17,2,3);
   await page.locator('#reports-results h3').first().waitFor();
   assert.equal(await page.locator('.task-card').count(),0);
  });
  await step('Delayed failure after navigation cannot replace page or show stale toast',async()=>{
   await navigate('tasks');await search('tasks','baseline-no-match',0);
   const delayed=await holdNext('tasks',{q:'A1'},true);
   await page.locator('#tasks-query').fill('A1');await delayed.arrived();
   await navigate('reports');await search('reports','A1',17);
   await delayed.release();await pagination('reports',17,1,3);
   assert.equal(await page.locator('#toast.show').filter({hasText:'Delayed test error'}).count(),0);
  });
  await step('Delete last contract on page three and retreat to page two',async()=>{
   const oldest=fixtures[0];await api('POST','/api/tasks/'+oldest.tid+'/cancel',{reason:'A1 page retreat fixture'});
   await navigate('contracts');await search('contracts','A1',17);
   await page.locator('#contract-sort').selectOption('created');
   await page.locator('[data-action="page-next"]').click();await pagination('contracts',17,2,3);
   await page.locator('[data-action="page-next"]').click();await pagination('contracts',17,3,3);
   await page.locator('#contract-results a.file-name').click();await page.locator('[data-action="delete-contract"]').waitFor();
   page.once('dialog',dialog=>dialog.accept());await page.locator('[data-action="delete-contract"]').click();
   await pagination('contracts',16,2,2);
  });
  await step('Task and report controls fit desktop and 390px mobile',async()=>{
   for(const type of ['tasks','reports']){
    await page.setViewportSize({width:1440,height:1080});await navigate(type);await search(type,'A1',16);
    await page.locator('#toast.show').waitFor({state:'hidden'});
    await page.screenshot({path:path.join(out,type+'-desktop.png'),fullPage:true});
    await page.setViewportSize({width:390,height:844});
    await page.waitForFunction(()=>document.querySelector('.sidebar').getBoundingClientRect().right<=0);
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
    assert.equal(await page.locator('.list-toolbar').evaluate(el=>Array.from(el.children).every(child=>{const r=child.getBoundingClientRect();return r.left>=0&&r.right<=innerWidth&&r.width>0;})),true);
    for(const control of await page.locator('.list-toolbar input,.list-toolbar select,.list-toolbar button').all()){
     await control.scrollIntoViewIfNeeded();
     assert.equal(await control.evaluate(el=>{const r=el.getBoundingClientRect();return el.contains(document.elementFromPoint(r.left+r.width/2,r.top+r.height/2));}),true);
    }
    await page.evaluate(()=>window.scrollTo(0,0));
    await page.screenshot({path:path.join(out,type+'-mobile.png'),fullPage:true});
   }
  });
  await step('No JavaScript exceptions or CSP violations',async()=>assert.deepEqual(errors,[]));
 }catch(error){failure=error.stack;console.error(error);process.exitCode=1;}
 finally{
  for(const release of released)release();
  if(browser)await browser.close();
  if(server.exitCode===null){await new Promise(resolve=>{server.once('exit',resolve);server.kill();});}
  const git=spawnSync(process.env.GIT_BIN||'git',['rev-parse','HEAD'],{cwd:root,encoding:'utf8',windowsHide:true});
  fs.writeFileSync(path.join(out,'browser-tests.json'),JSON.stringify({date:new Date().toISOString(),baseCommit:git.status===0?git.stdout.trim():null,source:'working-tree',database:'zhishen_test',provider:'mock',realProviderCalls:0,browser:'Microsoft Edge headless',passed:results.length,results,errors,...(failure?{failure}:{})},null,2));
 }
})();
