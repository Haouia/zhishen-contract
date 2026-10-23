'use strict';
const names=['search_contracts','read_contract_version','get_review_result','list_review_tasks','compare_versions','read_legal_source'];
let csrf='';
const $=selector=>document.querySelector(selector);
function message(text){$('#message').textContent=text;}
async function request(path,method='GET',data){
 const response=await fetch(path,{method,headers:{'Content-Type':'application/json','X-CSRF-Token':csrf},body:data===undefined?undefined:JSON.stringify(data)});
 const value=await response.json();
 if(!response.ok)throw new Error(value.error?.message||'请求失败');
 return value;
}
function ids(value){
 if(!value.trim())return undefined;
 const parts=value.split(',').map(v=>v.trim());
 if(parts.length>100||parts.some(v=>!/^[1-9][0-9]{0,15}$/.test(v)||!Number.isSafeInteger(Number(v))))throw new Error('编号范围须为不超过 100 个安全正整数，使用英文逗号分隔');
 return parts.map(Number);
}
async function refresh(){
 const rows=(await request('/api/mcp/authorizations')).authorizations;
 const box=$('#authorizations');box.replaceChildren();
 if(!rows.length){box.textContent='暂无授权';return;}
 for(const row of rows){
  const item=document.createElement('article');item.className='item';
  const title=document.createElement('strong');title.textContent=`#${row.id} ${row.client_label}`;item.append(title);
  const details=document.createElement('p');details.textContent=`${row.user_name||''} · ${row.purpose} · 到期 ${row.expires_at} · ${row.revoked_at?'已撤销':'有效期内'}`;item.append(details);
  const abilities=document.createElement('p');abilities.textContent=`能力：${typeof row.tools==='string'?row.tools:JSON.stringify(row.tools)}；范围：${typeof row.scope==='string'?row.scope:JSON.stringify(row.scope)}`;item.append(abilities);
  if(!row.revoked_at){const button=document.createElement('button');button.textContent='撤销后续读取';button.addEventListener('click',async()=>{
   if(!confirm('确认撤销？客户端已保存的副本无法收回。'))return;
   button.disabled=true;try{await request(`/api/mcp/authorizations/${row.id}`,'DELETE');message('授权已撤销');await refresh();}catch(error){message(error.message);button.disabled=false;}
  });item.append(button);}
  box.append(item);
 }
}
async function start(){
 try{
  const me=await request('/api/me');csrf=me.csrf;
  const tools=$('#tools');for(const name of names){const label=document.createElement('label');const checkbox=document.createElement('input');checkbox.type='checkbox';checkbox.name='tool';checkbox.value=name;label.append(checkbox,document.createTextNode(' '+name));tools.append(label);}
  await refresh();
 }catch(error){message(error.message+'；请先返回工作台登录。');$('#create-form').hidden=true;}
}
$('#create-form').addEventListener('submit',async event=>{
 event.preventDefault();const form=event.currentTarget,button=form.querySelector('button[type=submit]');
 try{
  const field=name=>form.elements.namedItem(name);
  const contractIds=ids(field('contract_ids').value),projectIds=ids(field('project_ids').value);
  const body=field('body_enabled').checked,reports=field('reports_enabled').checked;
  const data={client_label:field('client_label').value,purpose:field('purpose').value,tools:[...form.querySelectorAll('input[name=tool]:checked')].map(el=>el.value),scope:{},metadata_only:!body&&!reports,body_enabled:body,reports_enabled:reports};
  if(contractIds)data.scope.contract_ids=contractIds;if(projectIds)data.scope.project_ids=projectIds;
  button.disabled=true;const result=await request('/api/mcp/authorizations','POST',data);
  $('#issued-token').value=result.token;$('#issued').hidden=false;message('授权已创建。凭证只显示本次；请立即保存。');await refresh();
 }catch(error){message(error.message);}finally{button.disabled=false;}
});
$('#copy-token').addEventListener('click',async()=>{try{await navigator.clipboard.writeText($('#issued-token').value);message('已复制到剪贴板');}catch{message('复制失败，请手动复制。');}});
start();
