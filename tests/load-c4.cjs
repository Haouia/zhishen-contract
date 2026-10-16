/* C4 local load acceptance; destructive reset is limited to local zhishen_test. */
const assert=require('node:assert/strict'),crypto=require('node:crypto'),fs=require('node:fs'),path=require('node:path');
const {spawn,spawnSync}=require('node:child_process');
const root=path.resolve(__dirname,'..'),out=path.join(root,'verification','phase6-c4');
assert.equal(process.env.RUN_C4_LOAD,'true','Explicit C4 load-test opt-in required');
const db=(process.env.TEST_DB_URL||'').match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(\d+)\/zhishen_test(?:\?.*)?$/);
assert.ok(db,'Only local zhishen_test is allowed');
assert.ok(process.env.DB_USER&&process.env.DB_PASSWORD,'Database credentials required');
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
function percentile(values,p){return values.slice().sort((a,b)=>a-b)[Math.ceil(values.length*p)-1]}
async function login(base){const response=await fetch(base+'/api/login',{method:'POST',headers:{'Content-Type':'application/json',Origin:base},body:JSON.stringify({username:'demo',password:'Demo2026!!'})});assert.equal(response.status,200);const body=await response.json();return{cookie:response.headers.get('set-cookie').split(';',1)[0],csrf:body.csrf}}
async function request(base,session,url,options={}){const started=performance.now();const response=await fetch(base+url,{...options,headers:{Cookie:session.cookie,Origin:base,...(options.body?{'X-CSRF-Token':session.csrf}:{}),...options.headers}});const elapsed=performance.now()-started;let body;try{body=await response.json()}catch{body=null}return{status:response.status,elapsed,body}}
function form(file,fields={}){const data=new FormData();data.append('file',new Blob([file],{type:'application/vnd.openxmlformats-officedocument.wordprocessingml.document'}),'load.docx');for(const [key,value] of Object.entries(fields))data.append(key,String(value));return data}

(async()=>{let server;try{
 const log=fs.createWriteStream(path.join(out,'server.log'));
 server=spawn(process.env.JAVA_BIN||'java',['-Duser.timezone=UTC','-jar',path.join(root,'target','contract-site-6.0.0.jar')],{cwd:root,windowsHide:true,env:{...process.env,DB_URL:process.env.TEST_DB_URL,DEMO_ENABLED:'true',DEMO_PASSWORD:'Demo2026!!',SERVER_PORT:'0',REVIEW_PROVIDER:'mock',REVIEW_EXTERNAL_ENABLED:'false',REVIEW_WORKER_ENABLED:'false',MODEL_API_KEY:'',DEEPSEEK_API_KEY:''}});
 server.stdout.pipe(log);server.stderr.pipe(log);
 const base=await new Promise((resolve,reject)=>{let output='',port;server.stdout.on('data',data=>{output+=data;port=port||output.match(/Tomcat started on port (\d+)/)?.[1];if(port&&output.includes('Started ContractApplication'))resolve('http://127.0.0.1:'+port)});server.on('error',reject);server.on('exit',code=>reject(new Error('Server exited '+code)));setTimeout(()=>reject(new Error('Server startup timeout')),60000).unref()});
 let initialized=false;
 for(let i=0;i<60;i++){
  const check=spawnSync(process.env.MYSQL_BIN||'mysql',['--no-defaults','--protocol=TCP','-h',db[1],'-P',db[2],'-u',process.env.DB_USER,'--batch','--skip-column-names','zhishen_test','-e',"SELECT COUNT(*) FROM users WHERE username='demo'"],{encoding:'utf8',windowsHide:true,env:{...process.env,MYSQL_PWD:process.env.DB_PASSWORD}});
  if(check.status===0&&check.stdout.trim()==='1'){initialized=true;break}
  await new Promise(resolve=>setTimeout(resolve,500));
 }
 assert.ok(initialized,'Demo user was not initialized');
 const session=await login(base),readLatencies=[];let next=0;const readTotal=400,readConcurrency=32;
 await Promise.all(Array.from({length:readConcurrency},async()=>{while(true){const index=next++;if(index>=readTotal)return;const result=await request(base,session,'/api/bootstrap');assert.equal(result.status,200);readLatencies.push(result.elapsed)}}));
 const baseline=docx('虚构 C4 并发测试初始正文'),preview=await request(base,session,'/api/docx/preview',{method:'POST',body:form(baseline)});assert.equal(preview.status,200);
 const created=await request(base,session,'/api/docx/contracts',{method:'POST',body:form(baseline,{sha256:preview.body.sha256,title:'虚构 C4 并发合同',counterparty:'虚构相对方',category:'网站开发'})});assert.equal(created.status,200);
 const detail=await request(base,session,'/api/contracts/'+created.body.id);assert.equal(detail.status,200);const baseVersion=detail.body.versions[0].id;
 const writeConcurrency=12,sessions=[session];for(let i=1;i<writeConcurrency;i++)sessions.push(await login(base));
 const writes=await Promise.all(sessions.map(async(s,i)=>{const file=docx('虚构 C4 并发版本 '+i),sha=crypto.createHash('sha256').update(file).digest('hex');return{index:i,file,result:await request(base,s,'/api/docx/contracts/'+created.body.id+'/versions',{method:'POST',body:form(file,{sha256:sha,base_version_id:baseVersion,note:'C4 concurrency '+i})})}}));
 const successes=writes.filter(x=>x.result.status===200),conflicts=writes.filter(x=>x.result.status===409&&x.result.body?.error?.code==='VERSION_CHANGED');assert.equal(successes.length,1);assert.equal(conflicts.length,writeConcurrency-1);
 const finalDetail=await request(base,session,'/api/contracts/'+created.body.id);assert.equal(finalDetail.status,200);assert.equal(finalDetail.body.versions.length,2);assert.equal(finalDetail.body.source_files.length,2);
 const latestVersion=finalDetail.body.versions[0].id,source=await fetch(base+'/api/docx/contracts/'+created.body.id+'/versions/'+latestVersion+'/source',{headers:{Cookie:session.cookie,Origin:base}});assert.equal(source.status,200);assert.deepEqual(Buffer.from(await source.arrayBuffer()),successes[0].file);
 const summary={result:'PASS',database:'zhishen_test',external_model_calls:0,read:{requests:readTotal,concurrency:readConcurrency,successes:readLatencies.length,p50_ms:+percentile(readLatencies,.5).toFixed(1),p95_ms:+percentile(readLatencies,.95).toFixed(1),p99_ms:+percentile(readLatencies,.99).toFixed(1),max_ms:+Math.max(...readLatencies).toFixed(1)},concurrent_docx_versions:{attempts:writeConcurrency,successes:successes.length,version_conflicts:conflicts.length,final_versions:finalDetail.body.versions.length,source_files:finalDetail.body.source_files.length,winning_source_verified:true}};
 assert.ok(summary.read.p95_ms<2000,'Local read p95 must stay below 2000 ms');fs.writeFileSync(path.join(out,'load-test.json'),JSON.stringify(summary,null,2));console.log(JSON.stringify(summary,null,2));
}catch(error){fs.writeFileSync(path.join(out,'load-test.json'),JSON.stringify({result:'FAIL',failure:error.stack,database:'zhishen_test',external_model_calls:0},null,2));throw error}finally{if(server)server.kill()}})();
