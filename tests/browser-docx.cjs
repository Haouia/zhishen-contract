/* C2/C3 browser acceptance; destructive reset is limited to local zhishen_test. */
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const {spawn,spawnSync}=require('node:child_process');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const prefix=process.env.BROWSER_EVIDENCE_PREFIX||'phase6-c-docx';assert.match(prefix,/^phase[0-9]+(?:-[a-z0-9]+)*$/);
const root=path.resolve(__dirname,'..'),out=path.join(root,'verification',prefix);
const mime='application/vnd.openxmlformats-officedocument.wordprocessingml.document';
assert.equal(process.env.RUN_BROWSER_TESTS,'true','Explicit test reset opt-in required');
const db=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(\d+)\/zhishen_test(?:\?.*)?$/);
assert.ok(db,'Only local zhishen_test is allowed');assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD,'Database credentials required');
fs.mkdirSync(out,{recursive:true});
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','review_requests','favorites','audit','sessions','notifications','comments','tasks','reports','versions','contracts','projects','users'];
const sql=tables.map(t=>'DELETE FROM '+t+';'+(['review_worker_health','model_cost_ledger','model_daily_usage','favorites','sessions'].includes(t)?'':'ALTER TABLE '+t+' AUTO_INCREMENT=1;')).join('\n');
const reset=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h',db[1],'-P',db[2],'-u',process.env.DB_USER,'zhishen_test'],{input:sql,encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});
assert.equal(reset.status,0,'Test schema reset failed: '+(reset.stderr||reset.error));
function crc32(bytes){let c=-1;for(const value of bytes){c^=value;for(let i=0;i<8;i++)c=(c>>>1)^(-(c&1)&0xedb88320)}return(c^-1)>>>0}
function zip(files){const parts=[],directory=[];let offset=0;
 for(const [name,content] of Object.entries(files)){const n=Buffer.from(name),body=Buffer.from(content),crc=crc32(body),header=Buffer.alloc(30),central=Buffer.alloc(46);
  header.writeUInt32LE(0x04034b50);header.writeUInt16LE(20,4);header.writeUInt32LE(crc,14);header.writeUInt32LE(body.length,18);header.writeUInt32LE(body.length,22);header.writeUInt16LE(n.length,26);
  central.writeUInt32LE(0x02014b50);central.writeUInt16LE(20,4);central.writeUInt16LE(20,6);central.writeUInt32LE(crc,16);central.writeUInt32LE(body.length,20);central.writeUInt32LE(body.length,24);central.writeUInt16LE(n.length,28);central.writeUInt32LE(offset,42);
  parts.push(header,n,body);directory.push(central,n);offset+=header.length+n.length+body.length;
 }
 const listing=Buffer.concat(directory),end=Buffer.alloc(22);end.writeUInt32LE(0x06054b50);end.writeUInt16LE(directory.length/2,8);end.writeUInt16LE(directory.length/2,10);end.writeUInt32LE(listing.length,12);end.writeUInt32LE(offset,16);
 return Buffer.concat([...parts,listing,end]);
}
function docx(text){const value=text.replace(/[<>&"]/g,c=>({'<':'&lt;','>':'&gt;','&':'&amp;','"':'&quot;'}[c]));return zip({
 '[Content_Types].xml':'<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
 '_rels/.rels':'<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>',
 'word/document.xml':'<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>'+value+'</w:t></w:r></w:p></w:body></w:document>'
});}
const results=[],errors=[];let browser,server;
async function step(name,run){await run();results.push(name);console.log('PASS '+name)}
(async()=>{try{
 const log=fs.createWriteStream(path.join(out,'server.log'));
 server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',path.join(root,'target','contract-site-6.0.0.jar')],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,DEMO_ENABLED:'true',DEMO_PASSWORD:'Demo2026!!',SERVER_PORT:'0',REVIEW_PROVIDER:'mock',REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',MODEL_API_KEY:'',DEEPSEEK_API_KEY:''}});
 server.stdout.pipe(log);server.stderr.pipe(log);
 const base=await new Promise((resolve,reject)=>{let output='';server.stdout.on('data',data=>{output+=data;const match=output.match(/Tomcat started on port (\d+)/);if(match)setTimeout(()=>resolve('http://127.0.0.1:'+match[1]),1000)});server.on('error',reject);server.on('exit',code=>reject(new Error('Server exited '+code)));setTimeout(()=>reject(new Error('Server startup timeout')),60000).unref()});
 browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});const page=await browser.newPage({viewport:{width:1440,height:1000},acceptDownloads:true});
 page.on('pageerror',error=>errors.push(error.message));await page.goto(base);await page.locator('#login-username').fill('demo');await page.locator('#login-password').fill('Demo2026!!');await page.locator('#login-form button[type=submit]').click();await page.locator('.stats').waitFor();
 const first=docx('虚构 DOCX 浏览器测试正文第一版'),second=docx('虚构 DOCX 浏览器测试正文第二版');
 await step('创建弹窗 DOCX 预览确认',async()=>{await page.locator('[data-action="new-contract"]').click();await page.locator('#f-title').fill('虚构 DOCX 浏览器合同');await page.locator('#docx-import').setInputFiles({name:'virtual.docx',mimeType:mime,buffer:first});await page.locator('[data-action="preview-docx"]').click();await page.locator('#f-content[readonly]').waitFor();assert.equal(await page.locator('#f-content').inputValue(),'虚构 DOCX 浏览器测试正文第一版');await page.screenshot({path:path.join(out,'docx-preview.png'),fullPage:true});await page.locator('#contract-form button[type=submit]').click();await page.locator('h1:has-text("虚构 DOCX 浏览器合同")').waitFor();});
 await step('版本历史可下载绑定原件',async()=>{await page.locator('[data-action="detail-tab"][data-id="versions"]').click();const link=page.locator('a:has-text("下载 DOCX 原件")');await link.waitFor();const [download]=await Promise.all([page.waitForEvent('download'),link.click()]);const source=fs.readFileSync(await download.path());assert.deepEqual(source,first);});
 await step('新增 DOCX 版本且旧原件保留',async()=>{await page.locator('[data-action="new-version"]').click();await page.locator('#f-note').fill('浏览器导入第二版');await page.locator('#docx-import').setInputFiles({name:'updated.docx',mimeType:mime,buffer:second});await page.locator('[data-action="preview-docx"]').click();await page.locator('#f-content[readonly]').waitFor();assert.equal(await page.locator('#f-content').inputValue(),'虚构 DOCX 浏览器测试正文第二版');await page.locator('#version-form button[type=submit]').click();await page.locator('a:has-text("下载 DOCX 原件")').nth(1).waitFor();assert.equal(await page.locator('a:has-text("下载 DOCX 原件")').count(),2);await page.screenshot({path:path.join(out,'docx-versions.png'),fullPage:true});});
 await step('手机宽度弹窗可查看并保存',async()=>{await page.setViewportSize({width:390,height:844});await page.locator('[data-action="new-version"]').click();await page.locator('#version-form button[type=submit]').scrollIntoViewIfNeeded();assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);await page.screenshot({path:path.join(out,'docx-mobile.png'),fullPage:true});await page.locator('[data-action="close-modal"]').first().click();});
 assert.deepEqual(errors,[]);fs.writeFileSync(path.join(out,'browser-tests.json'),JSON.stringify({passed:results.length,results,errors,database:'zhishen_test',external_model_calls:0},null,2));
}catch(error){fs.writeFileSync(path.join(out,'browser-tests.json'),JSON.stringify({passed:results.length,results,errors,failure:error.stack,database:'zhishen_test',external_model_calls:0},null,2));console.error(error);process.exitCode=1;}finally{if(browser)await browser.close();if(server)server.kill();}})();
