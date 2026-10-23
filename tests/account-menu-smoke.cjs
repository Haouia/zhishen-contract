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
  await page.goto(base);
  await page.locator('#login-username').fill('demo');
  await page.locator('#login-password').fill(process.env.DEMO_PASSWORD);
  await page.locator('#login-form button[type=submit]').click();
  await page.locator('[data-action="account-menu"]').waitFor();
  await page.locator('[data-action="account-menu"]').click();
  await page.locator('#account-menu:not([hidden])').waitFor();
  await page.locator('#account-menu a[href="#my-contracts"]').click();
  await page.locator('#my-contract-results .pagination').waitFor();
  await page.locator('[data-action="my-scope"][data-id="owned"]').click();
  await page.locator('#my-contract-results .pagination').waitFor();
  assert.ok(await page.locator('#my-contract-results tbody tr').count()>0);
  await page.locator('[data-action="my-scope"][data-id="reviewed"]').click();
  await page.locator('#my-contract-results .pagination').waitFor();
  await page.locator('[data-action="account-menu"]').click();
  await page.locator('#account-menu [data-action="switch-user"]').click();
  await page.locator('#login-form').waitFor();
  assert.equal(await page.locator('#login-username').inputValue(),'');
  assert.equal(await page.locator('#login-password').inputValue(),'');
  assert.equal((await page.context().request.get(base+'/api/me')).status(),401);
  await page.locator('#login-username').fill('reviewer');
  await page.locator('#login-password').fill(process.env.DEMO_PASSWORD);
  await page.locator('#login-form button[type=submit]').click();
  await page.locator('[data-action="account-menu"]').click();
  await page.locator('#account-menu a[href="#settings"]').click();
  await page.locator('#profile-form').waitFor();
  await page.locator('[data-action="logout"]').click();
  await page.locator('#login-form').waitFor();
  assert.equal((await page.context().request.get(base+'/api/me')).status(),401);
  assert.deepEqual(errors,[]);
  console.log('PASS account menu, personal contracts, settings, switch and logout');
 }finally{await browser.close()}
})().catch(error=>{console.error(error);process.exitCode=1});
