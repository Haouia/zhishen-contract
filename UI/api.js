/* 智审合同 · 后端 API 客户端（真实接入层）
 *
 * 通过 nginx 同源反代访问 /api/*（业务接口零鉴权；/internal/* 与 /actuator/* 不对 UI 开放）。
 * 统一错误体为 { code, message, details }；请求失败抛 Error(message)。
 *
 * 运行状态枚举：QUEUED / RUNNING / AWAITING_APPROVAL / COMPLETED / FAILED。
 * 业务状态枚举：ANSWERED / INSUFFICIENT / FAILED / PENDING。
 */
(function () {
  "use strict";

  const BASE = window.CONTRACT_API_BASE || "/api";

  async function request(method, path, body) {
    const opts = { method, headers: {} };
    if (body !== undefined) {
      opts.headers["Content-Type"] = "application/json";
      opts.body = JSON.stringify(body);
    }
    const res = await fetch(BASE + path, opts);
    if (res.status === 204) return null;
    const text = await res.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch (_) { data = null; }
    }
    if (!res.ok) {
      const msg = data && data.message ? data.message : `HTTP ${res.status}`;
      throw new ApiError(msg, res.status, data && data.code);
    }
    return data;
  }

  function ApiError(message, status, code) {
    const err = new Error(message);
    err.status = status;
    err.code = code;
    return err;
  }

  const newIdempotencyKey = () =>
    (window.crypto && crypto.randomUUID) ? crypto.randomUUID() :
      `ui-${Date.now()}-${Math.random().toString(16).slice(2)}`;

  /* ---- 合同（contracts） ---- */

  async function importContract(payload) {
    // payload: { filename?, dataBase64?, text? }
    return request("POST", "/contracts/import", payload);
  }

  async function getContract(contractId) {
    return request("GET", `/contracts/${contractId}`);
  }

  async function getVersion(contractId, versionId) {
    return request("GET", `/contracts/${contractId}/versions/${versionId}`);
  }

  async function confirmVersion(contractId, versionId, payload) {
    // payload: { type: "CONTENT"|"PARTY", partyName?, partyRole?, confirmedBy?, note? }
    return request("POST", `/contracts/${contractId}/versions/${versionId}/confirmations`, payload);
  }

  async function exportDocx(contractId, versionId, payload) {
    return request("POST", `/contracts/${contractId}/versions/${versionId}/export`, payload);
  }

  /* ---- 审查（reviews） ---- */

  async function createReview(payload) {
    // payload: { contractVersionId, contentConfirmationId, partyConfirmationId,
    //            modelProfileId?, knowledgeBaseVersionId?, idempotencyKey }
    return request("POST", "/reviews", payload);
  }

  async function getReviewResult(runId) {
    return request("GET", `/reviews/${runId}/result`);
  }

  async function submitDecision(runId, payload) {
    // payload: { acceptedIds: [], operator }
    return request("POST", `/reviews/${runId}/decision`, payload);
  }

  /* ---- 问答（questions） ---- */

  async function createQuestion(payload) {
    // payload: { questionText, scopeMode, contractVersionIds: [], selectionKinds?,
    //            relatedRunId?, modelProfileId?, idempotencyKey }
    return request("POST", "/questions", payload);
  }

  async function getQuestionResult(runId) {
    return request("GET", `/questions/${runId}/result`);
  }

  /* ---- 运行（runs） ---- */

  async function getRun(runId) {
    return request("GET", `/runs/${runId}`);
  }

  async function listEvents(runId) {
    return request("GET", `/runs/${runId}/events`);
  }

  async function listCalls(runId) {
    return request("GET", `/runs/${runId}/calls`);
  }

  async function recoverRun(runId) {
    return request("POST", `/runs/${runId}/recover`);
  }

  async function manualReview(runId, callId, payload) {
    // payload: { operator, vendorBasis, requestSha256, conclusion, modelResponse? }
    return request("POST", `/runs/${runId}/calls/${callId}/manual-review`, payload);
  }

  /* ---- 知识（knowledge） ---- */

  async function registerSource(payload) {
    // payload: { sourceCode, title, sourceType, issuingAuthority, jurisdiction, sourceOrigin }
    return request("POST", "/knowledge/sources", payload);
  }

  async function getSource(id) {
    return request("GET", `/knowledge/sources/${id}`);
  }

  async function listSources() {
    return request("GET", "/knowledge/sources");
  }

  async function listSnapshots() {
    return request("GET", "/knowledge/snapshots");
  }

  async function importSnapshot(payload) {
    // payload: { sourceCode, title, content, sourceType, obtainedVia, legalEffectStatus,
    //            legalEffectSource, issuingAuthority, issueDate?, effectiveDate?,
    //            sourceUrl?, supersedesSnapshotId? }
    return request("POST", "/knowledge/snapshots/import", payload);
  }

  async function getSnapshot(id) {
    return request("GET", `/knowledge/snapshots/${id}`);
  }

  async function submitSnapshot(id, payload) {
    // payload: { operator, reason? }
    return request("POST", `/knowledge/snapshots/${id}/submit`, payload);
  }

  async function approveSnapshot(id, payload) {
    // payload: { kbVersionId, operator }
    return request("POST", `/knowledge/snapshots/${id}/approve`, payload);
  }

  async function rejectSnapshot(id, payload) {
    // payload: { operator, reason }
    return request("POST", `/knowledge/snapshots/${id}/reject`, payload);
  }

  async function createVersion(payload) {
    // payload: { versionLabel, embeddingModel, embeddingModelVersion, chunkConfig,
    //            retrievalConfig, snapshotIds: [], operator }
    return request("POST", "/knowledge/versions", payload);
  }

  async function getKnowledgeVersion(id) {
    return request("GET", `/knowledge/versions/${id}`);
  }

  async function listVersions() {
    return request("GET", "/knowledge/versions");
  }

  async function buildVersion(id) {
    return request("POST", `/knowledge/versions/${id}/build`);
  }

  async function activateVersion(id, payload) {
    // payload: { operator }
    return request("POST", `/knowledge/versions/${id}/activate`, payload);
  }

  async function retrieveKb(payload) {
    // payload: { query, kbVersionId?, topK? }
    return request("POST", "/knowledge/retrieve", payload);
  }

  async function checkSources() {
    return request("POST", "/knowledge/sources/check");
  }

  async function simulateChange(sourceCode, payload) {
    return request("POST", `/knowledge/sources/${sourceCode}/simulate-change`, payload);
  }

  /* ---- 轮询工具 ----
   * 轮询 GET /api/runs/{id}，直到状态命中 untilStatuses 或超时。
   * 每轮回调 onTick(run)；命中后 resolve(run)，失败/超时 reject。
   */
  async function pollRun(runId, { untilStatuses, intervalMs = 2000, timeoutMs = 120000, onTick } = {}) {
    const targets = new Set(untilStatuses || ["COMPLETED", "FAILED", "AWAITING_APPROVAL", "PENDING"]);
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const run = await getRun(runId);
      if (onTick) onTick(run);
      const status = run && run.status;
      if (targets.has(status)) return run;
      if (status === "FAILED") return run;
      if (Date.now() > deadline) {
        throw new ApiError(`运行未在 ${Math.round(timeoutMs / 1000)} 秒内进入终态（当前 ${status || "未知"}）`, 504, "TIMEOUT");
      }
      await sleep(intervalMs);
    }
  }

  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  window.ContractAPI = {
    // 合同
    importContract, getContract, getVersion, confirmVersion, exportDocx,
    // 审查
    createReview, getReviewResult, submitDecision,
    // 问答
    createQuestion, getQuestionResult,
    // 运行
    getRun, listEvents, listCalls, recoverRun, manualReview, pollRun,
    // 知识
    registerSource, getSource, listSources, importSnapshot, getSnapshot,
    listSnapshots, submitSnapshot,
    approveSnapshot, rejectSnapshot, createVersion, getKnowledgeVersion,
    listVersions, buildVersion, activateVersion, retrieveKb, checkSources, simulateChange,
    // 工具
    newIdempotencyKey, ApiError,
  };
})();
