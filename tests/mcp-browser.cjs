const assert=require('node:assert/strict');
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');

const base=process.env.APP_BASE_URL;
assert.match(base||'',/^http:\/\/127\.0\.0\.1:\d+$/);
assert.ok(process.env.DEMO_PASSWORD);

(async()=>{
 const browser=await chromium.launch({channel:process.env.BROWSER_CHANNEL||'msedge',headless:true});
 try{
  const page=await browser.newPage({viewport:{width:1280,height:900}}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));
  page.on('dialog',dialog=>dialog.accept());
  await page.goto(base);
  await page.locator('#login-username').fill('demo');
  await page.locator('#login-password').fill(process.env.DEMO_PASSWORD);
  await page.locator('#login-form button[type=submit]').click();
  await page.locator('[data-action="account-menu"]').click();
  await page.locator('#account-menu a[href="/mcp-admin.html"]').click();
  await page.waitForURL(base+'/mcp-admin.html');
  await page.locator('#create-form:not([hidden])').waitFor();
  await page.locator('[name=client_label]').fill('浏览器验收');
  await page.locator('[name=purpose]').fill('虚构数据权限与撤销验证');
  await page.locator('input[value=search_contracts]').check();
  await page.locator('#create-form button[type=submit]').click();
  await page.locator('#issued:not([hidden])').waitFor();
  const token=await page.locator('#issued-token').inputValue();
  assert.match(token,/^[A-Za-z0-9_-]{32,64}$/);
  assert.ok(!(await page.locator('#authorizations').innerText()).includes(token));
  const call=()=>page.request.post(base+'/api/integrations/mcp/search/contracts',{headers:{Authorization:'Bearer '+token},data:{}});
  assert.equal((await call()).status(),200);
  await page.locator('#authorizations .item').first().getByRole('button',{name:'撤销后续读取'}).click();
  await page.getByText('授权已撤销').waitFor();
  assert.equal((await call()).status(),401);
  assert.deepEqual(errors,[]);
  console.log('PASS MCP browser issue, one-time display, read and revoke');
 }finally{await browser.close()}
})().catch(error=>{console.error(error);process.exitCode=1});
