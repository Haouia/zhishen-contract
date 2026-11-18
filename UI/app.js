/* ==========================================================================
   智审合同 · EVIDENCE EDITION
   真实接入后端服务（Java Spring Boot + Python FastAPI）。合同导入、审查、
   问答、知识库与运行审计均调用 /api/* 真实接口；界面不再包含演示数据。
   ========================================================================== */

(() => {
  "use strict";

  const $ = (selector, root = document) => root.querySelector(selector);
  const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector));
  const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  /* ------------------------------------------------------------------------
     HTML escaping — every value interpolated into innerHTML must go through
     this helper. Today all data is local sample data, but the prototype is
     meant to be wired to the API later; unescaped interpolation would then
     become an XSS sink.
     ------------------------------------------------------------------------ */

  const escapeHtml = (value) =>
    String(value ?? "").replace(/[&<>"']/g, (character) =>
      ({
        "&": "&amp;",
        "<": "&lt;",
        ">": "&gt;",
        '"': "&quot;",
        "'": "&#39;",
      })[character]
    );

  /* ------------------------------------------------------------------------
     Toast
     ------------------------------------------------------------------------ */

  const toast = $("#toast");
  let toastTimer = null;

  function showToast(message) {
    if (!toast) return;
    toast.textContent = message;
    toast.classList.add("show");
    window.clearTimeout(toastTimer);
    toastTimer = window.setTimeout(() => toast.classList.remove("show"), 3400);
  }

  /* ------------------------------------------------------------------------
     Routing + mobile navigation
     ------------------------------------------------------------------------ */

  const views = $$("[data-view]");
  const navLinks = $$(".main-nav a");
  const nav = $("#mainNav");
  const navToggle = $("#navToggle");
  const validRoutes = new Set(views.map((view) => view.dataset.view));

  function routeFromHash() {
    const raw = window.location.hash.replace(/^#\/?/, "").split("?")[0];
    return validRoutes.has(raw) ? raw : "home";
  }

  function setNavToggleState(isOpen) {
    if (!navToggle) return;
    navToggle.setAttribute("aria-expanded", String(isOpen));
    navToggle.setAttribute("aria-label", isOpen ? "关闭导航" : "打开导航");
    navToggle.querySelector("use")?.setAttribute("href", isOpen ? "#i-close" : "#i-menu");
  }

  function closeNav() {
    if (!nav || !navToggle) return;
    nav.classList.remove("is-open");
    setNavToggleState(false);
    document.body.classList.remove("nav-open");
  }

  function showRoute(route, shouldScroll = true) {
    views.forEach((view) => {
      view.hidden = view.dataset.view !== route;
    });

    navLinks.forEach((link) => {
      const targetViews = (link.dataset.nav || "").split(",");
      if (targetViews.includes(route)) {
        link.setAttribute("aria-current", "page");
      } else {
        link.removeAttribute("aria-current");
      }
    });

    closeNav();

    if (shouldScroll) {
      window.scrollTo({ top: 0, left: 0, behavior: "auto" });
    }
  }

  const routeEnterHandlers = {};

  function onRouteEnter(route, handler) {
    routeEnterHandlers[route] = handler;
  }

  function enterRoute(route) {
    const handler = routeEnterHandlers[route];
    if (handler) handler();
  }

  function handleRouteChange() {
    window.clearTimeout(toastTimer);
    toast?.classList.remove("show");
    const route = routeFromHash();
    showRoute(route);
    enterRoute(route);
  }

  if (navToggle && nav) {
    navToggle.addEventListener("click", (event) => {
      event.stopPropagation();
      const isOpen = nav.classList.toggle("is-open");
      setNavToggleState(isOpen);
      document.body.classList.toggle("nav-open", isOpen);
    });

    document.addEventListener("click", (event) => {
      if (!nav.classList.contains("is-open")) return;
      if (nav.contains(event.target) || navToggle.contains(event.target)) return;
      closeNav();
    });

    document.addEventListener("keydown", (event) => {
      if (event.key === "Escape") closeNav();
    });

    navLinks.forEach((link) => link.addEventListener("click", closeNav));
  }

  if (!window.location.hash) {
    window.history.replaceState(null, "", "#/home");
  }
  showRoute(routeFromHash(), false);
  window.addEventListener("hashchange", handleRouteChange);

  /* ------------------------------------------------------------------------
     会话状态（localStorage）与后端连通性
     ------------------------------------------------------------------------ */

  const Session = {
    KEY: "contract-review-session-v1",
    get() {
      try { return JSON.parse(localStorage.getItem(this.KEY)) || {}; } catch (_) { return {}; }
    },
    set(patch) {
      const next = { ...this.get(), ...patch };
      localStorage.setItem(this.KEY, JSON.stringify(next));
      return next;
    },
    clear() { localStorage.removeItem(this.KEY); },
    logRun(entry) {
      const s = this.get();
      const history = Array.isArray(s.history) ? s.history : [];
      history.unshift(entry);
      s.history = history.slice(0, 50);
      localStorage.setItem(this.KEY, JSON.stringify(s));
    },
  };

  onRouteEnter("home", () => {
    const reviewLink = $("#homeReviewLink");
    if (reviewLink) reviewLink.hidden = !Session.get().runId;
  });

  async function probeBackend() {
    const probeRunId = "00000000-0000-0000-0000-000000000000";
    try {
      const run = await ContractAPI.getRun(probeRunId);
      return run?.id === probeRunId;
    } catch (error) {
      return error.status === 404 && error.code === "NOT_FOUND";
    }
  }

  const connectionStatus = $("#connectionStatus");
  if (connectionStatus) {
    probeBackend().then((connected) => { connectionStatus.hidden = connected; });
  }

  function setText(id, value) {
    const node = document.getElementById(id);
    if (node) node.textContent = value;
  }

  const auditHref = (runId) => "#/audit?run=" + encodeURIComponent(runId);

  /* ------------------------------------------------------------------------
     P01 / import and confirmation
     ------------------------------------------------------------------------ */

  const contentCheckbox = $("#confirmContent");
  const contentRow = $("#contentConfirmRow");
  const partyCheckbox = $("#confirmParty");
  const partyRow = $("#partyConfirmRow");
  const partyNameInput = $("#partyName");
  const partyRole = $("#partyRole");
  const modelSelect = $("#modelSelect");
  const reviewModelNote = $("#reviewModelNote");
  const createTaskButton = $("#createTask");
  const createTaskLabel = createTaskButton.innerHTML;
  const createHint = $("#createHint");
  const nameCheck = $("#nameCheck");
  const importTabs = $$("[data-import-tab]");
  const importPanes = $$("[data-import-pane]");
  const importSteps = $$("#importSteps li");
  const pasteText = $("#pasteText");
  const parsePasteButton = $("#parsePaste");
  const fileInput = $("#fileInput");
  const pickFileButton = $("#pickFile");
  const dropzone = $("#dropzone");
  const importControls = $("#importControls");
  const importOverview = $("#importOverview");
  const importStatus = $("#importStatus");
  const replaceImport = $("#replaceImport");
  const importPreview = $("#importPreview");
  const importConfirm = $("#importConfirm");

  let importing = false;
  let creatingTask = false;
  let importedContract = null;
  let importedContractTitle = "";
  let importedText = "";

  function readFileAsBase64(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result || "").split(",")[1] || "");
      reader.onerror = () => reject(new Error("读取文件失败"));
      reader.readAsDataURL(file);
    });
  }

  async function loadImportedVersion(result, fallbackTitle) {
    const version = await ContractAPI.getVersion(result.contractId, result.versionId);
    const contract = await ContractAPI.getContract(result.contractId).catch(() => null);
    const blocks = Array.isArray(version.blocks) ? version.blocks : [];
    importedContract = result;
    importedContractTitle = contract?.title || fallbackTitle;
    importedText = blocks.map((block) => block.text || "").join("\n");
    const charCount = version.textCharCount ?? importedText.length;
    setText("extractMeta", `${blocks.length} 块 · ${charCount.toLocaleString("zh-CN")} 字`);

    $("#docSheet").innerHTML = blocks.map((block) =>
      `<p class="doc-block"><span class="doc-block-id">${escapeHtml(block.id)}</span>${escapeHtml(block.text || "").replace(/\n/g, "<br>")}</p>`
    ).join("") || '<p class="knowledge-empty">未提取到正文。</p>';

    const warnings = Array.isArray(version.extractionWarnings) ? version.extractionWarnings : [];
    const warningNote = $("#warningNote");
    warningNote.hidden = !warnings.length;
    warningNote.open = false;
    setText("warningBody", warnings.map((warning) => warning?.message || String(warning)).join("；"));
  }

  async function importInput(file) {
    if (importing || creatingTask) return;
    const text = file ? "" : pasteText.value.trim();
    if (!file && (!text || pasteText.value.length > 20000)) return;

    const title = file ? file.name : "粘贴正文";
    importing = true;
    importedContract = null;
    importedText = "";
    contentCheckbox.checked = false;
    partyCheckbox.checked = false;
    importOverview.hidden = false;
    importStatus.textContent = "正在导入 " + title + "…";
    updateImportUi();
    try {
      const payload = file ? { filename: file.name, dataBase64: await readFileAsBase64(file) } : { text };
      await loadImportedVersion(await ContractAPI.importContract(payload), title);
      importStatus.textContent = "已导入 " + importedContractTitle;
      importControls.hidden = true;
      replaceImport.hidden = false;
    } catch (error) {
      importStatus.textContent = "导入失败：" + error.message;
    } finally {
      importing = false;
      updateImportUi();
    }
  }

  function updateImportUi() {
    const hasContract = Boolean(importedContract);
    const name = partyNameInput.value.trim();
    const nameMatches = name.length > 0 && importedText.includes(name);
    const canConfirmParty = hasContract && nameMatches && Boolean(partyRole.value);
    const pasteLength = pasteText.value.length;
    const busy = importing || creatingTask;

    importPreview.hidden = importConfirm.hidden = !hasContract;
    pickFileButton.disabled = busy;
    replaceImport.disabled = busy;
    parsePasteButton.disabled = busy || !pasteText.value.trim() || pasteLength > 20000;
    setText("pasteCount", `${pasteLength.toLocaleString("zh-CN")} / 20,000`);
    $("#pasteCount").style.color = pasteLength > 20000 ? "var(--accent)" : "";

    contentCheckbox.disabled = !hasContract || busy;
    if (!canConfirmParty) partyCheckbox.checked = false;
    partyCheckbox.disabled = !canConfirmParty || busy;
    contentRow.classList.toggle("is-checked", contentCheckbox.checked);
    contentRow.classList.toggle("is-disabled", contentCheckbox.disabled);
    partyRow.classList.toggle("is-checked", partyCheckbox.checked);
    partyRow.classList.toggle("is-disabled", partyCheckbox.disabled);
    nameCheck.hidden = !name || nameMatches;
    nameCheck.textContent = "原文中找不到该名称。";
    partyNameInput.setAttribute("aria-invalid", String(hasContract && Boolean(name) && !nameMatches));
    reviewModelNote.hidden = !modelSelect.value;

    const ready = hasContract && contentCheckbox.checked && partyCheckbox.checked;
    createTaskButton.disabled = !ready || busy;
    createHint.hidden = ready;

    const currentStep = ready ? 2 : hasContract ? 1 : 0;
    importSteps.forEach((step, index) => {
      step.classList.toggle("is-active", index === currentStep);
      step.classList.toggle("is-complete", index < currentStep);
      if (index === currentStep) step.setAttribute("aria-current", "step");
      else step.removeAttribute("aria-current");
    });
  }

  contentCheckbox.addEventListener("change", updateImportUi);
  partyCheckbox.addEventListener("change", updateImportUi);
  pasteText.addEventListener("input", updateImportUi);
  modelSelect.addEventListener("change", updateImportUi);

  function clearPartyConfirmation() {
    partyCheckbox.checked = false;
    updateImportUi();
  }
  partyNameInput.addEventListener("input", clearPartyConfirmation);
  partyRole.addEventListener("change", clearPartyConfirmation);

  importTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      importTabs.forEach((item) => {
        const active = item === tab;
        item.classList.toggle("is-active", active);
        item.setAttribute("aria-pressed", String(active));
      });
      importPanes.forEach((pane) => {
        pane.hidden = pane.dataset.importPane !== tab.dataset.importTab;
      });
    });
  });

  pickFileButton.addEventListener("click", () => fileInput.click());
  fileInput.addEventListener("change", () => {
    const file = fileInput.files[0];
    fileInput.value = "";
    if (file) importInput(file);
  });
  parsePasteButton.addEventListener("click", () => importInput());
  replaceImport.addEventListener("click", () => {
    importControls.hidden = false;
    replaceImport.hidden = true;
    importTabs.find((tab) => tab.classList.contains("is-active"))?.focus();
  });

  ["dragenter", "dragover"].forEach((type) => {
    dropzone.addEventListener(type, (event) => {
      event.preventDefault();
      dropzone.classList.add("is-dragging");
    });
  });
  ["dragleave", "dragend"].forEach((type) => {
    dropzone.addEventListener(type, () => dropzone.classList.remove("is-dragging"));
  });
  dropzone.addEventListener("drop", (event) => {
    event.preventDefault();
    dropzone.classList.remove("is-dragging");
    const file = event.dataTransfer?.files?.[0];
    if (file) importInput(file);
  });

  createTaskButton.addEventListener("click", async () => {
    if (createTaskButton.disabled) return;
    const { contractId, versionId } = importedContract;
    const name = partyNameInput.value.trim();
    const role = partyRole.value;
    const modelProfileId = modelSelect.value;
    creatingTask = true;
    createTaskButton.textContent = "正在创建…";
    updateImportUi();
    try {
      const content = await ContractAPI.confirmVersion(contractId, versionId, {
        type: "CONTENT", confirmedBy: "ui",
      });
      const party = await ContractAPI.confirmVersion(contractId, versionId, {
        type: "PARTY", partyName: name, partyRole: role, confirmedBy: "ui",
      });
      const payload = {
        contractVersionId: versionId,
        contentConfirmationId: content.id,
        partyConfirmationId: party.id,
        idempotencyKey: ContractAPI.newIdempotencyKey(),
      };
      if (modelProfileId) payload.modelProfileId = modelProfileId;
      const run = await ContractAPI.createReview(payload);
      Session.set({
        contractId, versionId, runId: run.runId, runType: "REVIEW",
        contractTitle: importedContractTitle, partyName: name, partyRole: role,
        modelProfileId: modelProfileId || null,
      });
      Session.logRun({
        runId: run.runId, runType: "REVIEW", title: importedContractTitle,
        createdAt: new Date().toISOString(), status: run.status,
      });
      reviewRevisions = [];
      reviewAwaitingApproval = false;
      renderCandidates([]);
      window.location.hash = "#/review";
    } catch (error) {
      showToast("创建失败：" + error.message);
    } finally {
      creatingTask = false;
      createTaskButton.innerHTML = createTaskLabel;
      updateImportUi();
    }
  });

  /* ------------------------------------------------------------------------
     P02 / findings
     ------------------------------------------------------------------------ */

  const findingList = $("#findingList");
  const findingDetail = $("#findingDetail");
  const reviewLayout = $("#reviewLayout");
  const reviewLegal = $("#reviewLegal");
  const reviewLegalList = $("#reviewLegalList");
  const reviewNotice = $("#reviewNotice");
  const reviewAuditLink = $("#reviewAuditLink");
  const reviewDecisionLink = $("#reviewDecisionLink");
  const reviewBadge = $("#reviewBadge");
  const reviewContract = $("#reviewContract");

  const REVIEW_RULE_LABEL = {
    PAYMENT: "付款条件", DELIVERY: "交付范围", ACCEPTANCE: "验收机制",
    IP: "知识产权", LIABILITY: "责任限制",
  };
  const FINDING_STATUS_META = {
    RISK: { badge: "risk", label: "风险" },
    MISSING: { badge: "missing", label: "缺失" },
    NO_ISSUE: { badge: "noissue", label: "未见问题" },
    UNCERTAIN: { badge: "uncertain", label: "不确定" },
  };
  const RUN_STATUS_LABEL = {
    QUEUED: "排队中", RUNNING: "执行中", AWAITING_APPROVAL: "等待确认",
    COMPLETED: "已完成", FAILED: "失败", PENDING: "待人工核对",
  };
  const LEGAL_STATUS_LABEL = {
    NO_MATCH: "未命中", DISABLED: "未启用", FAILED: "检索失败",
    SKIPPED: "未检索", UNCERTAIN: "待核对",
  };

  let reviewFindings = [];
  let reviewRevisions = [];
  let reviewAwaitingApproval = false;

  function showReviewStatus(status) {
    reviewBadge.textContent = RUN_STATUS_LABEL[status] || status || "";
    reviewBadge.hidden = !status;
  }

  function showReviewNotice(message, auditRunId) {
    reviewNotice.hidden = !message;
    setText("reviewMessage", message);
    reviewAuditLink.hidden = !auditRunId;
    if (auditRunId) reviewAuditLink.href = auditHref(auditRunId);
  }

  function renderFindings() {
    findingList.innerHTML = reviewFindings.map((finding, index) => {
      const label = REVIEW_RULE_LABEL[finding.rule_id] || finding.rule_id || "检查项";
      const meta = FINDING_STATUS_META[finding.status] || { badge: "outline", label: finding.status || "未知" };
      return `
        <button class="finding-row${index === 0 ? " is-active" : ""}" data-finding-index="${index}" type="button" aria-pressed="${index === 0}">
          <span class="finding-main"><strong>${escapeHtml(label)}</strong></span>
          <span class="badge ${meta.badge}">${escapeHtml(meta.label)}</span>
        </button>`;
    }).join("");
    renderFindingDetail(0);
  }

  function renderFindingDetail(index) {
    const finding = reviewFindings[index];
    if (!finding) { findingDetail.innerHTML = ""; return; }
    const label = REVIEW_RULE_LABEL[finding.rule_id] || finding.rule_id || "检查项";
    const evidence = Array.isArray(finding.evidence) ? finding.evidence : [];
    const quotes = evidence.map((item) => `
      <div class="evidence-card">
        <div class="evidence-head"><span>合同原文</span><span>${escapeHtml(item.block_id || "")}</span></div>
        <blockquote>${escapeHtml(item.quote || "")}</blockquote>
      </div>`
    ).join("");
    findingDetail.innerHTML = `
      <div class="detail-head"><h2>${escapeHtml(label)}</h2></div>
      <p class="detail-explanation">${escapeHtml(finding.explanation || "暂无说明。")}</p>
      ${quotes || '<p class="flow-note">本项无原文引用。</p>'}`;
  }

  function renderLegalDetails(title, clause, topic) {
    const references = topic?.references || [];
    const status = references.length ? `${references.length} 条资料` : LEGAL_STATUS_LABEL[topic?.status] || "待检索";
    const location = clause.blockIds.join("、");
    const cards = references.map((ref) => {
      const source = String(ref.sourceUrl || "").trim();
      const link = /^https?:\/\//i.test(source)
        ? `<a class="text-link" href="${escapeHtml(source)}" target="_blank" rel="noopener noreferrer">查看来源</a>`
        : "";
      return `
        <div class="evidence-card">
          <strong>${escapeHtml(ref.title)} ${escapeHtml(ref.articleNo || "")}</strong>
          <blockquote>${escapeHtml(ref.snippet)}</blockquote>
          ${link}
        </div>`;
    }).join("");
    const metadata = [topic?.label, `段落 ${location}`, references.length ? "法律 MCP · 待核验" : null].filter(Boolean);
    return `
      <details class="compact-details clause-legal">
        <summary>${escapeHtml(title)} <span class="badge outline">${status}</span></summary>
        <p class="flow-note">${escapeHtml(metadata.join(" · "))}</p>
        ${cards}
      </details>`;
  }

  function renderReviewLegal(legal) {
    const clauses = legal?.clauses || [];
    reviewLegal.hidden = !clauses.length;
    reviewLegalList.innerHTML = clauses.map((clause) =>
      renderLegalDetails(clause.label, clause, legal.topics?.[clause.topic])
    ).join("");
  }

  findingList.addEventListener("click", (event) => {
    const row = event.target.closest(".finding-row");
    if (!row) return;
    $$(".finding-row", findingList).forEach((item) => {
      item.classList.toggle("is-active", item === row);
      item.setAttribute("aria-pressed", String(item === row));
    });
    renderFindingDetail(Number(row.dataset.findingIndex));
  });

  async function loadReview() {
    const { runId, contractTitle } = Session.get();
    reviewContract.textContent = contractTitle || "";
    reviewContract.hidden = !contractTitle;
    reviewLayout.hidden = true;
    reviewLegal.hidden = true;
    reviewDecisionLink.hidden = true;
    showReviewStatus("");
    if (!runId) {
      showReviewNotice("导入合同并开始审查后，结果会显示在这里。");
      return;
    }
    showReviewNotice("正在获取审查结果…");
    try {
      const run = await ContractAPI.pollRun(runId, {
        untilStatuses: ["AWAITING_APPROVAL", "COMPLETED", "FAILED", "PENDING"],
        timeoutMs: 1800000,
        onTick: (current) => {
          if (Session.get().runId === runId) showReviewStatus(current.status);
        },
      });
      if (Session.get().runId !== runId) return;
      showReviewStatus(run.status);
      if (run.status === "FAILED") {
        const reason = run.errorMessage || run.errorCode || "未知原因";
        const hint = /非绑定样本/.test(reason) ? " 离线演示只支持内置样本。" : "";
        showReviewNotice("审查失败：" + reason + "。" + hint, runId);
        return;
      }
      const pending = run.status === "PENDING";
      if (pending) showReviewNotice("外部调用状态待核对。", runId);
      const result = await ContractAPI.getReviewResult(runId).catch((error) => {
        if (!pending || error.status !== 404) throw error;
        return null;
      });
      if (Session.get().runId !== runId) return;
      if (!result) return;
      reviewFindings = Array.isArray(result.report?.findings) ? result.report.findings : [];
      reviewRevisions = Array.isArray(result.revisions) ? result.revisions : [];
      reviewAwaitingApproval = (result.status || run.status) === "AWAITING_APPROVAL";
      if (!pending) showReviewNotice(reviewFindings.length ? "" : "暂无审查结果。");
      reviewLayout.hidden = !reviewFindings.length;
      renderFindings();
      renderReviewLegal(result.clauseLegal);
      reviewDecisionLink.textContent = result.decision ? "查看决定与导出" : "确认修改";
      reviewDecisionLink.hidden = !reviewAwaitingApproval && !result.decision;
      renderCandidates(reviewRevisions, result.decision, result.clauseLegal);
      if (result.decision) refreshAppliedVersion();
    } catch (error) {
      if (Session.get().runId === runId) showReviewNotice("加载失败：" + error.message, runId);
    }
  }

  onRouteEnter("review", loadReview);

  /* ------------------------------------------------------------------------
     P03 / revision decisions and export
     ------------------------------------------------------------------------ */

  const candidateList = $("#candidateList");
  const decisionSide = $("#decisionSide");
  const submitDecisionButton = $("#submitDecision");
  const submitDecisionLabel = submitDecisionButton.innerHTML;
  const decisionHint = $("#decisionHint");
  const decisionConflictRow = $("#decisionConflictRow");
  const decisionConflictCount = $("#decisionConflictCount");
  const resetDecisionsButton = $("#resetDecisions");
  const appliedPanel = $("#appliedPanel");
  const exportButton = $("#exportDocx");
  const exportLabel = exportButton.innerHTML;
  const exportResult = $("#exportResult");

  const OPERATION_LABEL = { REPLACE: "替换", INSERT_BEFORE: "段前插入", INSERT_AFTER: "段后插入" };

  let decisionsSubmitted = false;
  let submittingDecision = false;
  let resultVersionId = null;

  function currentCandidateCards() {
    return $$(".candidate", candidateList);
  }

  function renderCandidates(revisions, decision, legal) {
    decisionsSubmitted = Boolean(decision);
    resultVersionId = decision?.resultVersionId || null;
    if (decisionsSubmitted) reviewAwaitingApproval = false;
    appliedPanel.hidden = !decisionsSubmitted;
    exportResult.hidden = true;
    setAppliedMeta(null);

    if (!revisions.length) {
      candidateList.innerHTML = reviewAwaitingApproval || decisionsSubmitted
        ? '<p class="panel knowledge-empty">本次审查没有修改建议。</p>'
        : '<p class="panel knowledge-empty">审查完成后可在这里处理修改。</p>';
      updateDecisionUi();
      return;
    }

    const savedStates = new Map((decision?.items || []).map((item) =>
      [item.candidateId, item.decision === "ACCEPTED" ? "accepted" : "rejected"]
    ));
    const clausesByBlock = new Map((legal?.clauses || []).flatMap((clause) =>
      clause.blockIds.map((blockId) => [blockId, clause])
    ));
    candidateList.innerHTML = revisions.map((rev) => {
      const state = savedStates.get(rev.candidateId) || "undecided";
      const isReplace = rev.operation === "REPLACE";
      const operation = OPERATION_LABEL[rev.operation] || rev.operation;
      const label = REVIEW_RULE_LABEL[rev.ruleId] || rev.ruleId || "修改建议";
      const clause = clausesByBlock.get(rev.anchorBlockId);
      return `
        <article class="candidate" data-candidate="${escapeHtml(rev.candidateId)}" data-anchor="${escapeHtml(rev.anchorBlockId)}" data-operation="${escapeHtml(rev.operation)}" data-state="${state}">
          <header class="candidate-head">
            <div><strong>${escapeHtml(label)}</strong><span class="badge outline">${escapeHtml(operation)}</span></div>
            <span class="badge status-tag"></span>
          </header>
          <p class="candidate-anchor"><span>段落 ${escapeHtml(rev.anchorBlockId)}</span><span class="mono">${escapeHtml(rev.candidateId)}</span></p>
          <div class="diff">
            <div class="diff-row ${isReplace ? "diff-remove" : "diff-context"}"><span>原文</span><p>${escapeHtml(rev.originalText || "")}</p></div>
            <div class="diff-row diff-add"><span>${isReplace ? "建议" : "插入"}</span><p>${escapeHtml(rev.replacementText || "")}</p></div>
          </div>
          ${rev.reason ? `<details class="compact-details candidate-reason"><summary>修改理由</summary><p>${escapeHtml(rev.reason)}</p></details>` : ""}
          ${clause ? renderLegalDetails("对应条款法律资料", clause, legal.topics?.[clause.topic]) : ""}
          <footer class="candidate-foot" ${decisionsSubmitted ? "hidden" : ""}>
            <div class="decision-buttons">
              <button type="button" data-decision="accept" aria-pressed="false">接受</button>
              <button type="button" data-decision="reject" aria-pressed="false">拒绝</button>
            </div>
          </footer>
        </article>`;
    }).join("");
    updateDecisionUi();
  }

  function updateDecisionUi() {
    const cards = currentCandidateCards();
    const accepted = cards.filter((card) => card.dataset.state === "accepted");
    const rejected = cards.filter((card) => card.dataset.state === "rejected");
    const pending = cards.length - accepted.length - rejected.length;

    // 与后端 ConflictResolver 使用相同的锚点规则。
    const operationsByAnchor = new Map();
    const conflictingAnchors = new Set();
    for (const { dataset: { anchor, operation } } of accepted) {
      const operations = operationsByAnchor.get(anchor) || new Set();
      if (operations.has(operation) || operations.has("REPLACE") ||
          (operation === "REPLACE" && operations.size > 0)) {
        conflictingAnchors.add(anchor);
      }
      operations.add(operation);
      operationsByAnchor.set(anchor, operations);
    }

    cards.forEach((card) => {
      const isAccepted = card.dataset.state === "accepted";
      const isRejected = card.dataset.state === "rejected";
      card.classList.toggle("is-accepted", isAccepted);
      card.classList.toggle("is-rejected", isRejected);
      card.querySelector(".status-tag").textContent = isAccepted ? "已接受" : isRejected ? "已拒绝" : "待决定";
      card.querySelector(".candidate-foot").hidden = decisionsSubmitted;
      $$(".decision-buttons button", card).forEach((button) => {
        const pressed = button.dataset.decision === "accept" ? isAccepted : isRejected;
        button.setAttribute("aria-pressed", String(pressed));
        button.disabled = submittingDecision;
      });
    });

    const canDecide = reviewAwaitingApproval && !decisionsSubmitted && Boolean(Session.get().runId);
    const hasConflicts = conflictingAnchors.size > 0;
    decisionSide.hidden = !canDecide;
    setText("acceptedCount", String(accepted.length));
    setText("rejectedCount", String(rejected.length));
    setText("pendingCount", String(pending));
    decisionConflictRow.hidden = !hasConflicts;
    const conflictCountLabel = `${conflictingAnchors.size} 处冲突`;
    if (decisionConflictCount.textContent !== conflictCountLabel) decisionConflictCount.textContent = conflictCountLabel;
    submitDecisionButton.disabled = !canDecide || submittingDecision || pending > 0 || hasConflicts;
    resetDecisionsButton.hidden = submittingDecision || accepted.length + rejected.length === 0;

    decisionHint.textContent = hasConflicts
      ? `段落 ${[...conflictingAnchors].join("、")} 的建议冲突，请调整选择。`
      : pending === 0 && accepted.length === 0 ? "提交后可导出原版本。" : "";
    decisionHint.hidden = !decisionHint.textContent;
  }

  function setAppliedMeta(version) {
    setText("appliedTitle", resultVersionId ? "新版本已生成" : "原版本可导出");
    const label = $("#appliedVersion");
    label.hidden = version?.versionNo == null;
    label.textContent = label.hidden ? "" : `版本 v${version.versionNo}`;
  }

  async function refreshAppliedVersion() {
    const { contractId, versionId } = Session.get();
    if (!contractId || !(resultVersionId || versionId)) return;
    try {
      setAppliedMeta(await ContractAPI.getVersion(contractId, resultVersionId || versionId));
    } catch (_) { /* 版本标签加载失败不影响导出 */ }
  }

  candidateList.addEventListener("click", (event) => {
    const button = event.target.closest("[data-decision]");
    if (!button || decisionsSubmitted || submittingDecision) return;
    const card = button.closest(".candidate");
    card.dataset.state = button.dataset.decision === "accept" ? "accepted" : "rejected";
    updateDecisionUi();
  });

  submitDecisionButton.addEventListener("click", async () => {
    if (submitDecisionButton.disabled) return;
    const { runId } = Session.get();
    const acceptedIds = currentCandidateCards()
      .filter((card) => card.dataset.state === "accepted")
      .map((card) => card.dataset.candidate);
    submittingDecision = true;
    submitDecisionButton.textContent = "提交中…";
    updateDecisionUi();
    try {
      const decision = await ContractAPI.submitDecision(runId, { acceptedIds, operator: "ui-user" });
      if (Session.get().runId !== runId) return;
      decisionsSubmitted = true;
      reviewAwaitingApproval = false;
      resultVersionId = decision.resultVersionId || null;
      if (resultVersionId) Session.set({ versionId: resultVersionId });
      appliedPanel.hidden = false;
      exportResult.hidden = true;
      setAppliedMeta(null);
      await refreshAppliedVersion();
    } catch (error) {
      showToast(`提交失败：${error.message}`);
    } finally {
      submittingDecision = false;
      submitDecisionButton.innerHTML = submitDecisionLabel;
      updateDecisionUi();
    }
  });

  exportButton.addEventListener("click", async () => {
    if (exportButton.disabled) return;
    const { contractId, versionId } = Session.get();
    const target = resultVersionId || versionId;
    if (!contractId || !target) { showToast("缺少可导出的版本。"); return; }
    exportButton.disabled = true;
    exportButton.textContent = "导出中…";
    exportResult.hidden = true;
    try {
      const result = await ContractAPI.exportDocx(contractId, target, { exportedBy: "ui-user" });
      if (result.verificationStatus !== "PASSED" || !result.dataBase64 || !result.fileName) {
        throw new Error("导出校验未通过");
      }
      const bytes = Uint8Array.from(atob(result.dataBase64), (character) => character.charCodeAt(0));
      const url = URL.createObjectURL(new Blob([bytes], {
        type: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      }));
      const link = document.createElement("a");
      link.href = url;
      link.download = result.fileName;
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      exportResult.hidden = false;
    } catch (error) {
      showToast(`导出失败：${error.message}`);
    } finally {
      exportButton.disabled = false;
      exportButton.innerHTML = exportLabel;
    }
  });

  resetDecisionsButton.addEventListener("click", () => {
    if (decisionsSubmitted || submittingDecision) return;
    currentCandidateCards().forEach((card) => { card.dataset.state = "undecided"; });
    updateDecisionUi();
  });

  onRouteEnter("decide", async () => {
    const { runId } = Session.get();
    if (reviewRevisions.length) return;
    if (!runId) {
      renderCandidates([]);
      return;
    }
    try {
      const result = await ContractAPI.getReviewResult(runId);
      reviewRevisions = Array.isArray(result.revisions) ? result.revisions : [];
      reviewAwaitingApproval = result.status === "AWAITING_APPROVAL";
      renderCandidates(reviewRevisions, result.decision, result.clauseLegal);
      if (result.decision) refreshAppliedVersion();
    } catch (error) {
      reviewAwaitingApproval = false;
      candidateList.innerHTML = `<p class="panel knowledge-empty">无法加载审查结果：${escapeHtml(error.message)}</p>`;
      updateDecisionUi();
    }
  });

  /* ------------------------------------------------------------------------
     P04 / contract questions
     ------------------------------------------------------------------------ */

  const qaWorkspace = $("#qaWorkspace");
  const qaEmpty = $("#qaEmpty");
  const questionInput = $("#questionInput");
  const askButton = $("#askButton");
  const askLabel = askButton.innerHTML;
  const qaModelSelect = $("#qaModelSelect");
  const qaModelNote = $("#qaModelNote");
  const answerCard = $("#answerCard");
  const qaActions = $("#qaActions");
  const qaAuditLink = $("#qaAuditLink");
  const supplementButton = $("#supplementButton");
  const questionPlaceholder = questionInput.placeholder;

  const BUSINESS_STATUS_META = {
    ANSWERED: { badge: "answered", label: "已回答" },
    INSUFFICIENT: { badge: "insufficient", label: "证据不足" },
    NEEDS_INFO: { badge: "outline", label: "需补充信息" },
    FAILED: { badge: "failed", label: "执行失败" },
    PENDING: { badge: "outline", label: "待核对" },
  };

  let questionVersionId = null;
  let supplementTarget = null;
  let supplementing = false;

  function setSupplementTarget(target) {
    supplementTarget = target;
    supplementing = false;
    supplementButton.hidden = !target;
    supplementButton.setAttribute("aria-pressed", "false");
    questionInput.placeholder = questionPlaceholder;
  }

  function clearAnswer() {
    setSupplementTarget(null);
    answerCard.hidden = true;
    qaActions.hidden = true;
  }

  function updateQuestionScope() {
    const { versionId, contractTitle } = Session.get();
    if (questionVersionId !== versionId) clearAnswer();
    questionVersionId = versionId;
    qaWorkspace.hidden = !versionId;
    qaEmpty.hidden = Boolean(versionId);
    setText("qaScope", contractTitle || "当前合同");
  }

  onRouteEnter("ask", updateQuestionScope);
  qaModelSelect.addEventListener("change", () => { qaModelNote.hidden = !qaModelSelect.value; });

  function renderAnswer(result) {
    const status = result.businessStatus;
    const meta = BUSINESS_STATUS_META[status] || BUSINESS_STATUS_META.PENDING;
    const text = result.answerText || result.insufficientReason || result.neededInfo || result.failureReason || "";
    const citations = Array.isArray(result.citations) ? result.citations : [];
    const evidence = citations.map((item, index) => {
      const type = item.sourceType === "CONTRACT_BLOCK" ? "合同原文"
        : item.sourceType === "KNOWLEDGE_CHUNK" ? "知识资料" : item.sourceType || "资料";
      return `
        <div class="citation-item">
          <span class="citation-index">${index + 1}</span>
          <div>
            <div class="citation-meta"><span>${escapeHtml(type)}</span><span>${escapeHtml(item.docId || "")}</span></div>
            <blockquote>${escapeHtml(item.quote || "")}</blockquote>
          </div>
        </div>`;
    }).join("");
    answerCard.innerHTML = `
      <header class="answer-head"><h2>回答</h2><span class="badge ${meta.badge}">${meta.label}</span></header>
      <div class="answer-body"><p class="answer-text">${escapeHtml(text)}</p></div>
      ${evidence ? `<div class="citation-list">${evidence}</div>` : ""}`;
    answerCard.hidden = false;
    qaActions.hidden = false;
    qaAuditLink.hidden = !result.runId;
    if (result.runId) qaAuditLink.href = auditHref(result.runId) + "&tab=calls";
  }

  askButton.addEventListener("click", async () => {
    if (askButton.disabled) return;
    const question = questionInput.value.trim();
    if (!question) {
      showToast("请输入问题。");
      questionInput.focus();
      return;
    }
    const { versionId } = Session.get();
    if (!versionId) return;
    const followUp = supplementing ? supplementTarget : null;
    const payload = {
      questionText: followUp ? `${followUp.questionText}\n补充信息：${question}` : question,
      scopeMode: "CURRENT_CONTRACT",
      contractVersionIds: [versionId],
      idempotencyKey: ContractAPI.newIdempotencyKey(),
    };
    if (followUp) payload.relatedRunId = followUp.runId;
    if (qaModelSelect.value) payload.modelProfileId = qaModelSelect.value;

    askButton.disabled = true;
    askButton.textContent = "检索中…";
    qaActions.hidden = true;
    answerCard.hidden = true;
    let runId = null;
    try {
      const response = await ContractAPI.createQuestion(payload);
      runId = response.runId;
      setSupplementTarget(null);
      Session.logRun({
        runId, runType: "QUESTION", title: question,
        createdAt: new Date().toISOString(), status: response.status,
      });
      const run = await ContractAPI.pollRun(runId, {
        untilStatuses: ["COMPLETED", "FAILED", "PENDING"],
        timeoutMs: 180000,
      });
      if (Session.get().versionId !== versionId) return;
      if (run.status === "FAILED") {
        const reason = run.errorMessage || run.errorCode || "问答执行失败。";
        const hint = /非绑定/.test(reason) ? " 离线演示只支持内置样本。" : "";
        renderAnswer({ businessStatus: "FAILED", failureReason: reason + hint, runId });
        return;
      }
      if (run.status === "PENDING") {
        renderAnswer({ businessStatus: "PENDING", failureReason: "外部调用状态待核对。", runId });
        return;
      }
      const result = await ContractAPI.getQuestionResult(runId);
      if (Session.get().versionId !== versionId) return;
      renderAnswer({ ...result, runId });
      if (result.businessStatus === "NEEDS_INFO") {
        setSupplementTarget({ runId, questionText: payload.questionText });
      }
    } catch (error) {
      if (Session.get().versionId === versionId) {
        renderAnswer({ businessStatus: "FAILED", failureReason: error.message, runId });
        supplementButton.hidden = !supplementTarget;
      }
    } finally {
      askButton.disabled = false;
      askButton.innerHTML = askLabel;
    }
  });

  supplementButton.addEventListener("click", () => {
    if (!supplementTarget) return;
    if (!supplementing) {
      supplementing = true;
      supplementButton.setAttribute("aria-pressed", "true");
      questionInput.value = "";
      questionInput.placeholder = "填写需要补充的信息";
    }
    questionInput.focus();
  });

  $("#newQuestionButton").addEventListener("click", () => {
    clearAnswer();
    questionInput.value = "";
    questionInput.focus();
  });

  /* ------------------------------------------------------------------------
     P05 / knowledge snapshots（真实接通：来源、快照、核验、版本、构建、激活、检索）
     ------------------------------------------------------------------------ */

  const knowledgeList = $("#knowledgeList");
  const knowledgeDetail = $("#knowledgeDetail");
  const knowledgeFilter = $("#knowledgeFilter");
  const kbForms = $("#kbForms");
  const kbFormTitle = $("#kbFormTitle");
  const kbFormClose = $("#kbFormClose");
  const registerSourceForm = $("#registerSourceForm");
  const importSnapshotForm = $("#importSnapshotForm");
  const createVersionForm = $("#createVersionForm");
  const registerSourceButton = $("#registerSourceButton");
  const checkSourcesButton = $("#checkSourcesButton");

  const PUBLISH_STATUS_META = {
    PENDING_VERIFICATION: { badge: "outline", label: "待核验" },
    PENDING_REVIEW: { badge: "outline", label: "待审核" },
    PUBLISHED: { badge: "answered", label: "已发布" },
    REJECTED: { badge: "failed", label: "已拒绝" },
  };
  const KB_STATUS_META = {
    DRAFT: { badge: "outline", label: "草稿" },
    BUILDING: { badge: "outline", label: "构建中" },
    VALIDATED: { badge: "answered", label: "已验证" },
    ACTIVE: { badge: "answered", label: "当前使用" },
    RETIRED: { badge: "outline", label: "已退役" },
    FAILED: { badge: "failed", label: "失败" },
  };

  const kbState = { sources: [], snapshots: [], versions: [], filter: "ALL" };
  let kbSelectedSnapshot = null;

  async function loadKnowledge() {
    try {
      const [sources, snapshots, versions] = await Promise.all([
        ContractAPI.listSources(),
        ContractAPI.listSnapshots(),
        ContractAPI.listVersions(),
      ]);
      kbState.sources = Array.isArray(sources) ? sources : [];
      kbState.snapshots = Array.isArray(snapshots) ? snapshots : [];
      kbState.versions = Array.isArray(versions) ? versions : [];
    } catch (error) {
      setText("kbSummary", `知识资料加载失败：${error.message}`);
      return;
    }
    const active = kbState.versions.find((version) => version.status === "ACTIVE");
    setText("kbSummary", active
      ? `当前版本 ${active.versionLabel} · ${active.snapshotCount || 0} 份资料`
      : "尚无可用于检索的版本。");
    knowledgeFilter.hidden = !kbState.snapshots.length;
    $("#importSnapshotButton").hidden = !kbState.sources.length;
    $("#createVersionButton").hidden = !kbState.snapshots.some((snapshot) => snapshot.publishStatus === "PENDING_REVIEW");
    renderKnowledgeList();
    renderVersionList();
    renderSourceSelect();
  }

  function renderKnowledgeList() {
    if (!knowledgeList) return;
    const list = kbState.snapshots.filter(
      (s) => kbState.filter === "ALL" || s.publishStatus === kbState.filter);
    if (kbSelectedSnapshot && !kbState.snapshots.some((s) => s.id === kbSelectedSnapshot)) {
      kbSelectedSnapshot = null;
      renderSnapshotDetail(null);
    }
    if (!list.length) {
      knowledgeList.innerHTML = kbState.snapshots.length
        ? '<p class="knowledge-empty">暂无符合条件的资料。</p>'
        : '<p class="knowledge-empty">暂无资料。登记来源后可导入。</p>';
      return;
    }
    knowledgeList.innerHTML = list.map((s) => {
      const meta = PUBLISH_STATUS_META[s.publishStatus] || { badge: "outline", label: s.publishStatus };
      const date = s.fetchedAt ? s.fetchedAt.slice(0, 16).replace("T", " ") : "—";
      return `
        <button class="knowledge-row${kbSelectedSnapshot === s.id ? " is-selected" : ""}" data-snapshot-id="${escapeHtml(s.id)}" type="button">
          <span class="knowledge-row-main"><strong>${escapeHtml(s.title || "（无标题）")}</strong><small>${escapeHtml(s.sourceCode || "—")} · ${escapeHtml(s.versionLabel || "")} · ${escapeHtml(date)}</small></span>
          <span class="badge ${meta.badge}">${escapeHtml(meta.label)}</span>
        </button>`;
    }).join("");
    $$(".knowledge-row", knowledgeList).forEach((row) => {
      row.addEventListener("click", () => {
        kbSelectedSnapshot = row.dataset.snapshotId;
        renderKnowledgeList();
        renderSnapshotDetail(kbState.snapshots.find((s) => s.id === kbSelectedSnapshot) || null);
      });
    });
  }

  async function renderSnapshotDetail(snapshot) {
    if (!knowledgeDetail) return;
    knowledgeDetail.hidden = !snapshot;
    if (!snapshot) {
      knowledgeDetail.innerHTML = "";
      return;
    }
    knowledgeDetail.innerHTML = '<p class="knowledge-empty">正在加载快照详情…</p>';
    try {
      const detail = await ContractAPI.getSnapshot(snapshot.id);
      const meta = PUBLISH_STATUS_META[detail.publishStatus] || { badge: "outline", label: detail.publishStatus };
      const chunks = Array.isArray(detail.chunks) ? detail.chunks : [];
      const chunksHtml = chunks.length
        ? chunks.map((c) => `
            <div class="kb-chunk"><span class="mono">${escapeHtml(c.chunkId || "")} · ${escapeHtml(c.chunkType || "")}</span><p>${escapeHtml(c.text || "")}</p></div>`).join("")
        : '<p class="knowledge-empty">暂无切分块。</p>';
      const actions = [];
      if (detail.publishStatus === "PENDING_VERIFICATION") {
        actions.push('<button class="btn btn-dark" data-snap-action="submit" type="button">提交核验</button>');
        actions.push('<button class="btn btn-outline" data-snap-action="reject" type="button">拒绝</button>');
      } else if (detail.publishStatus === "PENDING_REVIEW") {
        actions.push('<button class="btn btn-outline" data-snap-action="reject" type="button">拒绝</button>');
      } else if (detail.publishStatus === "REJECTED") {
        actions.push(`<p class="kb-action-hint">拒绝原因：${escapeHtml(detail.rejectionReason || "—")}</p>`);
      }
      knowledgeDetail.innerHTML = `
        <div class="detail-head">
          <h2>${escapeHtml(detail.title || "无标题")}</h2>
          <span class="badge ${meta.badge}">${escapeHtml(meta.label)}</span>
        </div>
        <p class="flow-note">法律效力 · ${escapeHtml(detail.legalEffectStatus === "UNKNOWN" ? "待核实" : detail.legalEffectStatus || "待核实")}</p>
        ${actions.length ? `<div class="kb-snap-actions">${actions.join("")}</div>` : ""}
        <details class="compact-details">
          <summary>资料正文</summary>
          ${chunksHtml}
        </details>`;
      bindSnapshotActions(snapshot.id);
    } catch (error) {
      knowledgeDetail.innerHTML = `<p class="knowledge-empty">快照详情加载失败：${escapeHtml(error.message)}</p>`;
    }
  }

  function bindSnapshotActions(snapshotId) {
    if (!knowledgeDetail) return;
    const submitBtn = knowledgeDetail.querySelector('[data-snap-action="submit"]');
    const rejectBtn = knowledgeDetail.querySelector('[data-snap-action="reject"]');
    submitBtn?.addEventListener("click", async () => {
      submitBtn.disabled = true;
      try {
        await ContractAPI.submitSnapshot(snapshotId, { operator: "ui-user" });
        showToast("已提交核验，进入待审核。");
        await loadKnowledge();
        renderSnapshotDetail(kbState.snapshots.find((s) => s.id === snapshotId) || null);
      } catch (error) {
        showToast(`提交失败：${error.message}`);
        submitBtn.disabled = false;
      }
    });
    rejectBtn?.addEventListener("click", async () => {
      const reason = window.prompt("拒绝原因（必填）：");
      if (!reason || !reason.trim()) { showToast("拒绝必须填写原因。"); return; }
      rejectBtn.disabled = true;
      try {
        await ContractAPI.rejectSnapshot(snapshotId, { operator: "ui-user", reason: reason.trim() });
        showToast("已拒绝该快照。");
        await loadKnowledge();
        renderSnapshotDetail(kbState.snapshots.find((s) => s.id === snapshotId) || null);
      } catch (error) {
        showToast(`拒绝失败：${error.message}`);
        rejectBtn.disabled = false;
      }
    });
  }

  function renderVersionList() {
    const el = $("#kbVersionList");
    if (!el) return;
    if (!kbState.versions.length) {
      el.innerHTML = '<p class="knowledge-empty">库内没有知识库版本。</p>';
      return;
    }
    el.innerHTML = kbState.versions.map((v) => {
      const meta = KB_STATUS_META[v.status] || { badge: "outline", label: v.status };
      const actions = [];
      if (v.status === "DRAFT" || v.status === "FAILED") {
        const label = v.status === "FAILED" ? "重试构建" : "构建索引";
        actions.push(`<button class="btn btn-small btn-dark" data-kb-action="build" data-kb-id="${escapeHtml(v.id)}" type="button">${label}</button>`);
      }
      if (v.status === "VALIDATED") {
        actions.push(`<button class="btn btn-small btn-dark" data-kb-action="activate" data-kb-id="${escapeHtml(v.id)}" type="button">激活切换</button>`);
      }
      const degraded = v.indexDegraded ? " · 降级索引" : "";
      return `
        <div class="kb-version-row">
          <div class="kb-version-main">
            <strong>${escapeHtml(v.versionLabel || v.id)}</strong>
            <small>${v.snapshotCount ?? 0} 快照 · ${v.chunkCount ?? 0} 分块${degraded}</small>
          </div>
          <span class="badge ${meta.badge}">${escapeHtml(meta.label)}</span>
          <span class="kb-version-actions">${actions.join("")}</span>
        </div>`;
    }).join("");
    $$("[data-kb-action]", el).forEach((btn) => {
      btn.addEventListener("click", () => onKbAction(btn.dataset.kbAction, btn.dataset.kbId, btn));
    });
  }

  async function onKbAction(action, versionId, btn) {
    btn.disabled = true;
    try {
      if (action === "build") {
        showToast("正在构建索引…");
        const version = await ContractAPI.buildVersion(versionId);
        showToast(version.status === "VALIDATED"
          ? "索引构建完成，可激活切换。"
          : "索引未通过验证，可重试构建。");
      } else if (action === "activate") {
        await ContractAPI.activateVersion(versionId, { operator: "ui-user" });
        showToast("已激活新版本，旧版本退役。");
      }
      await loadKnowledge();
    } catch (error) {
      showToast(`操作失败：${error.message}`);
      btn.disabled = false;
      if (action === "build") await loadKnowledge();
    }
  }

  function openKbForm(formId, title) {
    if (!kbForms) return;
    kbForms.hidden = false;
    if (kbFormTitle) kbFormTitle.textContent = title;
    [registerSourceForm, importSnapshotForm, createVersionForm].forEach((form) => {
      if (form) form.hidden = form.id !== formId;
    });
    kbForms.scrollIntoView({ behavior: reduceMotion ? "auto" : "smooth", block: "start" });
  }

  kbFormClose?.addEventListener("click", () => { if (kbForms) kbForms.hidden = true; });

  registerSourceButton?.addEventListener("click", () => openKbForm("registerSourceForm", "登记来源"));
  $("#importSnapshotButton")?.addEventListener("click", () => openKbForm("importSnapshotForm", "导入资料快照"));
  $("#createVersionButton")?.addEventListener("click", () => openKbForm("createVersionForm", "创建版本"));

  $("#srcSubmit")?.addEventListener("click", async () => {
    const sourceCode = $("#srcCode").value.trim();
    const title = $("#srcTitle").value.trim();
    if (!sourceCode || !title) { showToast("来源编码与标题必填。"); return; }
    try {
      await ContractAPI.registerSource({
        sourceCode, title,
        sourceType: $("#srcType").value,
        issuingAuthority: $("#srcAuthority").value.trim() || null,
        jurisdiction: $("#srcJurisdiction").value.trim() || "中国大陆",
        sourceOrigin: $("#srcOrigin").value,
      });
      showToast(`来源已登记：${sourceCode}`);
      ["srcCode", "srcTitle", "srcAuthority"].forEach((id) => {
        const node = $(`#${id}`);
        if (node) node.value = "";
      });
      await loadKnowledge();
    } catch (error) {
      showToast(`登记失败：${error.message}`);
    }
  });

  function renderSourceSelect() {
    const sel = $("#snapSource");
    if (!sel) return;
    const prev = sel.value;
    sel.innerHTML = kbState.sources.length
      ? kbState.sources.map((s) =>
          `<option value="${escapeHtml(s.sourceCode)}">${escapeHtml(s.sourceCode)} · ${escapeHtml(s.title)}</option>`).join("")
      : '<option value="">（请先登记来源）</option>';
    if (prev && kbState.sources.some((s) => s.sourceCode === prev)) sel.value = prev;
  }

  $("#snapSubmit")?.addEventListener("click", async () => {
    const sourceCode = $("#snapSource").value;
    const content = $("#snapContent").value.trim();
    if (!sourceCode) { showToast("请先登记来源。"); return; }
    if (!content) { showToast("请粘贴资料正文。"); return; }
    const source = kbState.sources.find((s) => s.sourceCode === sourceCode);
    try {
      const resp = await ContractAPI.importSnapshot({
        sourceCode,
        title: $("#snapTitle").value.trim() || null,
        content,
        sourceType: source ? source.sourceType : "OTHER",
        obtainedVia: "MANUAL_IMPORT",
        legalEffectStatus: "UNKNOWN",
      });
      showToast(`快照已导入（${resp.versionLabel || ""}，待核验）。`);
      $("#snapContent").value = "";
      $("#snapTitle").value = "";
      await loadKnowledge();
    } catch (error) {
      showToast(`导入失败：${error.message}`);
    }
  });

  $("#versionSubmit")?.addEventListener("click", async () => {
    const versionLabel = $("#kbVersionLabel").value.trim();
    if (!versionLabel) { showToast("版本标签必填。"); return; }
    const pendingIds = kbState.snapshots
      .filter((s) => s.publishStatus === "PENDING_REVIEW")
      .map((s) => s.id);
    if (!pendingIds.length) { showToast("没有「待审核」快照；请先导入快照并提交核验。"); return; }
    try {
      const resp = await ContractAPI.createVersion({
        versionLabel, snapshotIds: pendingIds, operator: "ui-user",
      });
      showToast(`版本已创建（${resp.versionLabel}，DRAFT），可在下方构建索引。`);
      $("#kbVersionLabel").value = "";
      if (kbForms) kbForms.hidden = true;
      await loadKnowledge();
    } catch (error) {
      showToast(`创建失败：${error.message}`);
    }
  });

  $("#kbRetrieveButton")?.addEventListener("click", async () => {
    const query = $("#kbQuery").value.trim();
    if (!query) { showToast("请输入检索词。"); return; }
    const active = kbState.versions.find((v) => v.status === "ACTIVE") || null;
    const resultBox = $("#kbRetrieveResult");
    try {
      const resp = await ContractAPI.retrieveKb({ query, kbVersionId: active ? active.id : undefined, topK: 5 });
      const hits = Array.isArray(resp.hits) ? resp.hits : [];
      if (resultBox) {
        resultBox.hidden = false;
        resultBox.innerHTML = `
          <div class="kb-retrieve-head"><strong>命中 ${hits.length} 条</strong><span>${resp.degraded ? "降级索引（字符计数嵌入）" : "向量检索"}</span></div>
          ${hits.length
            ? hits.map((h, i) => `
                <div class="kb-hit">
                  <span class="citation-index">[${i + 1}]</span>
                  <div>
                    <span class="mono">${escapeHtml(h.docId || "")} · score ${escapeHtml(String(h.score ?? "—"))}</span>
                    <blockquote>“${escapeHtml(h.text || "")}”</blockquote>
                  </div>
                </div>`).join("")
            : '<p class="knowledge-empty">无命中。</p>'}`;
      }
    } catch (error) {
      if (resultBox) {
        resultBox.hidden = false;
        resultBox.innerHTML = `<p class="knowledge-empty">检索失败：${escapeHtml(error.message)}</p>`;
      }
    }
  });

  knowledgeFilter.addEventListener("change", () => {
    kbState.filter = knowledgeFilter.value;
    renderKnowledgeList();
  });

  checkSourcesButton?.addEventListener("click", async () => {
    if (checkSourcesButton.disabled) return;
    checkSourcesButton.disabled = true;
    try {
      const resp = await ContractAPI.checkSources();
      const count = Array.isArray(resp) ? resp.length : resp?.checked;
      showToast(count ? `来源检查返回 ${count} 条记录。` : "未返回来源检查记录。");
    } catch (error) {
      showToast(`来源检查失败：${error.message}`);
    } finally {
      checkSourcesButton.disabled = false;
    }
  });

  onRouteEnter("knowledge", loadKnowledge);

  /* ------------------------------------------------------------------------
     P06 / audit
     ------------------------------------------------------------------------ */

  const taskTableBody = $("#taskTable tbody");
  const auditDetail = $("#auditDetail");
  const auditToolbar = $("#auditToolbar");
  const auditTabs = $$(".audit-tab");
  const auditPanes = $$("[data-audit-pane]");
  const auditCallsTab = $("#auditCallsTab");
  const auditSearch = $("#auditSearch");
  const callsTableBody = $("#callsTableBody");
  const exportAuditButton = $("#exportAuditButton");
  const manualReviewPanel = $("#manualReviewPanel");
  const manualConclusions = $("#manualConclusions");
  const manualOperator = $("#manualOperator");
  const manualBasis = $("#manualBasis");
  const manualResponseField = $("#manualResponseField");
  const manualResponse = $("#manualResponse");

  let auditRunId = null;
  let manualCall = null;

  const CALL_STATUS = {
    DONE: { badge: "answered", label: "已完成" },
    FAILED: { badge: "failed", label: "失败" },
    UNCERTAIN: { badge: "missing", label: "待核对" },
    SENDING: { badge: "outline", label: "发送中" },
    RESERVED: { badge: "outline", label: "待发送" },
  };
  const CALL_KIND_LABEL = { MODEL: "模型", LEGAL_MCP: "法律 MCP", OFFICIAL_WEB: "官方网页" };
  const RUN_TYPE_LABEL = { REVIEW: "审查", QUESTION: "问答" };

  function renderManualReview(call) {
    if (manualCall?.id !== call?.id) manualResponse.value = "";
    manualCall = call || null;
    manualReviewPanel.hidden = !manualCall;
    manualResponseField.hidden = manualCall?.callKind !== "MODEL";
    if (!manualCall) return;
    setText("manualCallRef", `#${manualCall.id} · 步骤 ${manualCall.stepNo ?? "—"}`);
    setText("manualProvider", manualCall.provider || "—");
    setText("manualSha", manualCall.requestSha256 || "—");
  }

  async function submitManualReview(conclusion) {
    if (!manualCall || !auditRunId) return;
    const operator = manualOperator.value.trim();
    const vendorBasis = manualBasis.value.trim();
    if (!operator) { showToast("请填写操作人。"); manualOperator.focus(); return; }
    if (!vendorBasis) { showToast("请填写核对依据。"); manualBasis.focus(); return; }
    let modelResponse = null;
    if (conclusion === "CONFIRMED_DONE" && manualCall.callKind === "MODEL" && manualResponse.value.trim()) {
      try {
        modelResponse = JSON.parse(manualResponse.value);
        if (!modelResponse || typeof modelResponse !== "object" || Array.isArray(modelResponse)) throw new Error();
      } catch {
        showToast("模型响应必须是完整的 JSON 对象。");
        manualResponse.focus();
        return;
      }
    }
    const runId = auditRunId;
    const buttons = $$("[data-manual-conclusion]", manualConclusions);
    buttons.forEach((button) => { button.disabled = true; });
    try {
      const result = await ContractAPI.manualReview(runId, manualCall.id, {
        operator, vendorBasis, requestSha256: manualCall.requestSha256, conclusion, modelResponse,
      });
      showToast(result.responseRequired ? "已保存核对记录，仍需补充供应商响应。" : "核对结论已保存。");
      if (auditRunId === runId) {
        manualOperator.value = "";
        manualBasis.value = "";
        manualResponse.value = "";
        await renderAuditDetailFromRun(runId);
      }
      refreshRowStatuses();
    } catch (error) {
      showToast(`核对提交失败：${error.message}`);
    } finally {
      buttons.forEach((button) => { button.disabled = false; });
    }
  }

  manualConclusions.addEventListener("click", (event) => {
    const button = event.target.closest("[data-manual-conclusion]");
    if (button) submitManualReview(button.dataset.manualConclusion);
  });

  async function renderCalls(runId) {
    auditCallsTab.hidden = !runId;
    renderManualReview(null);
    if (!runId) return;
    callsTableBody.innerHTML = '<tr><td colspan="4" class="knowledge-empty">正在读取调用记录…</td></tr>';
    try {
      const response = await ContractAPI.listCalls(runId);
      if (auditRunId !== runId) return;
      const calls = Array.isArray(response) ? response : [];
      renderManualReview(calls.find((call) => call.sendState === "UNCERTAIN"));
      callsTableBody.innerHTML = calls.map((call) => {
        const kind = CALL_KIND_LABEL[call.callKind] || call.callKind || "—";
        const status = CALL_STATUS[call.sendState] || { badge: "outline", label: call.sendState || "—" };
        return `
          <tr>
            <td><strong>${escapeHtml(kind)}</strong>${call.toolName ? `<small>${escapeHtml(call.toolName)}</small>` : ""}</td>
            <td>${escapeHtml(call.provider || "—")}</td>
            <td><span class="badge ${status.badge}">${escapeHtml(status.label)}</span></td>
            <td>${escapeHtml(call.errorCode || "—")}</td>
          </tr>`;
      }).join("") || '<tr><td colspan="4" class="knowledge-empty">本次运行没有外部调用记录。</td></tr>';
    } catch (error) {
      if (auditRunId === runId) {
        callsTableBody.innerHTML = `<tr><td colspan="4" class="knowledge-empty">读取失败：${escapeHtml(error.message)}</td></tr>`;
      }
    }
  }

  function currentAuditRows() {
    return $$("tr[data-run-id]", taskTableBody);
  }

  function auditStatusBadge(status) {
    const badge = status === "COMPLETED" ? "answered" : status === "FAILED" ? "failed" : "outline";
    return `<span class="badge ${badge}">${escapeHtml(RUN_STATUS_LABEL[status] || status || "未知")}</span>`;
  }

  function setAuditPane(name) {
    auditTabs.forEach((tab) => {
      const active = tab.dataset.auditTab === name;
      tab.classList.toggle("is-active", active);
      tab.setAttribute("aria-pressed", String(active));
    });
    auditPanes.forEach((pane) => { pane.hidden = pane.dataset.auditPane !== name; });
  }

  function renderAuditRows() {
    const history = Session.get().history || [];
    const hasHistory = Boolean(history.length);
    auditRunId = null;
    auditDetail.hidden = true;
    auditToolbar.hidden = exportAuditButton.hidden = !hasHistory;
    renderCalls(null);
    setAuditPane("tasks");
    taskTableBody.innerHTML = history.map((entry) => {
      const title = entry.title || entry.runId || "运行记录";
      const time = entry.createdAt
        ? new Date(entry.createdAt).toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit" }) : "—";
      return `
        <tr data-run-id="${escapeHtml(entry.runId || "")}">
          <td><button type="button" class="table-run-label" aria-pressed="false">${escapeHtml(title)}</button></td>
          <td>${escapeHtml(RUN_TYPE_LABEL[entry.runType] || entry.runType || "")}</td>
          <td>${auditStatusBadge(entry.status)}</td>
          <td>${escapeHtml(time)}</td>
        </tr>`;
    }).join("") || '<tr><td colspan="4" class="knowledge-empty">这个浏览器还没有运行记录。</td></tr>';

    const rows = currentAuditRows();
    rows.forEach((row) => {
      row.addEventListener("click", () => {
        rows.forEach((item) => {
          item.classList.toggle("is-selected", item === row);
          item.querySelector(".table-run-label").setAttribute("aria-pressed", String(item === row));
        });
        renderAuditDetailFromRun(row.dataset.runId);
      });
    });
    applyAuditFilter();
    refreshRowStatuses();

    const params = new URLSearchParams(window.location.hash.split("?")[1]);
    const wanted = rows.find((row) => row.dataset.runId === params.get("run"));
    if (wanted) {
      wanted.click();
      if (params.get("tab") === "calls") setAuditPane("calls");
    }
  }

  exportAuditButton.addEventListener("click", () => {
    const history = Session.get().history || [];
    if (!history.length) return;
    const blob = new Blob([JSON.stringify(history, null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = `contract-review-runs-${new Date().toISOString().slice(0, 10)}.json`;
    document.body.append(link);
    link.click();
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  });

  async function refreshRowStatuses() {
    await Promise.all(currentAuditRows().map(async (row) => {
      try {
        const run = await ContractAPI.getRun(row.dataset.runId);
        row.cells[2].innerHTML = auditStatusBadge(run.status);
      } catch (_) { /* 保留本机已有记录 */ }
    }));
    applyAuditFilter();
  }

  async function renderAuditDetailFromRun(runId) {
    auditRunId = runId;
    auditDetail.hidden = false;
    auditDetail.innerHTML = '<p class="knowledge-empty">正在读取任务详情…</p>';
    renderCalls(runId);
    try {
      const [run, events] = await Promise.all([
        ContractAPI.getRun(runId), ContractAPI.listEvents(runId).catch(() => []),
      ]);
      if (auditRunId !== runId) return;
      const meta = [
        ["任务编号", runId],
        ["模型", run.modelIdentifier],
        ["合同版本", run.contractVersionId],
        ["耗时", run.elapsedMs != null ? `${(run.elapsedMs / 1000).toFixed(1)} 秒` : null],
        ["费用", run.costKnown ? `${run.costEstimateMicro / 1e6} ${run.costCurrency || ""}` : null],
      ].filter(([, value]) => value).map(([label, value]) =>
        `<div><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong></div>`
      ).join("");
      const timeline = (Array.isArray(events) ? events : []).map((event) => `
        <div class="timeline-item">
          <span class="timeline-dot"></span>
          <div class="timeline-body">
            <strong>${escapeHtml(event.eventType || "事件")}</strong>
            <p>${escapeHtml(event.message || "")}</p>
          </div>
        </div>`
      ).join("");
      auditDetail.innerHTML = `
        <div class="panel-head"><h2>任务详情</h2>${auditStatusBadge(run.status)}</div>
        ${run.errorMessage ? `<p class="flow-note">${escapeHtml(run.errorMessage)}</p>` : ""}
        <div class="ad-meta">${meta}</div>
        ${timeline ? `<details class="compact-details"><summary>运行事件</summary><div class="timeline">${timeline}</div></details>` : ""}`;
    } catch (error) {
      if (auditRunId === runId) {
        auditDetail.innerHTML = `<p class="knowledge-empty">读取失败：${escapeHtml(error.message)}</p>`;
      }
    }
  }

  auditTabs.forEach((tab) => {
    tab.addEventListener("click", () => setAuditPane(tab.dataset.auditTab));
  });

  function applyAuditFilter() {
    const query = auditSearch.value.trim().toLowerCase();
    currentAuditRows().forEach((row) => {
      const content = row.textContent + " " + row.dataset.runId;
      row.hidden = !content.toLowerCase().includes(query);
    });
  }

  auditSearch.addEventListener("input", applyAuditFilter);
  onRouteEnter("audit", renderAuditRows);

  updateImportUi();
  updateDecisionUi();
  enterRoute(routeFromHash());
})();
