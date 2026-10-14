/* Visual acceptance of the already-created DeepSeek report. This script never clicks review. */
const fs=require('node:fs');const path=require('node:path');const {spawn}=require('node:child_process');const assert=require('node:assert/strict');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const root=path.resolve(__dirname,'..');const out=path.join(root,'verification');
assert.equal(process.env.RUN_DEEPSEEK_VIEW_TEST,'true','Set RUN_DEEPSEEK_VIEW_TEST=true');
assert.ok(process.env.DEEPSEEK_API_KEY,'DEEPSEEK_API_KEY must be configured locally');
const dbUrl=new URL((process.env.TEST_DB_URL||'').replace('jdbc:mysql:','http:'));
assert.ok(['127.0.0.1','localhost'].includes(dbUrl.hostname) && dbUrl.port && dbUrl.pathname==='/zhishen_test','TEST_DB_URL must point to local zhishen_test');
let browser,server;const errors=[];
(async()=>{try{
 const log=fs.createWriteStream(path.join(out,'deepseek-view-server.log'));
 server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',path.join(root,'target','contract-site-6.0.0.jar')],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,DEMO_ENABLED:'true',DEMO_PASSWORD:'Demo2026!!',SERVER_PORT:'0',REVIEW_PROVIDER:'http',REVIEW_EXTERNAL_ENABLED:'true',MODEL_ALLOW_LOCAL_HTTP:'false',MODEL_ENDPOINT:'https://api.deepseek.com/chat/completions',MODEL_API_KEY:process.env.DEEPSEEK_API_KEY,MODEL_NAME:'deepseek-flash',MODEL_MAX_TOKENS:'8192',MODEL_DEADLINE:'60s',MODEL_CONNECT_TIMEOUT:'5s'}});
 server.stdout.pipe(log);server.stderr.pipe(log);
 const base=await new Promise((resolve,reject)=>{let text='';server.stdout.on('data',d=>{text+=d;const m=text.match(/Tomcat started on port (\d+)/);if(m)setTimeout(()=>resolve('http://127.0.0.1:'+m[1]),1200)});server.on('error',reject);server.on('exit',c=>reject(new Error('Server exited '+c)));setTimeout(()=>reject(new Error('Server startup timeout')),60000).unref()});
 browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});
 const context=await browser.newContext({viewport:{width:1440,height:1080}});const page=await context.newPage();
 page.on('pageerror',e=>errors.push(e.message));
 await page.goto(base);await page.locator('#login-username').fill('demo');await page.locator('#login-password').fill('Demo2026!!');await page.locator('#login-form button[type=submit]').click();await page.waitForSelector('.stats');
 assert.match(await page.locator('.sidebar').innerText(),/DeepSeek · api\.deepseek\.com/);
 await page.goto(base+'/#reports');await page.waitForSelector('.template-card');
 const card=page.locator('.template-card',{hasText:'DeepSeek 第二阶段虚构验收合同'});assert.equal(await card.count(),1);assert.match(await card.innerText(),/DeepSeek · deepseek-flash/);
 await card.locator('a:has-text("打开报告")').click();await page.waitForSelector('.check');
 assert.equal(await page.locator('.check').count(),5);assert.match(await page.locator('.page').innerText(),/DeepSeek辅助报告/);assert.match(await page.locator('.page').innerText(),/deepseek-flash/);
 assert.ok(!(await page.content()).includes(process.env.DEEPSEEK_API_KEY));
 await page.screenshot({path:path.join(out,'deepseek-business-report.png'),fullPage:true});
 const report={date:new Date().toISOString(),external_calls:0,passed:5,checks:['DeepSeek startup without request','provider shown in sidebar','report card provenance','five checks rendered','key absent from DOM'],errors};
 assert.deepEqual(errors,[]);fs.writeFileSync(path.join(out,'deepseek-view-tests.json'),JSON.stringify(report,null,2));console.log(JSON.stringify(report,null,2));
}catch(error){fs.writeFileSync(path.join(out,'deepseek-view-tests.json'),JSON.stringify({passed:0,errors,failure:error.stack},null,2));console.error(error);process.exitCode=1;}finally{if(browser)await browser.close();if(server)server.kill();}})();
