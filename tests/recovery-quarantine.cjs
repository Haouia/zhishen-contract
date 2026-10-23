/* Restores a stale synthetic snapshot only into a new database on the isolated restore server. */
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {spawn,spawnSync}=require('node:child_process');
const root=path.resolve(__dirname,'..'),ops=path.join(root,'scripts','pilot-recovery.ps1');
assert.equal(process.env.RUN_RECOVERY_TESTS,'true');assert.ok(fs.existsSync(ops),'Recovery operations script is missing');
// P0 保护：source 必须是专用测试实例（拒绝 13316 与业务实例；端口 13317/13318 + server_uuid/数据目录/auto.cnf 校验）
const guard=require('./test-instance-guard');
const sourcePort=guard.assertSafeTestInstance().port;
const restorePort=Number(process.env.RESTORE_PORT||(sourcePort===13317?13318:13317));
assert.ok([13317,13318].includes(restorePort)&&restorePort!==sourcePort,'Dedicated restore port (RESTORE_PORT) required and must differ from the test instance port');
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD&&process.env.BACKUP_PASSPHRASE_FILE);
const mysql=process.env.MYSQL_BIN||'mysql',pwsh=process.env.POWERSHELL_BIN||'pwsh';
const jar=path.resolve(process.env.APP_JAR||path.join(root,'.runtime/p4-model-build/target/contract-site-6.0.0.jar'));
const evidenceDirectory=process.env.RECOVERY_EVIDENCE_DIRECTORY||'p4-model';assert.match(evidenceDirectory,/^(?:p[0-9](?:-[a-z0-9]+)*|ai-assistant)$/);
const run=path.join(root,'.runtime','recovery-'+crypto.randomUUID()),out=path.join(root,'verification',evidenceDirectory);fs.mkdirSync(run,{recursive:true});fs.mkdirSync(out,{recursive:true});
const restoreName='zhishen_restore_'+crypto.randomBytes(8).toString('hex');
const journalFile=path.join(run,'independent-deletions.jsonl');let journalDigest,journalTimestamp,offlineConfigPath;
const modelJournalFile=path.join(run,'independent-model.jsonl');fs.writeFileSync(modelJournalFile,'');
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','favorites','audit','sessions','notifications','comments','task_events','contract_members','tasks','review_requests','reports','contract_files','versions','contracts','projects','user_invitations','users','pilot_instance'];
function sql(port,schema,statement){
 const result=spawnSync(mysql,['--no-defaults','--protocol=TCP','-h','127.0.0.1','-P',String(port),'-u',port===sourcePort?process.env.DB_USER:'root','--default-character-set=utf8mb4','--batch','--raw','--skip-column-names',...(schema?[schema]:[]),'-e',statement],{encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:port===sourcePort?process.env.DB_PASSWORD:''}});
 assert.equal(result.status,0,'Isolated SQL operation failed');return result.stdout.trim();
}
function operation(mode,args=[],configuration=configPath){
 const result=spawnSync(pwsh,['-NoProfile','-File',ops,'-Mode',mode,'-ConfigurationFile',configuration,...args],{encoding:'utf8',windowsHide:true,timeout:120000,env:{...process.env,RESTORE_DB_USER:'root',RESTORE_DB_PASSWORD:''}});
 assert.equal(result.status,0,'Recovery operation failed: '+(result.stderr||result.error));return JSON.parse(result.stdout.replace(/^\uFEFF/,'').trim());
}
function rejectOperation(mode,args,expected,configuration=configPath){
 const result=spawnSync(pwsh,['-NoProfile','-File',ops,'-Mode',mode,'-ConfigurationFile',configuration,...args],{encoding:'utf8',windowsHide:true,timeout:120000,env:{...process.env,RESTORE_DB_USER:'root',RESTORE_DB_PASSWORD:''}});
 assert.notEqual(result.status,0,'Unsafe recovery operation was accepted');
 assert.ok(result.stderr.includes(expected),'Recovery must reject the intended condition');
}
const children=new Set(),steps=[];let targetCreated=false,largeTargetCreated=false,sourcePrepared=false,config,configPath,source,restored,sourceBase,restoredBase;
async function stop(child){if(!child||child.exitCode!==null)return;await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Owned JVM shutdown timed out')),10000);child.once('exit',()=>{clearTimeout(timer);resolve()});child.kill('SIGKILL');});}
async function launch(target,username='pilot_admin',password='PilotTest2026!!',blocked=false){
 const url=target?process.env.TEST_DB_URL.replace(':'+sourcePort+'/zhishen_test',':'+restorePort+'/'+restoreName):process.env.TEST_DB_URL;
 const child=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',jar],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:url,DB_USER:target?'root':process.env.DB_USER,DB_PASSWORD:target?'':process.env.DB_PASSWORD,SERVER_PORT:'0',APP_PUBLIC_ORIGIN:'',SESSION_SECURE:'false',APP_PILOT_ENABLED:'true',APP_PILOT_CLIENT_ID:'client-a',APP_PILOT_ADMIN_USERNAME:username,APP_PILOT_ADMIN_PASSWORD:password,APP_PILOT_REVIEW_ENABLED:'false',APP_PILOT_DELETION_JOURNAL:journalFile,APP_PILOT_MODEL_JOURNAL:modelJournalFile,DEMO_ENABLED:'false',REVIEW_PROVIDER:'mock',REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',MODEL_API_KEY:'',DEEPSEEK_API_KEY:''}});children.add(child);child.on('exit',()=>children.delete(child));
 let output='';child.stdout.on('data',chunk=>output+=chunk.toString());child.stderr.on('data',chunk=>output+=chunk.toString());
 if(blocked){await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Quarantined JVM did not stop')),30000);child.once('exit',code=>{clearTimeout(timer);try{assert.notEqual(code,0);assert.doesNotMatch(output,/Tomcat started on port/);assert.ok(output.includes(blocked),'Startup must stop for the intended recovery gate');resolve()}catch(error){reject(error)}});child.once('error',reject)});return;}
 const base=await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('JVM startup timed out')),45000);child.stdout.on('data',()=>{const match=output.match(/Tomcat started on port (\d+)/);if(match&&output.includes('Started ContractApplication')){clearTimeout(timer);resolve('http://127.0.0.1:'+match[1])}});child.once('error',reject);child.once('exit',()=>{clearTimeout(timer);reject(new Error('JVM exited before readiness'))})});return{child,base};
}
async function request(base,session,method,url,body){const response=await fetch(base+url,{method,headers:{...(session?{Cookie:session.cookie,'X-CSRF-Token':session.csrf}:{}),...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});return{status:response.status,body:await response.json(),cookie:response.headers.get('set-cookie')};}
async function login(base,username,password){const result=await request(base,null,'POST','/api/login',{username,password});assert.equal(result.status,200);return{cookie:result.cookie.split(';')[0],csrf:result.body.csrf};}
async function step(name,runStep){await runStep();steps.push(name);console.log('PASS '+name);}
async function concurrentReconcile(args){
 const holder=spawn(mysql,['--no-defaults','--protocol=TCP','-h','127.0.0.1','-P',String(restorePort),'-u','root','--batch','--raw','--skip-column-names','--unbuffered',restoreName],{windowsHide:true,env:{...process.env,MYSQL_PWD:''}});
 const holderExit=new Promise(resolve=>holder.once('exit',resolve));
 const locked=new Promise((resolve,reject)=>{let output='';const timer=setTimeout(()=>reject(new Error('Recovery lock fixture timed out')),10000);holder.stdout.on('data',data=>{output+=data.toString();const match=output.match(/LOCKED:(\d+)/);if(match){clearTimeout(timer);resolve(Number(match[1]));}});holder.once('error',reject);holder.once('exit',()=>{clearTimeout(timer);reject(new Error('Recovery lock fixture exited before acquisition'));});});
 holder.stdin.write("START TRANSACTION; SELECT id FROM pilot_instance WHERE id=1 FOR UPDATE; SELECT CONCAT('LOCKED:',CONNECTION_ID());\n");
 const pending=[],outcomes=[];try{
  const connection=await locked;
  for(let i=0;i<2;i++)pending.push(new Promise((resolve,reject)=>{const child=spawn(pwsh,['-NoProfile','-File',ops,'-Mode','Reconcile','-ConfigurationFile',offlineConfigPath,...args],{windowsHide:true,env:{...process.env,RESTORE_DB_USER:'root',RESTORE_DB_PASSWORD:''}});let output='',error='';child.stdout.on('data',data=>output+=data.toString());child.stderr.on('data',data=>error+=data.toString());child.once('error',reject);child.once('exit',code=>{const result={code,output,error};outcomes.push(result);resolve(result);});}));
  let waiting=false;
  for(let i=0;i<120;i++){if(Number(sql(restorePort,'',`SELECT COUNT(*) FROM performance_schema.data_lock_waits WHERE BLOCKING_THREAD_ID=(SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=${connection})`))>=1&&outcomes.some(result=>result.code!==0&&result.error.includes('RECOVERY_BUSY'))){waiting=true;break;}await new Promise(resolve=>setTimeout(resolve,250));}
  assert.ok(waiting,'One operator must hold the recovery mutex while the other is rejected');
  holder.stdin.end('ROLLBACK;\n');await holderExit;
  const results=await Promise.all(pending);assert.equal(results.filter(result=>result.code===0).length,1,'Only one operator may complete recovery reconciliation');
  assert.match(results.find(result=>result.code!==0).error,/RECOVERY_BUSY/);
  assert.equal(sql(restorePort,restoreName,"SELECT COUNT(*) FROM audit WHERE action='Recovery security reconciliation'"),'1');
  return JSON.parse(results.find(result=>result.code===0).output);
 }finally{if(!holder.stdin.writableEnded)holder.stdin.end('ROLLBACK;\n');await holderExit;await Promise.allSettled(pending);}
}
(async()=>{try{
 const restoreIdentity=guard.queryIdentity(restorePort,{user:'root'});assert.equal(restoreIdentity.port,restorePort);assert.notEqual(restoreIdentity.serverUuid,guard.BUSINESS_SERVER_UUID,'Restore instance must not be the business instance');assert.match(restoreIdentity.dataDir,/mysql-c4-restore/);
 sql(sourcePort,'zhishen_test',tables.map(table=>'DELETE FROM '+table+';').join('\n'));
 sourcePrepared=true;
 ({child:source,base:sourceBase}=await launch(false));
 const admin=await login(sourceBase,'pilot_admin','PilotTest2026!!');
 const sourceIdentity=sql(sourcePort,'zhishen_test','SELECT @@server_uuid; SELECT instance_id FROM pilot_instance WHERE id=1').split(/\r?\n/),restoreUuid=sql(restorePort,'','SELECT @@server_uuid');
 config={environment:'synthetic-test',client_id:'client-a',pilot_instance_id:sourceIdentity[1],expected_schema_version:19,candidate_jar:jar,candidate_sha256:crypto.createHash('sha256').update(fs.readFileSync(jar)).digest('hex'),source:{host:'127.0.0.1',port:sourcePort,database:'zhishen_test',server_uuid:sourceIdentity[0]},restore:{host:'127.0.0.1',port:restorePort,database:restoreName,server_uuid:restoreUuid},backup_directory:path.join(run,'encrypted'),passphrase_file:process.env.BACKUP_PASSPHRASE_FILE,key_id:'synthetic-p4-v1',gpg_bin:process.env.GPG_BIN,mysql_bin:mysql,mysqldump_bin:path.join(path.dirname(mysql),'mysqldump.exe')};
 configPath=path.join(run,'configuration.json');fs.writeFileSync(configPath,JSON.stringify(config));
 async function invitedMember(username,name,role,password){const invitation=await request(sourceBase,admin,'POST','/api/invitations',{username,name,role});assert.equal(invitation.status,200);assert.equal((await request(sourceBase,null,'POST','/api/invitations/accept',{token:invitation.body.invitation_token,new_password:password})).status,200);return invitation.body.id;}
 const viewer=await invitedMember('snapshot_viewer','虚构查看成员','member','OriginalViewer2026!!');
 const reviewer=await invitedMember('snapshot_reviewer','虚构复核成员','reviewer','OriginalReviewer2026!!');
 async function contract(title){const result=await request(sourceBase,admin,'POST','/api/contracts',{title,category:'技术服务',content:title+'虚构正文',client_id:'client-a',authorization_reference:'DEMO-RECOVERY-001'});assert.equal(result.status,200);return result.body.id;}
 const keep=await contract('虚构保留合同'),pending=await contract('虚构待处理合同');let deleted,oldViewer,oldReviewer,taskId,backup,security,minimum,pendingInvitation;
 function reconcileArgs(includeSecurity=true){return [...(includeSecurity?['-SecurityStateFile',security.artifact]:[]),'-MinimumSecurityTimestamp',minimum,'-RecoveryReference','DEMO-RECOVERY-003','-DeletionJournalFile',journalFile,'-ExpectedDeletionJournalSha256',journalDigest,'-DeletionCheckpointTimestamp',journalTimestamp,'-ModelJournalFile',modelJournalFile,'-ExpectedModelJournalSha256',crypto.createHash('sha256').update(fs.readFileSync(modelJournalFile)).digest('hex'),'-ModelCheckpointTimestamp',journalTimestamp];}
 await step('旧快照含原件、已完成复核、待处理任务和有效授权',async()=>{
  const form=()=>{const data=new FormData();data.append('file',new Blob([fs.readFileSync(path.join(root,'tests/fixtures/recovery.docx'))],{type:'application/vnd.openxmlformats-officedocument.wordprocessingml.document'}),'recovery.docx');data.append('client_id','client-a');data.append('category','技术服务');data.append('authorization_reference','DEMO-RECOVERY-002');return data;};
  let response=await fetch(sourceBase+'/api/docx/preview',{method:'POST',headers:{Cookie:admin.cookie,'X-CSRF-Token':admin.csrf},body:form()});assert.equal(response.status,200);const preview=await response.json();const data=form();data.append('title','虚构待删除原件合同');data.append('sha256',preview.sha256);
  response=await fetch(sourceBase+'/api/docx/contracts',{method:'POST',headers:{Cookie:admin.cookie,'X-CSRF-Token':admin.csrf},body:data});assert.equal(response.status,200);deleted=(await response.json()).id;
  assert.equal((await request(sourceBase,admin,'POST','/api/contracts/'+keep+'/members',{username:'snapshot_viewer'})).status,200);
  oldViewer=await login(sourceBase,'snapshot_viewer','OriginalViewer2026!!');oldReviewer=await login(sourceBase,'snapshot_reviewer','OriginalReviewer2026!!');
  for(const cid of [keep,pending]){assert.equal((await request(sourceBase,admin,'POST','/api/contracts/'+cid+'/tasks',{title:'虚构恢复复核',assignee_id:reviewer,due_date:'2099-01-01'})).status,200);const detail=(await request(sourceBase,admin,'GET','/api/contracts/'+cid)).body;taskId=detail.tasks[0].id;if(cid===keep)assert.equal((await request(sourceBase,oldReviewer,'PATCH','/api/tasks/'+taskId,{status:'approved',decision:'仅虚构恢复验收'})).status,200);}
  pendingInvitation=await request(sourceBase,admin,'POST','/api/invitations',{username:'snapshot_pending',name:'虚构未领取邀请',role:'member'});assert.equal(pendingInvitation.status,200);
  const early=await contract('虚构快照前删除合同');assert.equal((await request(sourceBase,admin,'DELETE','/api/contracts/'+early)).status,200);
  backup=operation('Backup');assert.ok(fs.existsSync(backup.artifact),'Backup output must preserve the Chinese artifact path');assert.equal(backup.recovery_state,'required');assert.equal(sql(sourcePort,'zhishen_test','SELECT recovery_state FROM pilot_instance WHERE id=1'),'ready');
 });
 await step('快照后删除合同、撤权和停用，并冻结源进程',async()=>{
  assert.equal((await request(sourceBase,admin,'DELETE','/api/contracts/'+deleted)).status,200);
  assert.equal((await request(sourceBase,admin,'DELETE','/api/users/'+pendingInvitation.body.id+'/invitation')).status,200);
  assert.equal((await request(sourceBase,admin,'DELETE','/api/contracts/'+keep+'/members/'+viewer)).status,200);
  assert.equal((await request(sourceBase,admin,'PATCH','/api/users/'+viewer,{active:false})).status,200);
  assert.equal((await request(sourceBase,admin,'POST','/api/tasks/'+taskId+'/cancel',{reason:'虚构恢复检查点前取消'})).status,200);
  assert.equal((await request(sourceBase,admin,'POST','/api/password',{old_password:'PilotTest2026!!',new_password:'CurrentAdmin2026!!'})).status,200);
  await stop(source);minimum=sql(sourcePort,'zhishen_test',"SELECT DATE_FORMAT(UTC_TIMESTAMP(6),'%Y-%m-%dT%H:%i:%s.%fZ')");security=operation('ExportSecurityState');assert.ok(fs.existsSync(security.artifact),'Security checkpoint output must preserve the Chinese artifact path');
  journalDigest=crypto.createHash('sha256').update(fs.readFileSync(journalFile)).digest('hex');journalTimestamp=new Date().toISOString();
  offlineConfigPath=path.join(run,'offline-source.json');fs.writeFileSync(offlineConfigPath,JSON.stringify({...config,source:{...config.source,port:1}}));
 });
 await step('旧快照恢复后保持隔离，原管理员配置也不能启动',async()=>{
  const result=operation('Restore',['-BackupFile',backup.artifact]);targetCreated=true;assert.equal(result.recovery_state,'required');rejectOperation('Restore',['-BackupFile',backup.artifact],'Refuse to overwrite an existing restore database');await launch(true,'pilot_admin','PilotTest2026!!','requires security reconciliation');
 });
 await step('过期安全检查点和错误实例均拒绝重放',async()=>{
  const stale=reconcileArgs();stale[stale.indexOf('-MinimumSecurityTimestamp')+1]=new Date(Date.parse(security.captured_at)+1000).toISOString();rejectOperation('Reconcile',stale,'RECOVERY_CHECKPOINT_STALE');
  const wrong=path.join(run,'wrong-instance.json');fs.writeFileSync(wrong,JSON.stringify({...config,pilot_instance_id:crypto.randomUUID()}));
  rejectOperation('Reconcile',reconcileArgs(),'IllegalArgumentException',wrong);
  assert.equal(sql(restorePort,restoreName,'SELECT recovery_state FROM pilot_instance WHERE id=1'),'required');
 });
 await step('缺失、过期、截断或篡改的独立删除检查点均不能解除隔离',async()=>{
  const absent=reconcileArgs(false);absent[absent.indexOf('-DeletionJournalFile')+1]=path.join(run,'missing.jsonl');rejectOperation('Reconcile',absent,'RECOVERY_JOURNAL_MISSING_OR_INVALID');
  const stale=reconcileArgs(false);stale[stale.indexOf('-DeletionCheckpointTimestamp')+1]=new Date(Date.parse(minimum)-1000).toISOString();rejectOperation('Reconcile',stale,'RECOVERY_CHECKPOINT_STALE');
  const bytes=fs.readFileSync(journalFile),lines=bytes.toString('utf8').trimEnd().split('\n');assert.equal(lines.length,2);
  const truncated=path.join(run,'truncated.jsonl');fs.writeFileSync(truncated,lines[0]+'\n');const args=reconcileArgs(false);args[args.indexOf('-DeletionJournalFile')+1]=truncated;rejectOperation('Reconcile',args,'RECOVERY_CHECKPOINT_DIGEST_MISMATCH');
  const altered=path.join(run,'altered.jsonl');fs.writeFileSync(altered,bytes.toString('utf8').replace('"reason":"manual"','"reason":"retention"'));args[args.indexOf('-DeletionJournalFile')+1]=altered;args[args.indexOf('-ExpectedDeletionJournalSha256')+1]=crypto.createHash('sha256').update(fs.readFileSync(altered)).digest('hex');rejectOperation('Reconcile',args,'IllegalArgumentException');
  const fork=path.join(run,'forked.jsonl'),first=JSON.parse(lines[0]),second=JSON.parse(lines[1]);first.reason='retention';const firstLine=JSON.stringify(first);second.previous_sha256=crypto.createHash('sha256').update(firstLine).digest('hex');fs.writeFileSync(fork,firstLine+'\n'+JSON.stringify(second)+'\n');args[args.indexOf('-DeletionJournalFile')+1]=fork;args[args.indexOf('-ExpectedDeletionJournalSha256')+1]=crypto.createHash('sha256').update(fs.readFileSync(fork)).digest('hex');rejectOperation('Reconcile',args,'RECOVERY_DELETION_JOURNAL_FORK');
  assert.equal(sql(restorePort,restoreName,'SELECT recovery_state FROM pilot_instance WHERE id=1'),'required');
 });
 await step('模型请求缺少调用证据时保持隔离，不猜测历史外发或费用状态',async()=>{
  sql(restorePort,restoreName,`INSERT INTO review_requests(contract_id,version_id,user_id,input_hash,provider,model_name,prompt_version,policy_version,status,started_at,updated_at) SELECT c.id,v.id,c.owner_id,REPEAT('0',64),'http-compatible','synthetic-recovery','synthetic-v1','synthetic-v1','RUNNING',UTC_TIMESTAMP(),UTC_TIMESTAMP() FROM contracts c JOIN versions v ON v.contract_id=c.id WHERE c.id=${keep}`);
  rejectOperation('Reconcile',reconcileArgs(false),'MODEL_RECOVERY_ATTEMPT_EVIDENCE_MISSING');
  assert.equal(sql(restorePort,restoreName,"SELECT recovery_state FROM pilot_instance WHERE id=1; SELECT COUNT(*) FROM review_requests WHERE status='RUNNING'").split(/\r?\n/).join(','),'required,1');
  sql(restorePort,restoreName,'DELETE FROM review_requests WHERE contract_id='+keep);
 });
 await step('合同请求已删除但独立用量账本仍存在时也保持隔离',async()=>{
  sql(restorePort,restoreName,`INSERT INTO model_daily_usage(user_id,usage_date,attempts) SELECT owner_id,UTC_DATE(),1 FROM contracts WHERE id=${keep}`);
  rejectOperation('Reconcile',reconcileArgs(false),'MODEL_RECOVERY_USAGE_EVIDENCE_MISSING');
  assert.equal(sql(restorePort,restoreName,'SELECT recovery_state FROM pilot_instance WHERE id=1'),'required');
  sql(restorePort,restoreName,'DELETE FROM model_daily_usage');
 });
 await step('并发核对仅一次生效，删除重放并作废旧安全状态',async()=>{
  const result=await concurrentReconcile(reconcileArgs(false));assert.equal(result.recovery_state,'reconciled');assert.equal(result.removed_contracts,1);assert.equal(result.deletion_sequence,2);assert.equal(result.deletion_journal_sha256,journalDigest);
  assert.equal(sql(restorePort,restoreName,'SELECT COUNT(*) FROM sessions; SELECT COUNT(*) FROM contract_members WHERE active=1; SELECT COUNT(*) FROM tasks WHERE status=\'pending\'; SELECT COUNT(*) FROM users WHERE active=1 OR credential_reset_required=0; SELECT COUNT(*) FROM contract_files;').split(/\r?\n/).join(','),'0,0,0,0,0');
  await launch(true,'pilot_admin','RecoveredAdmin2026!!','new administrator username');
 });
 await step('新管理员可读保留记录，旧账户和已删除原件不可访问',async()=>{
  ({child:restored,base:restoredBase}=await launch(true,'recovered_admin','RecoveredAdmin2026!!'));const recoveryAdmin=await login(restoredBase,'recovered_admin','RecoveredAdmin2026!!');
  assert.equal((await request(restoredBase,null,'POST','/api/login',{username:'pilot_admin',password:'PilotTest2026!!'})).status,401);assert.equal((await request(restoredBase,oldViewer,'GET','/api/me')).status,401);assert.equal((await request(restoredBase,oldReviewer,'GET','/api/me')).status,401);
  assert.equal((await request(restoredBase,null,'POST','/api/invitations/accept',{token:pendingInvitation.body.invitation_token,new_password:'RestoredInvite2026!!'})).status,400);
  assert.equal(sql(restorePort,restoreName,'SELECT COUNT(*) FROM user_invitations WHERE consumed_at IS NULL AND revoked_at IS NULL'),'0');
  const kept=await request(restoredBase,recoveryAdmin,'GET','/api/contracts/'+keep);assert.equal(kept.status,200);assert.equal(kept.body.tasks[0].status,'approved');assert.equal((await request(restoredBase,recoveryAdmin,'GET','/api/contracts/'+deleted)).status,404);
  assert.equal((await request(restoredBase,recoveryAdmin,'PATCH','/api/users/'+viewer,{active:true})).status,409);
  assert.equal((await request(restoredBase,recoveryAdmin,'POST','/api/users/'+viewer+'/reset-password',{new_password:'RecoveredViewer2026!!'})).status,409);
  const invitation=await request(restoredBase,recoveryAdmin,'POST','/api/users/'+viewer+'/invitation',{});assert.equal(invitation.status,200);
  assert.equal((await request(restoredBase,null,'POST','/api/invitations/accept',{token:invitation.body.invitation_token,new_password:'RecoveredViewer2026!!'})).status,200);
  const renewed=await login(restoredBase,'snapshot_viewer','RecoveredViewer2026!!');assert.equal((await request(restoredBase,renewed,'GET','/api/contracts/'+keep)).status,404);
  assert.equal((await request(restoredBase,recoveryAdmin,'POST','/api/contracts/'+keep+'/members',{username:'snapshot_viewer'})).status,200);assert.equal((await request(restoredBase,renewed,'GET','/api/contracts/'+keep)).status,200);
 });
 await step('源库连接不可用时，超过命令行长度的千条虚构意图仍可重放',async()=>{
  const records=fs.readFileSync(journalFile,'utf8').trimEnd().split('\n');let previous=crypto.createHash('sha256').update(records.at(-1)).digest('hex');
  for(let sequence=3;sequence<=1002;sequence++){const line=JSON.stringify({format:'pilot-deletion-journal-v1',client_id:'client-a',instance_id:config.pilot_instance_id,sequence,previous_sha256:previous,contract_recovery_id:crypto.randomUUID(),recorded_at:new Date().toISOString(),reason:'manual'});records.push(line);previous=crypto.createHash('sha256').update(line).digest('hex');}
  const large=path.join(run,'large-journal.jsonl');fs.writeFileSync(large,records.join('\n')+'\n');const digest=crypto.createHash('sha256').update(fs.readFileSync(large)).digest('hex');
  const largeConfig=path.join(run,'large-configuration.json');fs.writeFileSync(largeConfig,JSON.stringify({...config,source:{...config.source,port:1},restore:{...config.restore,database:restoreName+'_large'}}));
  operation('Restore',['-BackupFile',backup.artifact],largeConfig);largeTargetCreated=true;
  const args=reconcileArgs(false);args[args.indexOf('-DeletionJournalFile')+1]=large;args[args.indexOf('-ExpectedDeletionJournalSha256')+1]=digest;
  const result=operation('Reconcile',args,largeConfig);assert.equal(result.removed_contracts,1);assert.equal(result.deletion_sequence,1002);
  assert.equal(sql(restorePort,restoreName+'_large','SELECT COUNT(*) FROM contracts; SELECT deletion_sequence FROM pilot_instance WHERE id=1').split(/\r?\n/).join(','),'2,1002');
 });
 fs.writeFileSync(path.join(out,'quarantine-result.json'),JSON.stringify({verified_at:new Date().toISOString(),result:'PASS',passed:steps.length,steps,artifact_sha256:crypto.createHash('sha256').update(fs.readFileSync(jar)).digest('hex'),schema_version:19,external_model_calls:0,source_frozen_before_security_export:true,independent_journal:true,deletion_sequence:2,deleted_contracts_restored:0},null,2));
}catch(error){fs.writeFileSync(path.join(out,'quarantine-result.json'),JSON.stringify({result:'FAIL',passed:steps.length,steps,error:error.message},null,2));console.error(error);process.exitCode=1;}finally{for(const child of children)await stop(child);if(targetCreated)sql(restorePort,'','DROP DATABASE '+restoreName);if(largeTargetCreated)sql(restorePort,'','DROP DATABASE '+restoreName+'_large');if(sourcePrepared)sql(sourcePort,'zhishen_test',tables.map(table=>'DELETE FROM '+table+';').join('\n'));}})();
