/* Fictional pilot only. The supplier is an in-process loopback HTTP fixture. */
const fs=require('node:fs');
const path=require('node:path');
const http=require('node:http');
const {spawn,spawnSync}=require('node:child_process');
const {createHash}=require('node:crypto');
const assert=require('node:assert/strict');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const root=path.resolve(__dirname,'..');
assert.equal(process.env.RUN_BROWSER_TESTS,'true');
const testDatabase=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(13316|13317)\/zhishen_test(?:\?.*)?$/);assert.ok(testDatabase);
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD);
const artifact=path.resolve(process.env.APP_JAR||path.join(root,'target/contract-site-6.0.0.jar'));
const evidenceDirectory=process.env.AI_EVIDENCE_DIRECTORY||'p5-approval';assert.match(evidenceDirectory,/^(?:p[0-9](?:-[a-z0-9]+)*|ai-assistant)$/);
const out=path.join(root,'verification',evidenceDirectory);fs.mkdirSync(out,{recursive:true});
const run=fs.mkdtempSync(path.join(root,'.runtime/pilot-ai-'));
const approvalFile=path.join(run,'approval.json');
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage',
 'favorites','audit','sessions','notifications','comments','task_events','contract_members','tasks','review_requests',
 'reports','contract_files','versions','contracts','projects','user_invitations','users','pilot_instance'];
