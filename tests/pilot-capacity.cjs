/* Fixed fictional workload. Only the isolated loopback zhishen_test schema is reset. */
const fs=require('node:fs'),path=require('node:path'),http=require('node:http'),os=require('node:os'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {spawn,spawnSync}=require('node:child_process');
const root=path.resolve(__dirname,'..'),jar=path.resolve(process.env.APP_JAR||'.runtime/p4-model-build/target/contract-site-6.0.0.jar');
assert.equal(process.env.RUN_CAPACITY_TESTS,'true');
// P0 保护：清理入口只允许专用测试实例（端口 13317/13318 + server_uuid/数据目录/auto.cnf 三重校验，拒绝 13316 与业务库）
const dbPort=require('./test-instance-guard').assertSafeTestInstance().port;
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD);
const out=path.join(root,'verification/p4-capacity'),run=fs.mkdtempSync(path.join(root,'.runtime/capacity-'));fs.mkdirSync(out,{recursive:true});
const hash=data=>crypto.createHash('sha256').update(data).digest('hex'),artifactHash=hash(fs.readFileSync(jar));
const workload={sessions:10,contracts_per_session:10,paragraphs_per_manual_version:20,operations_per_session:50,manual_operations:500,version_writes:100,request_mix:['bootstrap','detail','self','export','new_version'],ai_requests:10,worker_concurrency:2,fixture_delay_ms:250};
const thresholds={http_p95_ms:1500,http_p99_ms:3000,http_error_count:0,ai_submit_p95_ms:1500,ai_end_to_end_max_ms:20000,expected_supplier_calls:10};
const plan={created_at:new Date().toISOString(),artifact_sha256:artifactHash,environment:'synthetic-test',workload,thresholds,scope:'Local application HTTP and loopback supplier; no TLS/browser/real-supplier throughput claim'};
fs.writeFileSync(path.join(out,'workload-plan.json'),JSON.stringify(plan,null,2));
const planHash=hash(fs.readFileSync(path.join(out,'workload-plan.json')));
const tables=['review_worker_health','model_bill_records','model_cost_ledger','review_attempts','model_daily_usage','favorites','audit','sessions','notifications','comments','task_events','contract_members','tasks','review_requests','reports','contract_files','versions','contracts','projects','user_invitations','users','pilot_instance'];
function sql(statement){const result=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h','127.0.0.1','-P',String(dbPort),'-u',process.env.DB_USER,'--default-character-set=utf8mb4','--batch','--raw','--skip-column-names','zhishen_test'],{input:statement,encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});assert.equal(result.status,0,'Isolated test SQL failed');return result.stdout.trim();}
const sample=Object.values(JSON.parse(fs.readFileSync(path.join(root,'src/main/resources/fixtures/mock-fixtures.json'),'utf8'))).find(row=>row.sample_id==='A');
let calls=0,active=0,maximumActive=0,app,base,prepared=false;const fixtureErrors=[],steps=[],measurements=[];
const supplier=http.createServer((req,res)=>{let body='';req.on('data',part=>body+=part);req.on('end',()=>{
 try{assert.equal(req.url,'/chat/completions');const payload=JSON.parse(body);assert.equal(payload.model,'test-model');assert.deepEqual(JSON.parse(payload.messages[1].content).contract_paragraphs.map(row=>row.text),sample.paragraphs);}
 catch(error){fixtureErrors.push(error.message);res.writeHead(400);res.end();return;}
 calls++;active++;maximumActive=Math.max(maximumActive,active);setTimeout(()=>{active--;res.writeHead(200,{'Content-Type':'application/json'});res.end(JSON.stringify({model:'test-model',choices:[{finish_reason:'stop',message:{content:JSON.stringify(sample.model_output)}}],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}}));},workload.fixture_delay_ms);
});});
async function api(session,method,route,data){const started=performance.now(),response=await fetch(base+route,{method,headers:{'Content-Type':'application/json',...(session?{Cookie:session.cookie,'X-CSRF-Token':session.csrf}:{})},body:data===undefined?undefined:JSON.stringify(data),signal:AbortSignal.timeout(10000)});const body=await response.json();return{status:response.status,body,cookie:response.headers.get('set-cookie')?.split(';')[0],ms:performance.now()-started};}
async function login(username){const response=await api(null,'POST','/api/login',{username,password:'SyntheticCapacity2026!!'});assert.equal(response.status,200);return{cookie:response.cookie,csrf:response.body.csrf};}
async function stop(){if(!app||app.exitCode!==null||app.signalCode!==null)return;await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Owned JVM shutdown timeout')),10000);app.once('exit',()=>{clearTimeout(timer);resolve();});app.kill();});}
async function step(name,fn){await fn();steps.push(name);console.log('PASS '+name);}
const stats=values=>{const sorted=[...values].sort((a,b)=>a-b),percentile=p=>sorted[Math.ceil(sorted.length*p)-1];return{count:sorted.length,min_ms:sorted[0],p50_ms:percentile(.5),p95_ms:percentile(.95),p99_ms:percentile(.99),max_ms:sorted.at(-1)};};
const content=tag=>Array.from({length:20},(_,i)=>'虚构技术服务条款 '+(i+1)+'：仅用于本机容量回归 '+tag+'，不包含客户或个人数据。').join('\n');
const record={verified_at:plan.created_at,result:'RUNNING',artifact_sha256:artifactHash,workload_plan_sha256:planHash,environment:'synthetic-test',workload,thresholds,real_supplier_calls:0,steps};
(async()=>{try{
 sql(tables.map(table=>'DELETE FROM '+table+';').join('\n'));prepared=true;await new Promise(resolve=>supplier.listen(0,'127.0.0.1',resolve));
 const endpoint='http://127.0.0.1:'+supplier.address().port+'/chat/completions',approvalFile=path.join(run,'approval.json');
 const approval={format_version:1,environment:'synthetic-test',state:'approved',approval_reference:'DEMO-CAPACITY-001',client_id:'client-a',contract_category:'技术服务',provider:'http-compatible',endpoint,model:'test-model',prompt_version:'contract-review-v1',policy_version:'v4.0',approved_by:'DEMO-OPERATOR',approved_at:new Date(Date.now()-60000).toISOString(),expires_at:new Date(Date.now()+3600000).toISOString(),supplier_terms_reference:'DEMO-TERMS-001',data_authorization_reference:'DEMO-AUTH-001',quality_acceptance_reference:'DEMO-QUALITY-001',cost_approval_reference:'DEMO-COST-001'};fs.writeFileSync(approvalFile,JSON.stringify(approval));
 app=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',jar],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,SERVER_PORT:'0',DEMO_ENABLED:'false',APP_PUBLIC_ORIGIN:'',SESSION_SECURE:'false',APP_PILOT_ENABLED:'true',APP_PILOT_CLIENT_ID:'client-a',APP_PILOT_CONTRACT_CATEGORY:'技术服务',APP_PILOT_ADMIN_USERNAME:'capacity_admin',APP_PILOT_ADMIN_PASSWORD:'SyntheticCapacity2026!!',APP_PILOT_REVIEW_ENABLED:'true',APP_PILOT_REVIEW_APPROVAL_FILE:approvalFile,APP_PILOT_REVIEW_APPROVAL_SHA256:hash(fs.readFileSync(approvalFile)),APP_PILOT_MODEL_JOURNAL:path.join(run,'model.jsonl'),APP_PILOT_DELETION_JOURNAL:path.join(run,'deletions.jsonl'),REVIEW_PROVIDER:'http',REVIEW_EXTERNAL_ENABLED:'true',MODEL_ENDPOINT:endpoint,MODEL_NAME:'test-model',MODEL_API_KEY:'synthetic-key',DEEPSEEK_API_KEY:'',MODEL_ALLOW_LOCAL_HTTP:'true',REVIEW_ASYNC_ENABLED:'true',REVIEW_WORKER_ENABLED:'true',REVIEW_MAX_CONCURRENT:'2',MODEL_COST_ENABLED:'true',MODEL_INPUT_PRICE_PER_MILLION:'1',MODEL_OUTPUT_PRICE_PER_MILLION:'2'}});
 const log=fs.createWriteStream(path.join(run,'server.log'));app.stdout.pipe(log);app.stderr.pipe(log);
 base=await new Promise((resolve,reject)=>{let output='';const timer=setTimeout(()=>reject(new Error('JVM readiness timeout')),60000);app.stdout.on('data',part=>{output+=part;const match=output.match(/Tomcat started on port (\d+)/);if(match&&output.includes('Started ContractApplication')){clearTimeout(timer);resolve('http://127.0.0.1:'+match[1]);}});app.once('error',reject);app.once('exit',()=>{clearTimeout(timer);reject(new Error('JVM exited before readiness'));});});
 const admin=await login('capacity_admin'),sessions=[admin],contracts=[],exportVersions=[],aiVersions=[];
 await step('10 个独立会话和 100 份虚构合同通过实际邀请及建档 API 创建',async()=>{
  for(let i=1;i<10;i++){const username='capacity_user_'+i,invitation=await api(admin,'POST','/api/invitations',{username,role:'member',name:'虚构容量成员 '+i});assert.equal(invitation.status,200);assert.equal((await api(null,'POST','/api/invitations/accept',{token:invitation.body.invitation_token,new_password:'SyntheticCapacity2026!!'})).status,200);sessions.push(await login(username));}
  for(let i=0;i<10;i++){contracts[i]=[];for(let j=0;j<10;j++){const created=await api(sessions[i],'POST','/api/contracts',{title:'虚构容量 '+i+'-'+j,category:'技术服务',client_id:'client-a',authorization_reference:'DEMO-CAPACITY-AUTH',content:j===0?sample.paragraphs.join('\n'):content(i+'-'+j)});assert.equal(created.status,200);contracts[i].push(created.body.id);}}
  assert.equal(sql('SELECT COUNT(*) FROM contracts'),'100');assert.equal(sql('SELECT COUNT(*) FROM versions'),'100');
 });
 for(let i=0;i<10;i++){const detail=await api(sessions[i],'GET','/api/contracts/'+contracts[i][1]);assert.equal(detail.status,200);exportVersions[i]=detail.body.versions[0].id;const aiDetail=await api(sessions[i],'GET','/api/contracts/'+contracts[i][0]);assert.equal(aiDetail.status,200);aiVersions[i]=aiDetail.body.versions[0].id;}
 await step('10 个并发用户完成 500 次混合请求，含 100 次版本写入',async()=>{
  const started=performance.now();await Promise.all(sessions.map(async(session,i)=>{for(let j=0;j<50;j++){
   const cid=contracts[i][j%9+1];let route,method='GET',data;
   switch(j%5){case 0:route='/api/bootstrap';break;case 1:route='/api/contracts/'+cid;break;case 2:route='/api/me';break;
    case 3:route='/api/contracts/'+contracts[i][1]+'/versions/'+exportVersions[i]+'/export';break;
    case 4:method='POST';route='/api/contracts/'+cid+'/versions';data={content:content(i+'-revision-'+j),note:'虚构容量变更'};break;}
   const response=await api(session,method,route,data);measurements.push({kind:j%5,status:response.status,ms:response.ms});
  }}));record.http_elapsed_ms=performance.now()-started;record.http=stats(measurements.map(m=>m.ms));record.http_error_count=measurements.filter(m=>m.status!==200).length;record.http_operations_per_second=500/(record.http_elapsed_ms/1000);
  record.http_by_kind=workload.request_mix.map((kind,i)=>({kind,...stats(measurements.filter(m=>m.kind===i).map(m=>m.ms))}));
  assert.equal(measurements.length,500);assert.equal(record.http_error_count,thresholds.http_error_count);assert.ok(record.http.p95_ms<=thresholds.http_p95_ms);assert.ok(record.http.p99_ms<=thresholds.http_p99_ms);
  assert.equal(sql('SELECT COUNT(*) FROM versions'),'200');
 });
 await step('10 个 AI 队列请求按并发 2 完成，日志和用量无重复',async()=>{
  const submissions=await Promise.all(sessions.map(async(session,i)=>{const started=performance.now(),response=await api(session,'POST','/api/contracts/'+contracts[i][0]+'/review',{version_id:aiVersions[i],external_processing_consent:true});assert.equal(response.status,202,JSON.stringify(response.body));return{i,started,submit_ms:response.ms};}));
  const pending=new Map(submissions.map(item=>[item.i,item])),completed=[];
  while(pending.size){for(const [i,item] of pending){const detail=await api(sessions[i],'GET','/api/contracts/'+contracts[i][0]);assert.equal(detail.status,200);const request=detail.body.review_requests[0];assert.ok(request);assert.ok(['QUEUED','RUNNING','SUCCEEDED'].includes(request.status));if(request.status==='SUCCEEDED'){assert.equal(detail.body.reports.length,1);completed.push(performance.now()-item.started);pending.delete(i);}assert.ok(performance.now()-item.started<=thresholds.ai_end_to_end_max_ms);}if(pending.size)await new Promise(resolve=>setTimeout(resolve,100));}
  record.ai_submit=stats(submissions.map(item=>item.submit_ms));record.ai_end_to_end=stats(completed);record.loopback_supplier_calls=calls;record.maximum_active_fixture_calls=maximumActive;
  assert.ok(record.ai_submit.p95_ms<=thresholds.ai_submit_p95_ms);assert.equal(calls,10);assert.ok(maximumActive<=2&&maximumActive>=1);assert.deepEqual(fixtureErrors,[]);
  assert.equal(sql("SELECT COUNT(*),COUNT(DISTINCT invocation_id),SUM(total_tokens) FROM review_attempts WHERE status='SUCCEEDED'"),'10\t10\t300');assert.equal(sql('SELECT SUM(attempts),SUM(consumed_tokens),SUM(reserved_tokens),SUM(uncertain_tokens) FROM model_daily_usage'),'10\t300\t0\t0');
  const events=fs.readFileSync(path.join(run,'model.jsonl'),'utf8').trim().split('\n').map(line=>JSON.parse(line));assert.equal(events.length,20);assert.equal(events.filter(event=>event.type==='CLAIM').length,10);assert.equal(events.filter(event=>event.type==='DISPATCH').length,10);
 });
 await step('负载后权限隔离与就绪状态正常',async()=>{assert.equal((await api(sessions[1],'GET','/api/contracts/'+contracts[2][0])).status,404);assert.equal((await api(null,'GET','/api/health/ready')).status,200);});
 record.result='PASS';record.host={platform:os.platform(),architecture:os.arch(),logical_cpus:os.cpus().length,total_memory_bytes:os.totalmem(),node:process.version};record.database_version=sql('SELECT VERSION()');
}catch(error){record.result='FAIL';record.error=error.message;console.error(error);process.exitCode=1;}finally{
 try{await stop();await new Promise(resolve=>supplier.close(resolve));if(prepared)sql(tables.map(table=>'DELETE FROM '+table+';').join('\n'));record.cleanup_completed=true;}catch(error){record.result='FAIL';record.cleanup_completed=false;record.cleanup_error=error.message;console.error(error);process.exitCode=1;}
 record.verified_at=new Date().toISOString();record.test_source_sha256=hash(fs.readFileSync(__filename));fs.writeFileSync(path.join(out,'capacity-result.json'),JSON.stringify(record,null,2));
}})();
