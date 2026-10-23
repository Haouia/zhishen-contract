/* Local pilot UI smoke test. Only resets the isolated zhishen_test schema. */
const fs=require('node:fs');
const path=require('node:path');
const {spawn,spawnSync}=require('node:child_process');
const assert=require('node:assert/strict');
const {createHash}=require('node:crypto');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const root=path.resolve(__dirname,'..');
assert.equal(process.env.RUN_BROWSER_TESTS,'true');
const db=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(13316|13317)\/zhishen_test(?:\?.*)?$/);
assert.ok(db,'TEST_DB_URL must be the local port 13316 or 13317 zhishen_test schema');
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD);
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts',
 'model_daily_usage','favorites','audit','sessions','notifications','comments','task_events',
 'contract_members','tasks','review_requests','reports','contract_files','versions','contracts',
 'projects','user_invitations','users','pilot_instance'];
function resetTestData(){
 const reset=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h',db[1],'-P',db[2],'-u',process.env.DB_USER,'zhishen_test'],{
  input:tables.map(table=>'DELETE FROM '+table+';').join('\n'),encoding:'utf8',windowsHide:true,
  env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});
 assert.equal(reset.status,0,'Test schema reset failed: '+(reset.stderr||reset.error));
}
resetTestData();
const evidenceDirectory=process.env.PILOT_EVIDENCE_DIRECTORY||'p2-invitations';assert.match(evidenceDirectory,/^(?:p[0-9](?:-[a-z0-9]+)*|ai-assistant)$/);
const expectedSchema=Number(process.env.EXPECTED_FLYWAY_VERSION||'14');assert.ok(Number.isInteger(expectedSchema)&&expectedSchema>=11);
const out=path.join(root,'verification',evidenceDirectory,'pilot-browser');fs.mkdirSync(out,{recursive:true});
const artifact=path.resolve(process.env.APP_JAR||path.join(root,'target','contract-site-6.0.0.jar'));
const log=fs.createWriteStream(path.join(out,'server.log'));
const server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',artifact],{
 cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,SERVER_PORT:'0',
  APP_PILOT_ENABLED:'true',APP_PILOT_CLIENT_ID:'client-a',APP_PILOT_ADMIN_USERNAME:'pilot_admin',
  APP_PILOT_ADMIN_PASSWORD:'PilotTest2026!!',APP_PILOT_REVIEW_ENABLED:'false',DEMO_ENABLED:'false',REVIEW_PROVIDER:'mock',
  REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',APP_PUBLIC_ORIGIN:'',SESSION_SECURE:'false',
  APP_PILOT_CONTRACT_CATEGORY:'技术服务',APP_PILOT_RETENTION_DAYS:'90',MODEL_API_KEY:'',DEEPSEEK_API_KEY:''}});
