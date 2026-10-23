/* Fictional recovery acceptance. The supplier is an in-process loopback fixture. */
const fs=require('node:fs'),path=require('node:path'),http=require('node:http'),crypto=require('node:crypto'),assert=require('node:assert/strict');
const {spawn,spawnSync}=require('node:child_process');
const root=path.resolve(__dirname,'..'),ops=path.join(root,'scripts/pilot-recovery.ps1');
assert.equal(process.env.RUN_RECOVERY_TESTS,'true');
// P0 保护：source 必须是专用测试实例（拒绝 13316 与业务实例；端口 13317/13318 + server_uuid/数据目录/auto.cnf 校验）
const guard=require('./test-instance-guard');
const sourcePort=guard.assertSafeTestInstance().port;
const restorePort=Number(process.env.RESTORE_PORT||(sourcePort===13317?13318:13317));
assert.ok([13317,13318].includes(restorePort)&&restorePort!==sourcePort,'Dedicated restore port (RESTORE_PORT) required and must differ from the test instance port');
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD&&process.env.BACKUP_PASSPHRASE_FILE);
const mysql=process.env.MYSQL_BIN||'mysql',pwsh=process.env.POWERSHELL_BIN||'pwsh';
const jar=path.resolve(process.env.APP_JAR||path.join(root,'.runtime/p4-model-build/target/contract-site-6.0.0.jar'));
const evidenceDirectory=process.env.RECOVERY_EVIDENCE_DIRECTORY||'p4-model';assert.match(evidenceDirectory,/^(?:p[0-9](?:-[a-z0-9]+)*|ai-assistant)$/);
const out=path.join(root,'verification',evidenceDirectory);fs.mkdirSync(out,{recursive:true});
const run=fs.mkdtempSync(path.join(root,'.runtime/model-recovery-')),journal=path.join(run,'model.jsonl'),deletions=path.join(run,'deletions.jsonl'),approvalFile=path.join(run,'approval.json');
fs.writeFileSync(journal,'');fs.writeFileSync(deletions,'');
const hash=value=>crypto.createHash('sha256').update(value).digest('hex');
const name='zhishen_restore_model_'+crypto.randomBytes(6).toString('hex'),counterName=name+'_counter',probe='recovery_'+crypto.randomBytes(6).toString('hex');
for(const schema of [name,counterName])assert.match(schema,/^zhishen_restore_[a-z0-9_]{1,40}$/);
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','favorites','audit','sessions','notifications','comments','task_events','contract_members','tasks','review_requests','reports','contract_files','versions','contracts','projects','user_invitations','users','pilot_instance'];
function sql(port,schema,statement){const result=spawnSync(mysql,['--no-defaults','--protocol=TCP','-h','127.0.0.1','-P',String(port),'-u',port===sourcePort?process.env.DB_USER:'root','--default-character-set=utf8mb4','--batch','--raw','--skip-column-names',...(schema?[schema]:[]),'-e',statement],{encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:port===sourcePort?process.env.DB_PASSWORD:''}});assert.equal(result.status,0,'Isolated SQL failed: '+result.stderr);return result.stdout.trim();}
function operation(mode,args=[],config=configPath,credentials={}){
 const result=spawnSync(pwsh,['-NoProfile','-File',ops,'-Mode',mode,'-ConfigurationFile',config,...args],{cwd:root,encoding:'utf8',windowsHide:true,timeout:120000,env:{...process.env,RESTORE_DB_USER:'root',RESTORE_DB_PASSWORD:'',...credentials}});
 fs.writeFileSync(path.join(run,'operation-'+crypto.randomUUID()+'.log'),(result.stdout||'')+(result.stderr||''));
 return result;
}
function successful(mode,args=[],config=configPath,credentials={}){const result=operation(mode,args,config,credentials);assert.equal(result.status,0,'Recovery rejected: '+(result.stderr||result.error));return JSON.parse(result.stdout.replace(/^\uFEFF/,''));}
function rejected(expected,args,config=configPath){const result=operation('Reconcile',args,config);assert.notEqual(result.status,0);assert.ok(result.stderr.includes(expected),'Wrong rejection: '+result.stderr);}
const children=new Set(),created=new Set(),steps=[];let prepared=false,probeCreated=false,source,base,config,configPath,approvalHash,endpoint,minimum,checkpointAt,modelHash,deletionHash,backup,hold;
let calls=0;const supplier=http.createServer((request,response)=>{let body='';request.on('data',part=>body+=part);request.on('end',()=>{
 const payload=JSON.parse(body),paragraphs=JSON.parse(payload.messages[1].content).contract_paragraphs;assert.equal(payload.model,'test-model');
 assert.equal(JSON.parse(fs.readFileSync(journal,'utf8').trimEnd().split('\n').at(-1)).type,'DISPATCH');calls++;
 const finish=()=>{response.writeHead(200,{'Content-Type':'application/json'});response.end(JSON.stringify({model:'test-model',choices:[{finish_reason:'stop',message:{content:JSON.stringify(sample.model_output)}}],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}}));};
 if(paragraphs.some(row=>row.text==='虚构恢复场景: IN_FLIGHT'))hold=finish;else finish();
});});
const sample=Object.values(JSON.parse(fs.readFileSync(path.join(root,'src/main/resources/fixtures/mock-fixtures.json'),'utf8'))).find(row=>row.sample_id==='A');
const content=tag=>sample.paragraphs.join('\n')+'\n虚构恢复场景: '+tag;
async function stop(child){if(!child||child.exitCode!==null)return;await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Owned JVM shutdown timeout')),10000);child.once('exit',()=>{clearTimeout(timer);resolve();});child.kill();});}
async function launch(schema,username='pilot_admin',password='PilotTest2026!!',blocked=''){
 const target=schema!=='zhishen_test';const child=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',jar],{cwd:root,windowsHide:true,env:{...process.env,
  DB_URL:target?process.env.TEST_DB_URL.replace(':'+sourcePort+'/zhishen_test',':'+restorePort+'/'+schema):process.env.TEST_DB_URL,DB_USER:target?'root':process.env.DB_USER,DB_PASSWORD:target?'':process.env.DB_PASSWORD,SERVER_PORT:'0',
  APP_PILOT_ENABLED:'true',APP_PILOT_CLIENT_ID:'client-a',APP_PILOT_CONTRACT_CATEGORY:'技术服务',APP_PILOT_ADMIN_USERNAME:username,APP_PILOT_ADMIN_PASSWORD:password,DEMO_ENABLED:'false',APP_PUBLIC_ORIGIN:'',SESSION_SECURE:'false',
  APP_PILOT_REVIEW_ENABLED:'true',APP_PILOT_REVIEW_APPROVAL_FILE:approvalFile,APP_PILOT_REVIEW_APPROVAL_SHA256:approvalHash,APP_PILOT_MODEL_JOURNAL:journal,APP_PILOT_DELETION_JOURNAL:deletions,
  REVIEW_PROVIDER:'http',REVIEW_EXTERNAL_ENABLED:'true',MODEL_ENDPOINT:endpoint,MODEL_NAME:'test-model',MODEL_API_KEY:'synthetic-key',DEEPSEEK_API_KEY:'',MODEL_ALLOW_LOCAL_HTTP:'true',MODEL_MAX_TOKENS:'4096',MODEL_DEADLINE:'30s',REVIEW_ASYNC_ENABLED:'true',REVIEW_WORKER_ENABLED:'true',REVIEW_MAX_CONCURRENT:'1',MODEL_COST_ENABLED:'true',MODEL_INPUT_PRICE_PER_MILLION:'1',MODEL_OUTPUT_PRICE_PER_MILLION:'2'}});
 children.add(child);child.once('exit',()=>children.delete(child));let output='';const log=fs.createWriteStream(path.join(run,'jvm-'+schema+'-'+crypto.randomUUID()+'.log'));child.stdout.pipe(log);child.stderr.pipe(log);child.stdout.on('data',part=>output+=part);child.stderr.on('data',part=>output+=part);
 if(blocked){await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Blocked JVM did not exit')),30000);child.once('exit',code=>{clearTimeout(timer);try{assert.notEqual(code,0);assert.ok(output.includes(blocked));assert.doesNotMatch(output,/Tomcat started on port/);resolve();}catch(error){reject(error);}});child.once('error',reject);});return;}
 const url=await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('JVM readiness timeout')),45000);child.stdout.on('data',()=>{const match=output.match(/Tomcat started on port (\d+)/);if(match&&output.includes('Started ContractApplication')){clearTimeout(timer);resolve('http://127.0.0.1:'+match[1]);}});child.once('error',reject);child.once('exit',()=>{clearTimeout(timer);reject(new Error('JVM exited before readiness'));});});return{child,base:url};
}
async function api(url,session,method,route,body){const response=await fetch(url+route,{method,headers:{...(session?{Cookie:session.cookie,'X-CSRF-Token':session.csrf}:{}),...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});return{status:response.status,body:await response.json(),cookie:response.headers.get('set-cookie')};}
async function login(url,username,password){const result=await api(url,null,'POST','/api/login',{username,password});assert.equal(result.status,200);return{cookie:result.cookie.split(';')[0],csrf:result.body.csrf};}
async function step(label,fn){await fn();steps.push(label);console.log('PASS '+label);}
async function until(test,label){for(let i=0;i<150;i++){if(await test())return;await new Promise(resolve=>setTimeout(resolve,200));}throw new Error('Timed out: '+label);}
function reconcileArgs(){return['-ModelJournalFile',journal,'-ExpectedModelJournalSha256',modelHash,'-ModelCheckpointTimestamp',checkpointAt,'-DeletionJournalFile',deletions,'-ExpectedDeletionJournalSha256',deletionHash,'-DeletionCheckpointTimestamp',checkpointAt,'-MinimumSecurityTimestamp',minimum,'-RecoveryReference','DEMO-MODEL-RECOVERY-001'];}
(async()=>{try{
 const restoreIdentity=guard.queryIdentity(restorePort,{user:'root'});assert.equal(restoreIdentity.port,restorePort);assert.notEqual(restoreIdentity.serverUuid,guard.BUSINESS_SERVER_UUID,'Restore instance must not be the business instance');assert.match(restoreIdentity.dataDir,/mysql-c4-restore/);sql(sourcePort,'zhishen_test',tables.map(table=>'DELETE FROM '+table+';').join('\n'));prepared=true;
 await new Promise(resolve=>supplier.listen(0,'127.0.0.1',resolve));endpoint='http://127.0.0.1:'+supplier.address().port+'/chat/completions';
 const approval={format_version:1,environment:'synthetic-test',state:'approved',approval_reference:'DEMO-MODEL-APPROVAL',client_id:'client-a',contract_category:'技术服务',provider:'http-compatible',endpoint,model:'test-model',prompt_version:'contract-review-v1',policy_version:'v4.0',approved_by:'DEMO-OPERATOR',approved_at:new Date(Date.now()-60000).toISOString(),expires_at:new Date(Date.now()+7200000).toISOString(),supplier_terms_reference:'DEMO-TERMS-001',data_authorization_reference:'DEMO-AUTH-001',quality_acceptance_reference:'DEMO-QUALITY-001',cost_approval_reference:'DEMO-COST-001'};fs.writeFileSync(approvalFile,JSON.stringify(approval));approvalHash=hash(fs.readFileSync(approvalFile));
 ({child:source,base}=await launch('zhishen_test'));const admin=await login(base,'pilot_admin','PilotTest2026!!');
 const marker=JSON.parse(sql(sourcePort,'zhishen_test',"SELECT JSON_OBJECT('instance',instance_id,'server',@@server_uuid) FROM pilot_instance WHERE id=1"));
 config={environment:'synthetic-test',client_id:'client-a',pilot_instance_id:marker.instance,expected_schema_version:19,candidate_jar:jar,candidate_sha256:hash(fs.readFileSync(jar)),source:{host:'127.0.0.1',port:1,database:'zhishen_test',server_uuid:marker.server},restore:{host:'127.0.0.1',port:restorePort,database:name,server_uuid:sql(restorePort,'','SELECT @@server_uuid')},backup_directory:path.join(run,'encrypted'),passphrase_file:process.env.BACKUP_PASSPHRASE_FILE,key_id:'synthetic-p4-v1',gpg_bin:process.env.GPG_BIN,mysql_bin:mysql,mysqldump_bin:path.join(path.dirname(mysql),'mysqldump.exe')};
 configPath=path.join(run,'configuration.json');fs.writeFileSync(configPath,JSON.stringify(config));
 async function contract(session,tag){const result=await api(base,session,'POST','/api/contracts',{title:'虚构恢复 '+tag,category:'技术服务',content:content(tag),client_id:'client-a',authorization_reference:'DEMO-AUTH-001'});assert.equal(result.status,200);return result.body.id;}
 async function invited(username,role){const result=await api(base,admin,'POST','/api/invitations',{username,name:'虚构恢复主体',role});assert.equal(result.status,200);assert.equal((await api(base,null,'POST','/api/invitations/accept',{token:result.body.invitation_token,new_password:'SyntheticMember2026!!'})).status,200);return{id:result.body.id,session:await login(base,username,'SyntheticMember2026!!')};}
 async function queue(session,cid){const detail=await api(base,session,'GET','/api/contracts/'+cid);const result=await api(base,session,'POST','/api/contracts/'+cid+'/review',{version_id:detail.body.versions[0].id,external_processing_consent:true});assert.equal(result.status,202);return result.body.request_id;}
 async function completed(rid){await until(()=>sql(sourcePort,'zhishen_test','SELECT status FROM review_requests WHERE id='+rid)==='SUCCEEDED','source completion #'+rid);}
 async function bill(session,rid,reference){const aid=Number(sql(sourcePort,'zhishen_test','SELECT id FROM review_attempts WHERE request_id='+rid+' ORDER BY attempt_no DESC LIMIT 1'));assert.equal((await api(base,session,'POST','/api/admin/model-costs/'+aid+'/reconcile',{reference,amount:'0.02',reason:'仅虚构账单理由 '+reference})).status,200);return aid;}
 const member=await invited('model_member','member'),cancelled=await invited('cancelled_member','member');
 const baseline=await contract(admin,'BASELINE'),inflight=await contract(admin,'IN_FLIGHT'),future=await contract(member.session,'FUTURE_QUEUE'),never=await contract(cancelled.session,'CANCELLED_QUEUE'),existing=await contract(admin,'NEW_ADMIN_EXISTING'),deleted=await contract(admin,'DELETED');
 let baselineRequest,inflightRequest,futureRequest,neverRequest,newRequest,orphanRequest,orphan,late,claimFixture,restoredBase,restoredAdmin;
 await step('真实 JVM 快照包含已完成报告和账单、SENT 调用及两个排队请求',async()=>{
  baselineRequest=await queue(admin,baseline);await completed(baselineRequest);await bill(admin,baselineRequest,'DEMO-BASELINE-BILL');
  inflightRequest=await queue(admin,inflight);await until(()=>!!hold,'held supplier response');futureRequest=await queue(member.session,future);neverRequest=await queue(cancelled.session,never);
  assert.equal(sql(sourcePort,'zhishen_test','SELECT status FROM review_attempts WHERE request_id='+inflightRequest),'SENT');
  const sourceConfig=path.join(run,'source-configuration.json');fs.writeFileSync(sourceConfig,JSON.stringify({...config,source:{...config.source,port:sourcePort}}));backup=successful('Backup',[],sourceConfig);
 });
 await step('快照后完成及新外发、缺失账号和账单留在独立流水中',async()=>{
  assert.equal((await api(base,admin,'PATCH','/api/users/'+cancelled.id,{active:false})).status,200);hold();hold=null;
  await completed(inflightRequest);await completed(futureRequest);await until(()=>sql(sourcePort,'zhishen_test','SELECT status FROM review_requests WHERE id='+neverRequest)==='FAILED','revoked queued user');
  late=await invited('post_backup_admin','admin');newRequest=await queue(late.session,existing);await completed(newRequest);orphan=await contract(late.session,'ORPHAN');orphanRequest=await queue(late.session,orphan);await completed(orphanRequest);
  await bill(late.session,inflightRequest,'DEMO-INFLIGHT-BILL');await bill(late.session,newRequest,'DEMO-POST-BACKUP-BILL');assert.equal(calls,5);
  assert.equal((await api(base,admin,'DELETE','/api/contracts/'+deleted)).status,200);
  await stop(source);
 });
 await step('回滚领取意图夹具只保留 CLAIM，不伪造供应商调用或完成报告',async()=>{
  const rows=fs.readFileSync(journal,'utf8').trimEnd().split('\n'),last=JSON.parse(rows.at(-1)),original=rows.map(row=>JSON.parse(row)).filter(row=>row.type==='CLAIM').at(-1).payload;
  claimFixture={...original,attempt_id:Number(sql(sourcePort,'zhishen_test','SELECT COALESCE(MAX(id),0)+1 FROM review_attempts')),request_id:Number(sql(sourcePort,'zhishen_test','SELECT COALESCE(MAX(id),0)+1 FROM review_requests')),version_id:Number(sql(sourcePort,'zhishen_test','SELECT COALESCE(MAX(id),0)+1 FROM versions')),invocation_id:crypto.randomUUID(),input_hash:hash(Buffer.from(content('CLAIM_ONLY'))),claimed_at:new Date().toISOString(),consented_at:new Date(Date.now()-1000).toISOString(),queued_at:new Date(Date.now()-1000).toISOString()};
  const system=fs.readFileSync(path.join(root,'src/main/resources/prompts/contract-review-system-v1.txt'),'utf8');const paragraphs=content('CLAIM_ONLY').split('\n').map((text,index)=>({paragraph_no:index+1,text}));
  claimFixture.reserved_tokens=4096+Buffer.byteLength(JSON.stringify([{role:'system',content:system},{role:'user',content:JSON.stringify({contract_paragraphs:paragraphs})}]))+1024;
  claimFixture.cost={currency:'CNY',input_price:'1',output_price:'2',reserved_amount:(claimFixture.reserved_tokens*2/1000000).toFixed(8)};
  const record={format:'pilot-model-journal-v3',client_id:'client-a',instance_id:marker.instance,sequence:last.sequence+1,previous_sha256:hash(Buffer.from(rows.at(-1))),recorded_at:new Date().toISOString(),type:'CLAIM',payload:claimFixture};
  const fd=fs.openSync(journal,'a');try{fs.writeSync(fd,JSON.stringify(record)+'\n');fs.fsyncSync(fd);}finally{fs.closeSync(fd);}assert.equal(calls,5);
  minimum=new Date(Date.now()-1000).toISOString();checkpointAt=new Date().toISOString();modelHash=hash(fs.readFileSync(journal));deletionHash=hash(fs.readFileSync(deletions));
  assert.ok(!fs.readFileSync(journal,'utf8').includes('虚构恢复场景'));assert.ok(!fs.readFileSync(journal,'utf8').includes('仅虚构账单理由'));
 });
 await step('缺失、过期、篡改、分叉或错误候选摘要均保持恢复隔离',async()=>{
  successful('Restore',['-BackupFile',backup.artifact]);created.add(name);
  const absent=reconcileArgs();absent[absent.indexOf('-ModelJournalFile')+1]=path.join(run,'missing.jsonl');rejected('RECOVERY_JOURNAL_MISSING_OR_INVALID',absent);
  const stale=reconcileArgs();stale[stale.indexOf('-ModelCheckpointTimestamp')+1]=new Date(Date.parse(minimum)-1000).toISOString();rejected('RECOVERY_CHECKPOINT_STALE',stale);
  const changed=path.join(run,'changed.jsonl');fs.writeFileSync(changed,fs.readFileSync(journal,'utf8')+' ');const bad=reconcileArgs();bad[bad.indexOf('-ModelJournalFile')+1]=changed;rejected('RECOVERY_CHECKPOINT_DIGEST_MISMATCH',bad);
  const records=fs.readFileSync(journal,'utf8').trimEnd().split('\n').map(row=>JSON.parse(row));records[0].payload.model='another-model';records[1].payload.model='another-model';let previous='0'.repeat(64);const fork=[];
  for(const row of records){row.previous_sha256=previous;const line=JSON.stringify(row);fork.push(line);previous=hash(Buffer.from(line));}
  const forkFile=path.join(run,'fork.jsonl');fs.writeFileSync(forkFile,fork.join('\n')+'\n');bad[bad.indexOf('-ModelJournalFile')+1]=forkFile;bad[bad.indexOf('-ExpectedModelJournalSha256')+1]=hash(fs.readFileSync(forkFile));rejected('RECOVERY_MODEL_JOURNAL_FORK',bad);
  const wrong=path.join(run,'wrong-artifact.json');fs.writeFileSync(wrong,JSON.stringify({...config,candidate_sha256:'0'.repeat(64)}));rejected('artifact digest differs',reconcileArgs(),wrong);
  assert.equal(sql(restorePort,name,'SELECT recovery_state FROM pilot_instance WHERE id=1'),'required');
 });
 await step('无源连接恢复实际调用与账单，未知用量不归零且未外发领取为零',async()=>{
  const result=successful('Reconcile',reconcileArgs());assert.equal(result.recovery_state,'reconciled');assert.equal(result.imported_attempts,4);assert.equal(result.removed_contracts,1);
  assert.equal(sql(restorePort,name,'SELECT COUNT(*) FROM review_attempts'),'6');assert.equal(sql(restorePort,name,"SELECT COUNT(*) FROM review_attempts WHERE status='UNCERTAIN'"),'4');
  assert.equal(sql(restorePort,name,'SELECT total_tokens FROM review_attempts WHERE invocation_id=\''+claimFixture.invocation_id+'\''),'0');
  assert.equal(sql(restorePort,name,'SELECT status FROM review_requests WHERE id='+neverRequest),'FAILED');
  assert.equal(sql(restorePort,name,'SELECT COUNT(*) FROM reports'),'1');assert.equal(sql(restorePort,name,'SELECT COUNT(*) FROM model_bill_records'),'3');
  assert.equal(sql(restorePort,name,'SELECT COUNT(*) FROM model_bill_records WHERE reason_text_missing=TRUE'),'2');assert.equal(sql(restorePort,name,"SELECT COUNT(*) FROM model_cost_ledger WHERE status='UNRESOLVED' AND actual_amount IS NULL"),'2');
  assert.ok(Number(sql(restorePort,name,'SELECT SUM(uncertain_tokens) FROM model_daily_usage'))>0);assert.equal(sql(restorePort,name,'SELECT COALESCE(user_id,0) FROM review_requests WHERE id='+newRequest),'0');
  assert.equal(sql(restorePort,name,'SELECT COUNT(*) FROM users WHERE id='+late.id),'0');assert.equal(calls,5);
 });
 await step('恢复后 Worker 不重发，历史报告、历史主体及缺失理由均如实保留',async()=>{
  const restored=await launch(name,'recovered_admin','RecoveredAdmin2026!!');restoredBase=restored.base;restoredAdmin=await login(restoredBase,'recovered_admin','RecoveredAdmin2026!!');
  await new Promise(resolve=>setTimeout(resolve,2500));assert.equal(calls,5);
  const me=await api(restoredBase,restoredAdmin,'GET','/api/me');assert.ok(me.body.user.id>late.id);
  const detail=await api(restoredBase,restoredAdmin,'GET','/api/contracts/'+baseline);assert.equal(detail.status,200);assert.equal(detail.body.reports[0].output.checks.length,5);
  assert.equal((await api(restoredBase,restoredAdmin,'GET','/api/contracts/'+deleted)).status,404);
  const status=await api(restoredBase,restoredAdmin,'GET','/api/admin/model-status');assert.ok(status.body.usage.some(row=>row.user_id===late.id&&row.user_name==='历史主体 #'+late.id));
  const costs=await api(restoredBase,restoredAdmin,'GET','/api/admin/model-costs');assert.equal(costs.body.bills.filter(row=>row.reason_text_missing).length,2);
 });
 await step('人工核对与明确重试后才新增一次调用，旧未知预算仍保留',async()=>{
  const held=Number(sql(restorePort,name,'SELECT SUM(uncertain_tokens) FROM model_daily_usage'));
  assert.equal((await api(restoredBase,restoredAdmin,'POST','/api/review-requests/'+futureRequest+'/resolve',{resolution:'failed',reason:'仅虚构恢复核对，已确认允许新的辅助审查',billing_acknowledged:true})).status,200);
  const detail=await api(restoredBase,restoredAdmin,'GET','/api/contracts/'+future);
  assert.equal((await api(restoredBase,restoredAdmin,'POST','/api/contracts/'+future+'/review',{version_id:detail.body.versions[0].id,retry_failed:true,external_processing_consent:true})).status,202);
  await until(()=>calls===6,'one explicit retry');await until(()=>sql(restorePort,name,'SELECT status FROM review_requests WHERE id='+futureRequest)==='SUCCEEDED','restored retry completion');
  assert.equal(Number(sql(restorePort,name,'SELECT SUM(uncertain_tokens) FROM model_daily_usage')),held);
  for(const child of [...children])await stop(child);checkpointAt=new Date().toISOString();modelHash=hash(fs.readFileSync(journal));deletionHash=hash(fs.readFileSync(deletions));
 });
 await step('计数器权限故障保持启动门禁，提升权限续办不会重复累加账本',async()=>{
  const counterConfig=path.join(run,'counter-configuration.json');fs.writeFileSync(counterConfig,JSON.stringify({...config,restore:{...config.restore,database:counterName}}));successful('Restore',['-BackupFile',backup.artifact],counterConfig);created.add(counterName);
  sql(restorePort,'',"CREATE USER '"+probe+"'@'127.0.0.1' IDENTIFIED BY 'SyntheticRecovery2026!!'; GRANT SELECT,INSERT,UPDATE,DELETE ON "+counterName+".* TO '"+probe+"'@'127.0.0.1';");probeCreated=true;
  const failed=operation('Reconcile',reconcileArgs(),counterConfig,{RESTORE_DB_USER:probe,RESTORE_DB_PASSWORD:'SyntheticRecovery2026!!'});assert.notEqual(failed.status,0);
  assert.equal(sql(restorePort,counterName,'SELECT recovery_state,model_recovery_counters_ready FROM pilot_instance WHERE id=1'),'reconciled\t0');
  const original=fs.readFileSync(jar),signature=Buffer.from([0x50,0x4b,0x05,0x06]),end=original.lastIndexOf(signature);assert.ok(end>=0);assert.equal(end+22+original.readUInt16LE(end+20),original.length);
  const comment=Buffer.from('alternate recovery artifact regression fixture'),alternate=Buffer.concat([original.subarray(0,end+22),comment]);alternate.writeUInt16LE(comment.length,end+20);
  const alternateJar=path.join(run,'alternate-candidate.jar');fs.writeFileSync(alternateJar,alternate);const alternateConfig=path.join(run,'alternate-candidate-configuration.json');fs.writeFileSync(alternateConfig,JSON.stringify({...config,candidate_jar:alternateJar,candidate_sha256:hash(alternate),restore:{...config.restore,database:counterName}}));
  rejected('RECOVERY_ARTIFACT_BINDING_MISMATCH',reconcileArgs(),alternateConfig);
  const deleteLines=fs.readFileSync(deletions,'utf8').trimEnd().split('\n'),lastDelete=JSON.parse(deleteLines.at(-1));const changedDelete=path.join(run,'changed-deletion-checkpoint.jsonl');
  fs.writeFileSync(changedDelete,fs.readFileSync(deletions,'utf8')+JSON.stringify({...lastDelete,sequence:lastDelete.sequence+1,previous_sha256:hash(Buffer.from(deleteLines.at(-1))),contract_recovery_id:crypto.randomUUID(),recorded_at:new Date().toISOString()})+'\n');
  const changedArgs=reconcileArgs();changedArgs[changedArgs.indexOf('-DeletionJournalFile')+1]=changedDelete;changedArgs[changedArgs.indexOf('-ExpectedDeletionJournalSha256')+1]=hash(fs.readFileSync(changedDelete));
  rejected('RECOVERY_ALREADY_RECONCILED_WITH_DIFFERENT_APPROVAL',changedArgs,counterConfig);
  assert.equal(sql(restorePort,counterName,'SELECT model_recovery_counters_ready FROM pilot_instance WHERE id=1'),'0');
  const before=sql(restorePort,counterName,'SELECT SUM(attempts),SUM(consumed_tokens),SUM(uncertain_tokens) FROM model_daily_usage');await launch(counterName,'counter_admin','RecoveredAdmin2026!!','identifier counters must be finalized');
  const result=successful('Reconcile',reconcileArgs(),counterConfig);assert.equal(result.already_reconciled,true);assert.equal(result.resumed_counters,true);assert.equal(sql(restorePort,counterName,'SELECT SUM(attempts),SUM(consumed_tokens),SUM(uncertain_tokens) FROM model_daily_usage'),before);
  assert.equal(sql(restorePort,counterName,"SELECT COUNT(*) FROM audit WHERE action='Recovery security reconciliation'"),'1');assert.equal(sql(restorePort,counterName,'SELECT model_recovery_counters_ready FROM pilot_instance WHERE id=1'),'1');assert.equal(calls,6);
 });
 await step('一个请求恢复出多次未决调用时，明确核对全部尝试且不退还未知预算',async()=>{
  const restored=await launch(counterName,'counter_admin','RecoveredAdmin2026!!'),session=await login(restored.base,'counter_admin','RecoveredAdmin2026!!');
  assert.equal(sql(restorePort,counterName,"SELECT COUNT(*) FROM review_attempts WHERE request_id="+futureRequest+" AND status='UNCERTAIN' AND resolution IS NULL"),'2');
  const held=sql(restorePort,counterName,'SELECT SUM(uncertain_tokens) FROM model_daily_usage');
  assert.equal((await api(restored.base,session,'POST','/api/review-requests/'+futureRequest+'/resolve',{resolution:'failed',reason:'仅虚构：逐笔核对全部未决调用及费用后允许明确重试',billing_acknowledged:true})).status,200);
  assert.equal(sql(restorePort,counterName,"SELECT COUNT(*) FROM review_attempts WHERE request_id="+futureRequest+" AND status='UNCERTAIN' AND resolution='failed'"),'2');
  assert.equal(sql(restorePort,counterName,'SELECT SUM(uncertain_tokens) FROM model_daily_usage'),held);await new Promise(resolve=>setTimeout(resolve,1200));assert.equal(calls,6);
 });
 fs.writeFileSync(path.join(out,'model-recovery-result.json'),JSON.stringify({verified_at:new Date().toISOString(),result:'PASS',passed:steps.length,steps,artifact_sha256:hash(fs.readFileSync(jar)),schema_version:19,real_supplier_calls:0,loopback_supplier_calls:calls,source_connection_port_during_reconcile:1,source_supplier_calls_before_restore:5,synthetic_rollback_claims:1,automatic_supplier_retries:0},null,2));
}catch(error){fs.writeFileSync(path.join(out,'model-recovery-result.json'),JSON.stringify({result:'FAIL',passed:steps.length,steps,error:error.stack},null,2));console.error(error);process.exitCode=1;}
finally{if(hold){hold();hold=null;}for(const child of [...children])await stop(child);supplier.closeAllConnections?.();supplier.close();for(const schema of created)sql(restorePort,'','DROP DATABASE '+schema);if(probeCreated)sql(restorePort,'',"DROP USER '"+probe+"'@'127.0.0.1'");if(prepared)sql(sourcePort,'zhishen_test',tables.map(table=>'DELETE FROM '+table+';').join('\n'));}})();