function reset(){
 const result=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h',testDatabase[1],'-P',testDatabase[2],'-u',process.env.DB_USER,'zhishen_test'],{
  input:tables.map(table=>'DELETE FROM '+table+';').join('\n'),encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});
 assert.equal(result.status,0,'Isolated test schema reset failed: '+(result.stderr||result.error));
}
const sample=Object.values(JSON.parse(fs.readFileSync(path.join(root,'src/main/resources/fixtures/mock-fixtures.json'),'utf8'))).find(row=>row.sample_id==='A');
let calls=0,app,browser,prepared=false;const errors=[],steps=[];
const supplier=http.createServer((req,res)=>{let body='';req.on('data',part=>body+=part);req.on('end',()=>{
 calls++;const payload=JSON.parse(body);assert.equal(payload.model,'test-model');
 assert.deepEqual(JSON.parse(payload.messages[1].content).contract_paragraphs.map(row=>row.text),sample.paragraphs);
 res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify({model:'test-model',choices:[{finish_reason:'stop',message:{content:JSON.stringify(sample.model_output)}}],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}}));
});});
async function step(name,fn){await fn();steps.push(name);console.log('PASS '+name);}
async function stop(child){if(!child||child.exitCode!==null)return;await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('JVM shutdown timeout')),10000);child.once('exit',()=>{clearTimeout(timer);resolve();});child.kill();});}
(async()=>{try{
 reset();prepared=true;await new Promise(resolve=>supplier.listen(0,'127.0.0.1',resolve));
 const endpoint='http://127.0.0.1:'+supplier.address().port+'/chat/completions';
 const approval={format_version:1,environment:'synthetic-test',state:'approved',approval_reference:'DEMO-APPROVAL-001',client_id:'client-a',contract_category:'技术服务',provider:'http-compatible',endpoint,model:'test-model',prompt_version:'contract-review-v1',policy_version:'v4.0',approved_by:'DEMO-OPERATOR',approved_at:new Date(Date.now()-60000).toISOString(),expires_at:new Date(Date.now()+3600000).toISOString(),supplier_terms_reference:'DEMO-TERMS-001',data_authorization_reference:'DEMO-AUTH-001',quality_acceptance_reference:'DEMO-QUALITY-001',cost_approval_reference:'DEMO-COST-001'};
 fs.writeFileSync(approvalFile,JSON.stringify(approval));const digest=createHash('sha256').update(fs.readFileSync(approvalFile)).digest('hex');
 app=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',artifact],{cwd:root,windowsHide:true,env:{...process.env,
  DB_URL:process.env.TEST_DB_URL,SERVER_PORT:'0',APP_PILOT_ENABLED:'true',APP_PILOT_CLIENT_ID:'client-a',APP_PILOT_ADMIN_USERNAME:'pilot_admin',APP_PILOT_ADMIN_PASSWORD:'PilotTest2026!!',APP_PILOT_CONTRACT_CATEGORY:'技术服务',DEMO_ENABLED:'false',APP_PUBLIC_ORIGIN:'',SESSION_SECURE:'false',
  APP_PILOT_REVIEW_ENABLED:'true',APP_PILOT_REVIEW_APPROVAL_FILE:approvalFile,APP_PILOT_REVIEW_APPROVAL_SHA256:digest,
  APP_PILOT_MODEL_JOURNAL:path.join(run,'model-events.jsonl'),
  REVIEW_PROVIDER:'http',REVIEW_EXTERNAL_ENABLED:'true',MODEL_ENDPOINT:endpoint,MODEL_NAME:'test-model',MODEL_API_KEY:'synthetic-key',DEEPSEEK_API_KEY:'',MODEL_ALLOW_LOCAL_HTTP:'true',REVIEW_ASYNC_ENABLED:'true',REVIEW_WORKER_ENABLED:'true',MODEL_COST_ENABLED:'true',MODEL_INPUT_PRICE_PER_MILLION:'1',MODEL_OUTPUT_PRICE_PER_MILLION:'2'}});
 const log=fs.createWriteStream(path.join(run,'server.log'));app.stdout.pipe(log);app.stderr.pipe(log);
 const port=await new Promise((resolve,reject)=>{let output='';const timer=setTimeout(()=>reject(new Error('JVM readiness timeout')),45000);app.stdout.on('data',part=>{output+=part;const match=output.match(/Tomcat started on port (\d+)/);if(match){clearTimeout(timer);resolve(Number(match[1]));}});app.once('error',reject);app.once('exit',()=>{clearTimeout(timer);reject(new Error('JVM exited before readiness; inspect private runtime log'));});});
 const base='http://127.0.0.1:'+port;
 browser=await chromium.launch({channel:'msedge',headless:true});const page=await browser.newPage({viewport:{width:1365,height:960}});page.on('pageerror',error=>errors.push(error.message));page.setDefaultTimeout(15000);
 let cid,csrf;
 await step('批准范围显示 AI 入口，演示起草仍关闭',async()=>{
  await page.goto(base);await page.locator('#login-username').fill('pilot_admin');await page.locator('#login-password').fill('PilotTest2026!!');await page.locator('#login-form button[type=submit]').click();
  await page.locator('a.nav-item[href="#reports"]').waitFor();assert.equal(await page.locator('a.nav-item[href="#drafts"],a.nav-item[href="#templates"]').count(),0);
  const me=await(await page.request.get(base+'/api/me')).json();csrf=me.csrf;
 });
 await step('建档虚构合同并拒绝缺少外发确认的请求',async()=>{
  await page.locator('[data-action="new-contract"]').click();await page.locator('#f-title').fill('虚构 AI 批准范围合同');await page.locator('#f-authorization_reference').fill('DEMO-AUTH-001');await page.locator('#f-content').fill(sample.paragraphs.join('\n'));await page.locator('#contract-form button[type=submit]').click();await page.locator('[data-action="review"]').waitFor();cid=Number(page.url().split('/').pop());
  const denied=await page.request.post(base+'/api/contracts/'+cid+'/review',{headers:{'X-CSRF-Token':csrf},data:{}});assert.equal(denied.status(),400);assert.equal(calls,0);
 });
 await step('取消正文外发确认不会调用模型替身',async()=>{
  page.once('dialog',dialog=>dialog.dismiss());await page.locator('[data-action="review"]').click();assert.equal(calls,0);
  const detail=await(await page.request.get(base+'/api/contracts/'+cid)).json();assert.equal(detail.review_requests.length,0);
 });
 await step('明确确认后队列生成五项报告并绑定审批和费用',async()=>{
  page.once('dialog',async dialog=>{assert.match(dialog.message(),/127\.0\.0\.1/);assert.match(dialog.message(),/test-model/);await dialog.accept();});
  await page.locator('[data-action="review"]').click();await page.locator('.check').nth(4).waitFor();assert.equal(calls,1);
  const detail=await(await page.request.get(base+'/api/contracts/'+cid)).json();const report=detail.reports[0];assert.equal(report.approval_reference,approval.approval_reference);assert.equal(report.approval_sha256,digest);assert.equal(report.output.checks.length,5);
  const exported=await(await page.request.get(base+'/api/reports/'+report.id+'/export')).json();assert.equal(exported.approval_sha256,digest);
  const costs=await(await page.request.get(base+'/api/admin/model-costs')).json();assert.ok(JSON.stringify(costs).includes('ESTIMATED'));
  await page.screenshot({path:path.join(out,'approved-report.png'),fullPage:true});
 });
 await step('撤销批准后拒绝新调用，历史报告和管理入口仍可用',async()=>{
  fs.unlinkSync(approvalFile);await page.reload();await page.locator('.check').nth(4).waitFor();assert.equal(await page.locator('[data-action="review"]').count(),0);
  const denied=await page.request.post(base+'/api/contracts/'+cid+'/review',{headers:{'X-CSRF-Token':csrf},data:{external_processing_consent:true}});assert.equal(denied.status(),403);assert.equal(calls,1);
  await page.locator('a.nav-item[href="#reports"]').click();await page.locator('h1:has-text("报告归档")').waitFor();await page.locator('a:has-text("打开报告")').waitFor();
  await page.locator('a.nav-item[href="#model-status"]').click();await page.locator('h1:has-text("模型运行状态")').waitFor();assert.deepEqual(errors,[]);
  await page.screenshot({path:path.join(out,'revoked-history.png'),fullPage:true});
 });
 fs.writeFileSync(path.join(out,'ai-browser-result.json'),JSON.stringify({verified_at:new Date().toISOString(),artifact:path.relative(root,artifact),artifact_sha256:createHash('sha256').update(fs.readFileSync(artifact)).digest('hex'),environment:'synthetic-test',real_supplier_calls:0,loopback_fixture_calls:calls,passed:steps.length,steps},null,2));
}catch(error){fs.writeFileSync(path.join(out,'ai-browser-result.json'),JSON.stringify({passed:steps.length,steps,error:error.stack},null,2));console.error(error);process.exitCode=1;}
finally{if(browser)await browser.close();await stop(app);supplier.close();if(prepared)reset();if(fs.existsSync(approvalFile))fs.unlinkSync(approvalFile);}})();