server.stdout.pipe(log);server.stderr.pipe(log);
let browser;const steps=[];
async function step(name,fn){await fn();steps.push(name);console.log('PASS '+name)}
function docx(text){
 const files={
  '[Content_Types].xml':'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
  '_rels/.rels':'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>',
  'word/document.xml':'<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>'+text+'</w:t></w:r></w:p></w:body></w:document>'
 };
 const parts=[],directory=[];let offset=0;
 for(const [name,value] of Object.entries(files)){
  const n=Buffer.from(name),body=Buffer.from(value),header=Buffer.alloc(30),central=Buffer.alloc(46);let crc=-1;
  for(const byte of body){crc^=byte;for(let i=0;i<8;i++)crc=(crc>>>1)^(-(crc&1)&0xedb88320)}crc=(crc^-1)>>>0;
  header.writeUInt32LE(0x04034b50);header.writeUInt16LE(20,4);header.writeUInt32LE(crc,14);header.writeUInt32LE(body.length,18);header.writeUInt32LE(body.length,22);header.writeUInt16LE(n.length,26);
  central.writeUInt32LE(0x02014b50);central.writeUInt16LE(20,4);central.writeUInt16LE(20,6);central.writeUInt32LE(crc,16);central.writeUInt32LE(body.length,20);central.writeUInt32LE(body.length,24);central.writeUInt16LE(n.length,28);central.writeUInt32LE(offset,42);
  parts.push(header,n,body);directory.push(central,n);offset+=header.length+n.length+body.length;
 }
 const listing=Buffer.concat(directory),end=Buffer.alloc(22);end.writeUInt32LE(0x06054b50);end.writeUInt16LE(directory.length/2,8);end.writeUInt16LE(directory.length/2,10);end.writeUInt32LE(listing.length,12);end.writeUInt32LE(offset,16);
 return Buffer.concat([...parts,listing,end]);
}
(async()=>{try{
 const base=await new Promise((resolve,reject)=>{let output='';server.stdout.on('data',data=>{output+=data;const match=output.match(/Tomcat started on port (\d+)/);if(match)resolve('http://127.0.0.1:'+match[1])});server.on('error',reject);server.on('exit',code=>reject(new Error('Server exited '+code)));setTimeout(()=>reject(new Error('Startup timed out')),60000).unref()});
 browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});
 const page=await browser.newPage({viewport:{width:1366,height:900},acceptDownloads:true});
 const pageErrors=[];page.on('pageerror',error=>pageErrors.push(error.message));
 await step('试点登录页不显示演示账号',async()=>{await page.goto(base);await page.locator('#login-form').waitFor();assert.equal(await page.locator('.demo-accounts').count(),0);assert.equal(await page.locator('#login-password').inputValue(),'');});
 await step('管理员登录后只显示人工工作流',async()=>{await page.locator('#login-username').fill('pilot_admin');await page.locator('#login-password').fill('PilotTest2026!!');await page.locator('#login-form button[type=submit]').click();await page.locator('.local-card').filter({hasText:'client-a'}).waitFor();assert.equal(await page.locator('a.nav-item[href="#drafts"],a.nav-item[href="#templates"],a.nav-item[href="#reports"]').count(),0);assert.equal(await page.locator('[data-action="review"]').count(),0);});
 await step('虚构合同通过试点表单建档',async()=>{await page.locator('[data-action="new-contract"]').click();assert.equal(await page.locator('#sample-select').count(),0);await page.locator('#f-title').fill('虚构客户试点合同');assert.equal(await page.locator('#f-category').inputValue(),'技术服务');await page.locator('#f-authorization_reference').fill('DEMO-AUTH-001');await page.locator('#f-content').fill('虚构客户试点合同正文。');await page.locator('#contract-form button[type=submit]').click();await page.locator('h1:has-text("虚构客户试点合同")').waitFor();assert.equal(await page.locator('[data-action="review"]').count(),0);});
 await step('版本正文和人工记录可导出',async()=>{await page.locator('[data-action="detail-tab"][data-id="versions"]').click();const [download]=await Promise.all([page.waitForEvent('download'),page.locator('a:has-text("导出人工记录")').click()]);const target=path.join(out,'pilot-manual-export.md');await download.saveAs(target);const content=fs.readFileSync(target,'utf8');assert.match(content,/虚构客户试点合同正文/);assert.match(content,/客户标识：client-a/);});
 const first=docx('虚构试点 DOCX 第一版'),second=docx('虚构试点 DOCX 第二版');let docxContractId;
 const mime='application/vnd.openxmlformats-officedocument.wordprocessingml.document';
 await step('DOCX 预览先校验授权编号，再保存来源信息',async()=>{
  await page.goto(base+'/#contracts');await page.locator('[data-action="new-contract"]').click();await page.locator('#f-title').fill('虚构试点 DOCX 合同');
  await page.locator('#docx-import').setInputFiles({name:'pilot.docx',mimeType:mime,buffer:first});
  const rejected=page.waitForResponse(r=>r.url().endsWith('/api/docx/preview'));await page.locator('[data-action="preview-docx"]').click();assert.equal((await rejected).status(),400);
  await page.locator('#f-authorization_reference').fill('DEMO-AUTH-002');await page.locator('[data-action="preview-docx"]').click();await page.locator('#f-content[readonly]').waitFor();assert.equal(await page.locator('#f-content').inputValue(),'虚构试点 DOCX 第一版');
  await page.locator('#contract-form button[type=submit]').click();await page.locator('h1:has-text("虚构试点 DOCX 合同")').waitFor();
  const detail=await(await page.request.get(base+'/api/contracts/'+page.url().split('/').pop())).json();
  docxContractId=detail.contract.id;
  assert.equal(detail.contract.source_channel,'docx');assert.equal(detail.contract.authorization_reference,'DEMO-AUTH-002');assert.ok(detail.contract.retention_until);
 });
 await step('DOCX 原件摘要、下载与两个版本一致',async()=>{
  await page.locator('[data-action="detail-tab"][data-id="versions"]').click();let pending=page.waitForEvent('download');await page.locator('a:has-text("下载 DOCX 原件")').click();assert.deepEqual(fs.readFileSync(await(await pending).path()),first);
  await page.locator('[data-action="new-version"]').click();await page.locator('#docx-import').setInputFiles({name:'pilot-v2.docx',mimeType:mime,buffer:second});await page.locator('[data-action="preview-docx"]').click();await page.locator('#f-content[readonly]').waitFor();assert.equal(await page.locator('#f-content').inputValue(),'虚构试点 DOCX 第二版');await page.locator('#version-form button[type=submit]').click();await page.locator('a:has-text("下载 DOCX 原件")').nth(1).waitFor();
  pending=page.waitForEvent('download');await page.locator('a:has-text("下载 DOCX 原件")').first().click();assert.deepEqual(fs.readFileSync(await(await pending).path()),second);
  await page.screenshot({path:path.join(out,'pilot-docx-versions.png'),fullPage:true});
 });
 await step('使用指南与环境说明匹配试点',async()=>{await page.locator('a.nav-item[href="#help"]').click();await page.locator('.page').getByText('模型审查目前关闭。',{exact:false}).waitFor();await page.locator('a.nav-item[href="#settings"]').click();await page.locator('.page').getByText('当前为客户 client-a 的受邀试点。',{exact:false}).waitFor();assert.deepEqual(pageErrors,[]);});
 if(process.env.BACKUP_PASSPHRASE_FILE)await step('恢复样本包含成员授权与人工复核结果',async()=>{
  const me=await(await page.request.get(base+'/api/me')).json(),headers={'X-CSRF-Token':me.csrf};
  for(const [username,role] of [['p4_member','member'],['p4_reviewer','reviewer']]){const invitation=await page.request.post(base+'/api/invitations',{headers,data:{username,role,name:'虚构恢复成员'}});assert.equal(invitation.status(),200);const credentials=await invitation.json();assert.equal((await page.request.post(base+'/api/invitations/accept',{data:{token:credentials.invitation_token,new_password:'SyntheticP42026!!'}})).status(),200);}
  const users=await(await page.request.get(base+'/api/users')).json(),reviewer=users.users.find(user=>user.username==='p4_reviewer');
  assert.equal((await page.request.post(base+'/api/contracts/'+docxContractId+'/members',{headers,data:{username:'p4_member'}})).status(),200);
  assert.equal((await page.request.post(base+'/api/contracts/'+docxContractId+'/tasks',{headers,data:{title:'虚构恢复复核',assignee_id:reviewer.id,due_date:'2099-01-01'}})).status(),200);
  const detail=await(await page.request.get(base+'/api/contracts/'+docxContractId)).json();
  const reviewerContext=await browser.newContext();try{
   const login=await reviewerContext.request.post(base+'/api/login',{data:{username:'p4_reviewer',password:'SyntheticP42026!!'}});assert.equal(login.status(),200);const credentials=await login.json();
   assert.equal((await reviewerContext.request.patch(base+'/api/tasks/'+detail.tasks[0].id,{headers:{'X-CSRF-Token':credentials.csrf},data:{status:'approved',decision:'仅虚构恢复测试，已核对第二版'}})).status(),200);
  }finally{await reviewerContext.close();}
 });
 if(process.env.RUN_RECOVERY_TESTS==='true')await step('V'+expectedSchema+' 虚构试点快照及 DOCX 原件可恢复',async()=>{
  const args=['-NoProfile','-File',path.join(root,'scripts','verify-c4-backup.ps1'),'-EvidenceDirectory','verification/'+evidenceDirectory];
  if(process.env.BACKUP_PASSPHRASE_FILE)args.push('-EncryptionPassphraseFile',process.env.BACKUP_PASSPHRASE_FILE,'-BackupKeyId','synthetic-p4-v1','-GpgPath',process.env.GPG_BIN||'gpg');
  const restored=spawnSync(process.env.POWERSHELL_BIN||'pwsh',args,{cwd:root,env:process.env,windowsHide:true,encoding:'utf8',timeout:120000});
  fs.writeFileSync(path.join(out,'recovery.log'),(restored.stdout||'')+(restored.stderr||''));assert.equal(restored.status,0,'Isolated recovery drill failed: '+(restored.stderr||restored.error));
  const recovery=JSON.parse(fs.readFileSync(path.join(root,'verification',evidenceDirectory,'backup-restore.json'),'utf8').replace(/^\uFEFF/,''));assert.equal(recovery.flyway_version,String(expectedSchema));assert.equal(recovery.source_flyway_version,String(expectedSchema));
  for(const [table,count] of Object.entries({contracts:2,versions:3,contract_files:2,flyway_schema_history:expectedSchema}))assert.equal(recovery.table_checks.find(row=>row.table===table).source_count,count);
  if(process.env.BACKUP_PASSPHRASE_FILE){assert.equal(recovery.encrypted,true);assert.equal(recovery.plaintext_removed,true);assert.equal(recovery.encryption.cipher,'AES256');assert.equal(recovery.restored_approved_reviews,1);assert.equal(recovery.restored_active_members,1);}
 });
 fs.writeFileSync(path.join(out,'result.json'),JSON.stringify({verified_at:new Date().toISOString(),artifact:path.relative(root,artifact),artifact_sha256:createHash('sha256').update(fs.readFileSync(artifact)).digest('hex'),passed:steps.length,steps},null,2));
}catch(error){fs.writeFileSync(path.join(out,'result.json'),JSON.stringify({passed:steps.length,steps,error:error.stack},null,2));console.error(error);process.exitCode=1}finally{if(browser)await browser.close();server.kill();resetTestData();}})();
