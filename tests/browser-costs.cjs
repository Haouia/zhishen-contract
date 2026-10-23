/* B2 browser acceptance; local zhishen_test only, no model request. */
const fs=require('node:fs');const path=require('node:path');const {spawn,spawnSync}=require('node:child_process');const assert=require('node:assert/strict');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const prefix=process.env.BROWSER_EVIDENCE_PREFIX||'phase6-b2';assert.match(prefix,/^phase[0-9]+(?:-[a-z0-9]+)*$/);
const root=path.resolve(__dirname,'..'),out=path.join(root,'verification',prefix);fs.mkdirSync(out,{recursive:true});
assert.equal(process.env.RUN_BROWSER_TESTS,'true','Explicit test reset opt-in required');
const db=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(\d+)\/zhishen_test(?:\?.*)?$/);
assert.ok(db,'Only local zhishen_test is allowed');assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD,'Database credentials required');
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','review_requests','favorites','audit','sessions','notifications','comments','tasks','reports','versions','contracts','projects','users'];
const resetSql=tables.map(t=>'DELETE FROM '+t+';'+(['review_worker_health','model_cost_ledger','model_daily_usage','favorites','sessions'].includes(t)?'':'ALTER TABLE '+t+' AUTO_INCREMENT=1;')).join('\n');
const seedSql=`
INSERT INTO model_cost_ledger(attempt_id,user_id,usage_date,input_price,output_price,reserved_amount,estimated_amount,actual_amount,status,created_at,updated_at) VALUES
(920001,2,UTC_DATE(),1,2,1.00000000,NULL,NULL,'RESERVED',UTC_TIMESTAMP(),UTC_TIMESTAMP()),
(920002,2,UTC_DATE(),1,2,1.00000000,1.25000000,NULL,'ESTIMATED',UTC_TIMESTAMP(),UTC_TIMESTAMP()),
(920003,2,UTC_DATE(),1,2,1.00000000,NULL,NULL,'UNRESOLVED',UTC_TIMESTAMP(),UTC_TIMESTAMP()),
(920004,2,UTC_DATE(),1,2,1.00000000,1.25000000,1.50000000,'RECONCILED',UTC_TIMESTAMP(),UTC_TIMESTAMP());
INSERT INTO model_bill_records(attempt_id,reference,amount,reason,actor_id,created_at) VALUES(920004,'INV-EXISTING',1.50000000,'已有虚构人工核对记录',1,UTC_TIMESTAMP());`;
const mysqlArgs=['--no-defaults','--default-character-set=utf8mb4','--protocol=TCP','-h',db[1],'-P',db[2],'-u',process.env.DB_USER,'zhishen_test'];
const mysqlEnv={...process.env,MYSQL_PWD:process.env.DB_PASSWORD};
for(const [name,sql] of [['reset',resetSql],['seed',seedSql]]){const result=spawnSync(process.env.MYSQL_BIN||'mysql',mysqlArgs,{input:sql,encoding:'utf8',windowsHide:true,env:mysqlEnv});assert.equal(result.status,0,name+' failed: '+(result.stderr||result.error));}
const results=[],errors=[];let browser,server;
async function step(name,fn){await fn();results.push({name,status:'passed'});console.log('PASS '+name)}
async function login(page,base,account){await page.goto(base);await page.locator('#login-username').fill(account);await page.locator('#login-password').fill('Demo2026!!');await page.locator('#login-form button[type=submit]').click();await page.waitForSelector('.stats');}
(async()=>{try{
 const log=fs.createWriteStream(path.join(out,'server.log'));
 server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',path.join(root,'target','contract-site-6.0.0.jar')],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,DEMO_ENABLED:'true',DEMO_PASSWORD:'Demo2026!!',SERVER_PORT:'0',REVIEW_PROVIDER:'mock',REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',MODEL_COST_ENABLED:'true',MODEL_INPUT_PRICE_PER_MILLION:'1.25',MODEL_OUTPUT_PRICE_PER_MILLION:'2.50',MODEL_DAILY_AMOUNT_LIMIT:'1000000',MODEL_API_KEY:'',DEEPSEEK_API_KEY:''}});
 server.stdout.pipe(log);server.stderr.pipe(log);
 const base=await new Promise((resolve,reject)=>{let text='';server.stdout.on('data',d=>{text+=d;const match=text.match(/Tomcat started on port (\d+)/);if(match)setTimeout(()=>resolve('http://127.0.0.1:'+match[1]),1500)});server.on('error',reject);server.on('exit',code=>reject(new Error('Server exited '+code)));setTimeout(()=>reject(new Error('Server startup timeout')),60000).unref()});
 browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});const page=await browser.newPage({viewport:{width:1440,height:1000}});
 page.on('pageerror',error=>errors.push(error.message));page.on('console',message=>{if(message.type()==='error'&&/Refused|Content Security Policy/.test(message.text()))errors.push(message.text())});
 await step('普通用户看不到且不能打开费用管理页',async()=>{await login(page,base,'demo');assert.equal(await page.locator('a[href="#model-status"]').count(),0);await page.goto(base+'/#model-status');await page.locator('.page').getByText('此页面需要管理员权限',{exact:true}).waitFor();});
 await step('管理员费用页区分四种状态与未知日汇总',async()=>{await page.locator('[data-action="logout"]').click();await login(page,base,'admin');await page.goto(base+'/#model-status');const panel=page.locator('[data-testid="model-costs"]');await panel.waitFor();const text=await panel.innerText();for(const value of ['已预留','RESERVED','已估算','ESTIMATED','金额未知','UNRESOLVED','已人工核对','RECONCILED','仅已知部分','非完整账单','1 笔'])assert.match(text,new RegExp(value));assert.match(text,/不是供应商自动对账/);});
 await step('人工核对弹窗提交后刷新为不可覆盖记录',async()=>{const row=page.locator('tr',{hasText:'#920002'});await row.getByRole('button',{name:'人工核对账单'}).click();await page.locator('#cost-form input[name="reference"]').fill('INV-BROWSER-B2');await page.locator('#cost-form input[name="amount"]').fill('8.12500000');await page.locator('#cost-form textarea[name="reason"]').fill('本机虚构供应商账单人工核对');await page.locator('#cost-form button[type="submit"]').click();await page.getByText('账单已核对',{exact:true}).waitFor();const refreshed=page.locator('tr',{hasText:'#920002'});await refreshed.getByText('RECONCILED',{exact:true}).waitFor();assert.match(await refreshed.innerText(),/已人工核对/);assert.equal(await refreshed.getByRole('button',{name:'人工核对账单'}).count(),0);assert.match(await page.locator('[data-testid="model-costs"]').innerText(),/INV-BROWSER-B2/);await page.screenshot({path:path.join(out,'model-costs-desktop.png'),fullPage:true});});
 await step('刷新保持核对状态且移动端无横向溢出',async()=>{await page.reload();await page.locator('[data-testid="model-costs"]').waitFor();assert.match(await page.locator('[data-testid="model-costs"]').innerText(),/INV-BROWSER-B2/);await page.setViewportSize({width:390,height:844});await page.waitForFunction(()=>document.querySelector('.sidebar').getBoundingClientRect().right<=0);assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);assert.deepEqual(errors,[]);await page.screenshot({path:path.join(out,'model-costs-mobile.png'),fullPage:true});});
 fs.writeFileSync(path.join(out,'browser-tests.json'),JSON.stringify({date:new Date().toISOString(),scope:'B2 administrator cost page and manual reconciliation',passed:results.length,results,errors,database:'zhishen_test',external_model_calls:0},null,2));
}catch(error){fs.writeFileSync(path.join(out,'browser-tests.json'),JSON.stringify({passed:results.length,results,errors,failure:error.stack,external_model_calls:0},null,2));console.error(error);process.exitCode=1;}finally{if(browser)await browser.close();if(server)server.kill();}})();
