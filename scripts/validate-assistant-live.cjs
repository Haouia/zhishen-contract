/* One fictional development campaign. Never resets a database, retries a call, or replaces its journal. */
const fs=require('node:fs'),path=require('node:path'),https=require('node:https'),net=require('node:net'),assert=require('node:assert/strict');
const {spawn,spawnSync}=require('node:child_process');
const {root,hash,sql,until,start,stop}=require('../tests/assistant-runtime.cjs');
assert.equal(process.env.RUN_ASSISTANT_LIVE_VALIDATION,'true','Explicit paid-development flag required');
assert.ok(process.env.DEEPSEEK_API_KEY,'Server-side key required');
const jar=path.resolve(process.env.APP_JAR||'target/contract-site-6.0.0.jar'),artifact=hash(fs.readFileSync(jar));
const datasetFile=path.join(root,'evaluation/assistant-development-v1.json'),datasetBytes=fs.readFileSync(datasetFile),dataset=JSON.parse(datasetBytes);
assert.equal(dataset.cases.length,12);assert.deepEqual(dataset.repeat_case_ids,['assistant-01','assistant-05','assistant-09']);
for(const sample of dataset.cases)assert.equal(hash(sample.content),sample.input_sha256);
for(const file of ['backend-tests.json','browser-result.json','assistant-recovery-result.json','https-proxy-result.json']){
 const gate=JSON.parse(fs.readFileSync(path.join(root,'verification/ai-assistant',file)));assert.equal(gate.result,'PASS');assert.equal(gate.artifact_sha256,artifact);
}
const run=path.join(root,'.runtime/assistant-live-001'),out=path.join(root,'verification/ai-assistant');fs.mkdirSync(run,{recursive:true});
const marker=path.join(run,'campaign-started.json'),journal=path.join(run,'model.jsonl'),deletions=path.join(run,'deletions.jsonl');
assert.ok(!fs.existsSync(marker),'Campaign already started; inspect persisted requests and journal manually, never reset it');
assert.ok(!fs.existsSync(journal)&&!fs.existsSync(deletions),'Existing campaign journal must be retained and reconciled');
assert.equal(sql('SELECT COUNT(*) FROM users'),'0','Only an empty isolated test database may start this campaign');
const policyFile=path.join(run,'policy.json'),approvalFile=path.join(run,'approval.json');
const policy={format_version:1,batch_id:'AI-ASSISTANT-DEV-001',state:'approved',environment:'synthetic-live',limit_cny:'30',max_calls:15,input_price_per_million:'2',output_price_per_million:'8',pricing_reference:'https://api-docs.deepseek.com/zh-cn/quick_start/pricing/',allowed_input_hashes:dataset.cases.map(c=>c.input_sha256)};
const approval={format_version:1,environment:'synthetic-live',state:'approved',approval_reference:'USER-PLAN-20261021',client_id:'client-a',contract_category:'技术服务',provider:'deepseek',endpoint:'https://api.deepseek.com/chat/completions',model:'deepseek-flash',prompt_version:'contract-assistant-v1',policy_version:'v4.0',approved_by:'USER-PLAN-20261021',approved_at:new Date(Date.now()-60000).toISOString(),expires_at:new Date(Date.now()+7200000).toISOString(),supplier_terms_reference:'DEV-SYNTHETIC-API-ONLY',data_authorization_reference:'DEV-FICTIONAL-ONLY',quality_acceptance_reference:'DEVELOPMENT-NOT-COMMERCIAL',cost_approval_reference:'USER-BUDGET-30-CNY'};
fs.writeFileSync(policyFile,JSON.stringify(policy));fs.writeFileSync(approvalFile,JSON.stringify(approval));
const predictions={prediction_source:'DeepSeek live development, fictional data only',batch_id:policy.batch_id,artifact_sha256:artifact,dataset_sha256:hash(datasetBytes),runs:[]};
const receipt={batch_id:policy.batch_id,artifact_sha256:artifact,environment:'synthetic-live',limit_cny:30,max_calls:15,pricing:policy.pricing_reference,input_price_per_million:'2',output_price_per_million:'8',policy_sha256:hash(fs.readFileSync(policyFile)),bill_reconciliation:'NOT_PROVIDED',actual_amount:null};
let app,proxy,certificate,port;const password='LiveValidation2026!!';
async function freePort(){const server=net.createServer();await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const port=server.address().port;await new Promise(resolve=>server.close(resolve));return port;}
function request(session,method,route,data){return new Promise((resolve,reject)=>{
 const body=data===undefined?null:Buffer.from(JSON.stringify(data));const req=https.request({hostname:'127.0.0.1',port,servername:'localhost',ca:certificate,method,path:route,headers:{Host:'localhost:'+port,Origin:'https://localhost:'+port,...(body?{'Content-Type':'application/json','Content-Length':body.length}:{}),...(session?{Cookie:session.cookie,'X-CSRF-Token':session.csrf}:{})}},res=>{const parts=[];res.on('data',part=>parts.push(part));res.on('end',()=>{try{resolve({status:res.statusCode,body:JSON.parse(Buffer.concat(parts).toString('utf8')),cookie:res.headers['set-cookie']?.[0]?.split(';')[0]});}catch{reject(new Error('Local application did not return JSON'));}});});req.on('error',reject);req.setTimeout(15000,()=>req.destroy(new Error('Local HTTPS deadline exceeded')));req.end(body);
});}
function save(){fs.writeFileSync(path.join(out,'live-predictions.json'),JSON.stringify(predictions,null,2));fs.writeFileSync(path.join(out,'live-budget-receipt.json'),JSON.stringify(receipt,null,2));}
function ledger(){return JSON.parse(sql("SELECT JSON_ARRAYAGG(JSON_OBJECT('attempt_id',attempt_id,'status',status,'reserved_amount',CAST(reserved_amount AS CHAR),'estimated_amount',CAST(estimated_amount AS CHAR),'actual_amount',CAST(actual_amount AS CHAR))) FROM model_cost_ledger"));}
(async()=>{try{
 port=await freePort();const tls=path.join(run,'tls');const cert=spawnSync(process.env.POWERSHELL_BIN||'pwsh',['-NoProfile','-File',path.join(root,'tests/create-test-tls.ps1'),'-Directory',tls],{windowsHide:true,encoding:'utf8'});assert.equal(cert.status,0,'Local TLS certificate generation failed');certificate=fs.readFileSync(path.join(tls,'localhost.crt'));
 fs.writeFileSync(marker,JSON.stringify({started_at:new Date().toISOString(),artifact_sha256:artifact,dataset_sha256:hash(datasetBytes),policy_sha256:receipt.policy_sha256}),{flag:'wx'});
 app=await start(jar,run,{APP_PUBLIC_ORIGIN:'https://localhost:'+port,SESSION_SECURE:'true',APP_PILOT_ADMIN_USERNAME:'assistant_dev',APP_PILOT_ADMIN_PASSWORD:password,APP_PILOT_REVIEW_ENABLED:'true',APP_PILOT_REVIEW_APPROVAL_FILE:approvalFile,APP_PILOT_REVIEW_APPROVAL_SHA256:hash(fs.readFileSync(approvalFile)),APP_PILOT_MODEL_JOURNAL:journal,APP_PILOT_DELETION_JOURNAL:deletions,APP_AI_VALIDATION_FILE:policyFile,APP_AI_VALIDATION_SHA256:receipt.policy_sha256,REVIEW_PROVIDER:'http',REVIEW_EXTERNAL_ENABLED:'true',MODEL_ENDPOINT:approval.endpoint,MODEL_NAME:approval.model,MODEL_API_KEY:process.env.DEEPSEEK_API_KEY,MODEL_ALLOW_LOCAL_HTTP:'false',MODEL_CONNECT_TIMEOUT:'5s',MODEL_DEADLINE:'60s',MODEL_MAX_TOKENS:'8192',REVIEW_WORKER_ENABLED:'true',REVIEW_MAX_CONCURRENT:'1',MODEL_COST_ENABLED:'true',MODEL_INPUT_PRICE_PER_MILLION:'2',MODEL_OUTPUT_PRICE_PER_MILLION:'8',MODEL_DAILY_AMOUNT_LIMIT:'30',MODEL_DAILY_ATTEMPT_LIMIT:'15',MODEL_DAILY_TOKEN_LIMIT:'1000000'});
 proxy=spawn(process.env.CADDY_BIN,['run','--config',path.join(root,'ops/Caddyfile'),'--adapter','caddyfile'],{cwd:root,windowsHide:true,env:{...process.env,PILOT_TLS_PORT:String(port),PILOT_HOST:'localhost:'+port,PILOT_BACKEND_PORT:new URL(app.base).port,PILOT_TLS_CERT:path.join(tls,'localhost.crt'),PILOT_TLS_KEY:path.join(tls,'localhost.key')}});const log=fs.createWriteStream(path.join(run,'proxy.log'));proxy.stdout.pipe(log);proxy.stderr.pipe(log);
 await until(async()=>{try{return(await request(null,'GET','/api/health/ready')).status===200;}catch{return false;}},'local TLS proxy');
 const login=await request(null,'POST','/api/login',{username:'assistant_dev',password});assert.equal(login.status,200);const session={cookie:login.cookie,csrf:login.body.csrf};
 const planned=[...dataset.cases,...dataset.repeat_case_ids.map(id=>dataset.cases.find(c=>c.case_id===id))];
 for(const [index,sample] of planned.entries()){
  const runRecord={case_id:sample.case_id,run_id:index+1,status:'NOT_SUBMITTED',output:null};predictions.runs.push(runRecord);save();
  const created=await request(session,'POST','/api/contracts',{title:'虚构 AI 开发 '+sample.case_id+' 运行'+(index+1),category:'技术服务',client_id:'client-a',authorization_reference:'DEV-FICTIONAL-ONLY',content:sample.content});assert.equal(created.status,200,'Development contract creation rejected');
  const detail=await request(session,'GET','/api/contracts/'+created.body.id);const started=Date.now();
  const queued=await request(session,'POST','/api/contracts/'+created.body.id+'/ai-analyses',{version_id:detail.body.versions[0].id,external_processing_consent:true});assert.equal(queued.status,202,'Analysis was not queued');runRecord.request_id=queued.body.request_id;runRecord.status='QUEUED';save();
  const result=await until(async()=>{const value=await request(session,'GET','/api/ai-analyses/'+runRecord.request_id);assert.equal(value.status,200);return ['SUCCEEDED','FAILED','UNCERTAIN'].includes(value.body.status)?value.body:null;},'one analysis completion',120000);
  Object.assign(runRecord,{status:result.status,error_code:result.error_code,latency_ms:Date.now()-started,output:result.output});
  const usage=JSON.parse(sql('SELECT JSON_OBJECT(\'prompt_tokens\',prompt_tokens,\'completion_tokens\',completion_tokens,\'total_tokens\',total_tokens,\'reserved_tokens\',reserved_tokens) FROM review_attempts WHERE request_id='+runRecord.request_id+' ORDER BY id DESC LIMIT 1'));runRecord.usage=usage;
  receipt.ledger=ledger();receipt.reserved_lifetime_cny=receipt.ledger.reduce((sum,row)=>sum+Number(row.reserved_amount),0).toFixed(8);receipt.estimated_total_cny=receipt.ledger.reduce((sum,row)=>sum+Number(row.estimated_amount||0),0).toFixed(8);receipt.unresolved=receipt.ledger.filter(row=>row.status==='UNRESOLVED').length;
  const rows=fs.readFileSync(journal,'utf8').trim().split('\n').map(line=>JSON.parse(line));receipt.claim_count=rows.filter(row=>row.type==='CLAIM').length;receipt.dispatch_count=rows.filter(row=>row.type==='DISPATCH').length;receipt.journal_sha256=hash(fs.readFileSync(journal));save();
  console.log(JSON.stringify({run_id:index+1,case_id:sample.case_id,status:result.status,estimated_total_cny:receipt.estimated_total_cny}));
  assert.ok(receipt.claim_count<=15&&receipt.reserved_lifetime_cny<=30,'Lifetime development cap exceeded');
  if(result.status==='UNCERTAIN'||receipt.unresolved>0)throw new Error('Uncertain call or unquantified usage: retained reservation; no further calls sent');
 }
 receipt.result='COMPLETED';
}catch(error){receipt.result='STOPPED';receipt.stop_reason=error.message;console.error(error.message);process.exitCode=1;
}finally{
 if(proxy)await stop(proxy);if(app)await stop(app.child);const key=path.join(run,'tls/localhost.key');if(fs.existsSync(key))fs.unlinkSync(key);
 receipt.finished_at=new Date().toISOString();receipt.database_preserved=true;receipt.automatic_supplier_retries=0;save();
}})();
