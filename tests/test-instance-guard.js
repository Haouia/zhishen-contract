/* P0 测试入口保护（docs/33 §2.1.3）共享判定模块。
 * 规则：TEST_DB_URL 必须是本机 zhishen_test；端口必须 ∈ {13317,13318}；
 * 必须给出 TEST_SERVER_UUID / TEST_DATA_DIR，且与活实例 @@server_uuid / @@datadir 一致，
 * 并与 TEST_DATA_DIR 下 auto.cnf 中的 server-uuid 一致；
 * 显式拒绝 13316 与业务实例身份（uuid/datadir）；无法验证身份一律拒绝。
 * 禁止凭端口判定安全。 */
'use strict';
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

const BUSINESS_SERVER_UUID = '509958e0-c777-11f1-bf17-00ff8f7e4ddb';
const BUSINESS_DATA_DIR = 'C:\\Users\\legion\\Desktop\\project-01\\.runtime-v6\\mysql';
const BUSINESS_PORT = 13316;
const ALLOWED_PORTS = [13317, 13318];

function normalizeDataDir(dir) {
  return path.resolve(String(dir)).replace(/[\\/]+$/, '').toLowerCase();
}

function readAutoCnfUuid(dataDir) {
  const file = path.join(dataDir, 'auto.cnf');
  if (!fs.existsSync(file)) throw new Error('auto.cnf missing at ' + dataDir);
  const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  for (const line of lines) {
    const match = line.match(/^server-uuid=(.+)$/);
    if (match) return match[1].trim().toLowerCase();
  }
  throw new Error('auto.cnf has no server-uuid at ' + dataDir);
}

function queryIdentity(port, { host = '127.0.0.1', user = process.env.DB_USER, mysqlBin = process.env.MYSQL_BIN || 'mysql' } = {}) {
  const result = spawnSync(mysqlBin, ['--no-defaults', '--protocol=TCP', '-h', host, '-P', String(port), '-u', user, '--batch', '--raw', '--skip-column-names', '-e', 'SELECT @@server_uuid,@@port,@@datadir'], { encoding: 'utf8', windowsHide: true, env: { ...process.env, MYSQL_PWD: process.env.DB_PASSWORD || '' } });
  if (result.status !== 0) throw new Error('Cannot verify instance identity on port ' + port + ': ' + (result.stderr || result.error));
  const row = result.stdout.trim().split(/\r?\n/)[0];
  const parts = row.split('\t');
  if (parts.length < 3) throw new Error('Unexpected instance identity output on port ' + port);
  return { serverUuid: parts[0].trim().toLowerCase(), port: Number(parts[1]), dataDir: parts[2] };
}

/** 校验 TEST_DB_URL 指向专用测试实例；通过返回 {host, port, database, serverUuid, dataDir}，不通过抛错。 */
function assertSafeTestInstance({ url = process.env.TEST_DB_URL, user = process.env.DB_USER } = {}) {
  if (!url) throw new Error('TEST_DB_URL is required for protected test reset');
  const match = String(url).match(/^jdbc:mysql:\/\/(127\.0\.0\.1|localhost):(\d+)\/zhishen_test(?:\?.*)?$/);
  if (!match) throw new Error('TEST_DB_URL must point to local zhishen_test on a dedicated test instance (refusing any other schema)');
  const host = match[1];
  const port = Number(match[2]);
  if (port === BUSINESS_PORT) throw new Error('Refusing protected test operation on port 13316 (business instance)');
  if (!ALLOWED_PORTS.includes(port)) throw new Error('Protected test operation only allowed on dedicated test ports 13317/13318; port ' + port + ' rejected (ports are not proof of safety)');
  const expectedUuid = String(process.env.TEST_SERVER_UUID || '').trim().toLowerCase();
  const expectedDataDir = String(process.env.TEST_DATA_DIR || '').trim();
  if (!expectedUuid || !expectedDataDir) throw new Error('TEST_SERVER_UUID and TEST_DATA_DIR are required to verify the dedicated test instance identity before any reset');
  const identity = queryIdentity(port, { host, user });
  if (identity.serverUuid === BUSINESS_SERVER_UUID) throw new Error('Refusing protected test operation against the business instance server_uuid');
  if (identity.port === BUSINESS_PORT || normalizeDataDir(identity.dataDir) === normalizeDataDir(BUSINESS_DATA_DIR)) throw new Error('Refusing protected test operation against the business instance identity (uuid/datadir)');
  if (identity.serverUuid !== expectedUuid) throw new Error('Live server_uuid does not match TEST_SERVER_UUID');
  if (normalizeDataDir(identity.dataDir) !== normalizeDataDir(expectedDataDir)) throw new Error('Live datadir does not match TEST_DATA_DIR');
  if (readAutoCnfUuid(expectedDataDir) !== expectedUuid) throw new Error('TEST_DATA_DIR auto.cnf server-uuid does not match TEST_SERVER_UUID');
  return { host, port, database: 'zhishen_test', serverUuid: identity.serverUuid, dataDir: identity.dataDir };
}

module.exports = { BUSINESS_SERVER_UUID, BUSINESS_DATA_DIR, BUSINESS_PORT, ALLOWED_PORTS, normalizeDataDir, readAutoCnfUuid, queryIdentity, assertSafeTestInstance };
