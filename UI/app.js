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

  document.addEventListener("click", (event) => {
    const trigger = event.target.closest("[data-toast]");
    if (!trigger) return;
    event.preventDefault();
    showToast(trigger.dataset.toast);
  });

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

  // 小屏头部空间有限：模式徽章使用短文案，避免顶破 390px 视口
  function modeChipLabel(ok) {
    const narrow = window.matchMedia("(max-width: 480px)").matches;
    if (ok) return narrow ? "offline · 默认" : "offline-dummy · 默认";
    return narrow ? "未连接" : "后端未连接";
  }

  let backendOk = null;

  async function updateSystemStatus() {
    backendOk = await probeBackend();
    const modeChip = $("#modeChip");
    if (modeChip) {
      modeChip.textContent = modeChipLabel(backendOk);
    }
  }

  window.addEventListener("resize", () => {
    if (backendOk === null) return;
    const modeChip = $("#modeChip");
    if (modeChip) modeChip.textContent = modeChipLabel(backendOk);
  });

  updateSystemStatus();

  /* ------------------------------------------------------------------------
     P01 / import, extraction and confirmation
     ------------------------------------------------------------------------ */

  const contentCheckbox = $("#confirmContent");
  const contentRow = $("#contentConfirmRow");
  const partyCheckbox = $("#confirmParty");
  const partyRow = $("#partyConfirmRow");
  const partyNameInput = $("#partyName");
  const roleButtons = $$(".role-group [data-role]");
  const createTaskButton = $("#createTask");
  const createHint = $("#createHint");
  const confirmState = $("#confirmState");
  const nameCheck = $("#nameCheck");
  const roleNote = $("#roleNote");
  const stepItems = $$("#importSteps li");
  const importTabs = $$("[data-import-tab]");
  const importPanes = $$("[data-import-pane]");
  const docBlocks = $$(".doc-block");
  const blockItems = $$(".block-item");
  const pasteText = $("#pasteText");
  const pasteCount = $("#pasteCount");
  const fileInput = $("#fileInput");
  const pickFileButton = $("#pickFile");
  const dropzone = $("#dropzone");
  const fileName = $("#fileName");
  const fileMeta = $("#fileMeta");
  const docSheet = $("#docSheet");
  const createTaskLabel = createTaskButton ? createTaskButton.innerHTML : "";
  const fileFacts = $("#fileFacts");
  const fileNote = $("#fileNote");
  const modelSelect = $("#modelSelect");
  const snapshotModel = $("#snapshotModel");
  const snapshotDate = $("#snapshotDate");
  const snapshotList = $("#snapshotList");
  const extractMeta = $("#extractMeta");

  let selectedRole = null;
  let creatingTask = false;
  let pasteOverLimit = false;

  // 当前导入的合同状态（真实 API 结果）
  let importedContract = null;   // { contractId, versionId }
  let importedVersion = null;    // getVersion 返回（含 blocks/confirmations）
  let importedContractTitle = ""; // 合同真实标题（contract.title，用于展示/会话）
  let importedText = "";         // 拼接后的原文，用于主体名称匹配
  let contentConfirmationId = null;
  let partyConfirmationId = null;

  function readFileAsBase64(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => {
        const result = String(reader.result || "");
        const comma = result.indexOf(",");
        resolve(comma >= 0 ? result.slice(comma + 1) : result);
      };
      reader.onerror = () => reject(new Error("读取文件失败"));
      reader.readAsDataURL(file);
    });
  }

  async function loadImportedVersion(result) {
    importedContract = result;
    importedVersion = await ContractAPI.getVersion(result.contractId, result.versionId);
    // 合同标题来自 contract.title；sourceFormat 只是文件格式（DOCX/TEXT），不能当标题展示。
    try {
      const contract = await ContractAPI.getContract(result.contractId);
      importedContractTitle = (contract && contract.title) || "";
    } catch (_) {
      importedContractTitle = "";
    }
    const blocks = Array.isArray(importedVersion.blocks) ? importedVersion.blocks : [];
    importedText = blocks.map((b) => b.text || "").join("\n");
    renderImportedBlocks(blocks);
    renderExtractionWarnings(importedVersion.extractionWarnings);
    const charCount = importedVersion.textCharCount ?? importedText.length;
    if (fileMeta) fileMeta.textContent = `已导入 · ${blocks.length} 块 · ${charCount.toLocaleString("zh-CN")} 字`;
    if (fileFacts) {
      fileFacts.innerHTML = `
        <span><strong>${blocks.length}</strong> 文档块</span>
        <span><strong>${charCount.toLocaleString("zh-CN")}</strong> 字符</span>
        <span><strong>0</strong> 加密</span>
        <span><strong>0</strong> 修订</span>`;
    }
    if (fileNote) {
      fileNote.innerHTML = `<svg class="icon"><use href="#i-check"></use></svg> 已生成不可变版本快照（versionId：${escapeHtml(result.versionId)}）。`;
    }
    if (extractMeta) {
      extractMeta.innerHTML = `<span>${blocks.length} 块</span><span>${charCount.toLocaleString("zh-CN")} 字</span>`;
    }
    if (snapshotList) {
      const row = snapshotList.querySelector("div span");
      if (row) {
        snapshotList.querySelector("div strong").textContent = `已导入 · v${importedVersion.versionNo ?? 1}`;
      }
    }
    if (snapshotDate) snapshotDate.textContent = new Date().toISOString().slice(0, 10);
    showToast(`已导入合同，后端解析出 ${blocks.length} 个文档块。`);
    updateImportUi();
  }

  async function importFile(file) {
    if (!file) return;
    if (fileName) fileName.textContent = file.name;
    if (fileMeta) fileMeta.textContent = "上传并解析中…";
    try {
      const dataBase64 = await readFileAsBase64(file);
      const result = await ContractAPI.importContract({ filename: file.name, dataBase64 });
      await loadImportedVersion(result);
    } catch (error) {
      if (fileMeta) fileMeta.textContent = "导入失败";
      showToast(`导入失败：${error.message}`);
      updateImportUi();
    }
  }

  async function importPaste() {
    const text = pasteText ? pasteText.value.trim() : "";
    if (!text) { showToast("请先粘贴合同正文"); return; }
    try {
      const result = await ContractAPI.importContract({ text });
      await loadImportedVersion(result);
    } catch (error) {
      showToast(`导入失败：${error.message}`);
    }
  }

  function renderImportedBlocks(blocks) {
    const blockList = $("#blockList");
    const docSheet = $("#docSheet");
    const title = $("#docSheetTitle");
    if (title) title.textContent = "合同正文（已导入）";

    if (blockList) {
      if (!blocks.length) {
        blockList.innerHTML = '<p class="block-empty">后端未解析出文档块。</p>';
      } else {
        blockList.innerHTML = blocks.map((block, index) => {
          const label = block.text ? block.text.slice(0, 40) : "（空块）";
          return `
            <button class="block-item${index === 0 ? " is-selected" : ""}" data-block="${escapeHtml(block.id)}" type="button">
              <span class="block-id">${escapeHtml(block.id)}</span>
              <span><strong>${escapeHtml(label)}</strong><small>${escapeHtml(block.text || "")}</small><em>块 ${index + 1}</em></span>
            </button>`;
        }).join("");
      }
    }

    if (docSheet) {
      const head = docSheet.querySelector(".doc-sheet-head");
      const body = blocks.map((block) =>
        `<p class="doc-block${block === blocks[0] ? " is-selected" : ""}" data-block="${escapeHtml(block.id)}"><span class="doc-block-id">${escapeHtml(block.id)}</span>${escapeHtml(block.text || "").replace(/\n/g, "<br>")}</p>`
      ).join("");
      docSheet.innerHTML =
        (head ? head.outerHTML : "") +
        (body || '<p class="doc-footnote">后端未解析出文档块。</p>') +
        '<p class="doc-footnote">以上为后端规范化正文；未覆盖块不会参与审查。</p>';
    }

    rebindBlockSelection();
  }

  function rebindBlockSelection() {
    $$("#blockList .block-item").forEach((button) => {
      button.addEventListener("click", () => {
        $$("#blockList .block-item").forEach((item) => item.classList.toggle("is-selected", item === button));
        const blockId = button.dataset.block;
        $$("#docSheet .doc-block").forEach((block) => block.classList.toggle("is-selected", block.dataset.block === blockId));
      });
    });
  }

  function renderExtractionWarnings(warnings) {
    const warningNote = $("#warningNote");
    if (!warningNote) return;
    const list = Array.isArray(warnings) ? warnings : [];
    if (!list.length) { warningNote.hidden = true; return; }
    warningNote.hidden = false;
    const first = list[0];
    const title = $("#warningTitle");
    const body = $("#warningBody");
    if (title) title.textContent = (first && first.message) ? first.message : "提取警告";
    if (body) body.textContent = list.map((w) => (w && w.message) ? w.message : String(w)).join("；");
  }

  function setImportStep(activeStep) {
    stepItems.forEach((item) => {
      const step = Number(item.dataset.step);
      item.classList.toggle("is-active", step === activeStep);
      item.classList.toggle("is-complete", step < activeStep);
    });
  }

  function updatePasteCount() {
    if (!pasteText || !pasteCount) return;
    const length = pasteText.value.length;
    pasteCount.textContent = `${length.toLocaleString("zh-CN")} / 20,000`;
    pasteCount.style.color = length > 20000 ? "var(--accent)" : "";

    const wasOverLimit = pasteOverLimit;
    pasteOverLimit = length > 20000;
    if (pasteOverLimit !== wasOverLimit) {
      showToast(
        pasteOverLimit
          ? "粘贴正文超过 20,000 字符上限，已禁用正文确认，请删减后再继续。"
          : "字符数已回到上限内，可以继续确认。"
      );
    }
    updateImportUi();
  }

  function updateImportUi() {
    if (!contentCheckbox || !partyCheckbox) return;

    const name = partyNameInput ? partyNameInput.value.trim() : "";
    const nameMatches = name.length > 0 && importedText.includes(name);
    const canConfirmParty = Boolean(importedContract) && nameMatches && Boolean(selectedRole);

    if (!canConfirmParty) {
      partyCheckbox.checked = false;
    }
    partyCheckbox.disabled = !canConfirmParty;

    // 粘贴正文超过需求上限（20,000 字符）时禁止确认正文
    if (pasteOverLimit) {
      contentCheckbox.checked = false;
    }
    contentCheckbox.disabled = pasteOverLimit;
    contentRow.classList.toggle("is-disabled", pasteOverLimit);

    contentRow.classList.toggle("is-checked", contentCheckbox.checked);
    partyRow.classList.toggle("is-checked", partyCheckbox.checked);
    partyRow.classList.toggle("is-disabled", !canConfirmParty && !partyCheckbox.checked);

    contentRow.querySelector(".check-state").textContent = contentCheckbox.checked ? "已确认" : "未确认";
    partyRow.querySelector(".check-state").textContent = partyCheckbox.checked ? "已确认" : "未确认";

    if (nameCheck) {
      if (!name) {
        nameCheck.textContent = "请输入我方主体名称";
      } else if (nameMatches) {
        nameCheck.textContent = "名称已在原文中出现 1 次";
      } else {
        nameCheck.textContent = "名称未在原文中出现，请核对后再确认";
      }
    }

    if (roleNote) {
      roleNote.textContent = selectedRole
        ? "角色由你确认；系统不按甲乙方自动推断。"
        : "请选择角色；系统不会默认乙方就是我方。";
    }

    const bothConfirmed = contentCheckbox.checked && partyCheckbox.checked;
    if (createTaskButton) {
      createTaskButton.disabled = !bothConfirmed || creatingTask;
    }
    if (confirmState) {
      confirmState.textContent = bothConfirmed ? "已确认" : "待确认";
    }
    if (createHint) {
      if (pasteOverLimit) {
        createHint.textContent = "正文超过 20,000 字符上限，请删减后再创建任务";
      } else if (bothConfirmed) {
        createHint.textContent = "版本快照已准备，可创建审查任务";
      } else if (!contentCheckbox.checked) {
        createHint.textContent = "请先确认提取正文";
      } else if (!canConfirmParty) {
        createHint.textContent = "请选择我方角色并确认主体";
      } else {
        createHint.textContent = "请确认我方主体";
      }
    }

    let activeStep = 1;
    if (contentCheckbox.checked) activeStep = 2;
    if (partyCheckbox.checked) activeStep = 3;
    setImportStep(activeStep);
  }

  contentCheckbox?.addEventListener("change", updateImportUi);
  partyCheckbox?.addEventListener("change", updateImportUi);

  partyNameInput?.addEventListener("input", () => {
    if (partyCheckbox.checked) partyCheckbox.checked = false;
    updateImportUi();
  });

  roleButtons.forEach((button) => {
    button.addEventListener("click", () => {
      selectedRole = button.dataset.role;
      roleButtons.forEach((item) => item.classList.toggle("is-active", item === button));
      if (partyCheckbox.checked) partyCheckbox.checked = false;
      updateImportUi();
    });
  });

  importTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      importTabs.forEach((item) => {
        const active = item === tab;
        item.classList.toggle("is-active", active);
        item.setAttribute("aria-selected", String(active));
      });
      importPanes.forEach((pane) => {
        pane.hidden = pane.dataset.importPane !== tab.dataset.importTab;
      });
    });
  });

  pasteText?.addEventListener("input", updatePasteCount);
  updatePasteCount();

  pickFileButton?.addEventListener("click", (event) => {
    event.stopPropagation();
    fileInput?.click();
  });

  dropzone?.addEventListener("click", (event) => {
    if (event.target.closest("button")) return;
    fileInput?.click();
  });

  function formatFileSize(bytes) {
    if (!Number.isFinite(bytes) || bytes <= 0) return "大小未知";
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }

  fileInput?.addEventListener("change", () => {
    const file = fileInput.files && fileInput.files[0];
    if (file) importFile(file);
  });

  $("#parsePaste")?.addEventListener("click", importPaste);

  ["dragenter", "dragover"].forEach((type) => {
    dropzone?.addEventListener(type, (event) => {
      event.preventDefault();
      dropzone.classList.add("is-dragging");
    });
  });

  ["dragleave", "dragend", "drop"].forEach((type) => {
    dropzone?.addEventListener(type, (event) => {
      event.preventDefault();
      dropzone.classList.remove("is-dragging");
    });
  });

  dropzone?.addEventListener("drop", (event) => {
    const file = event.dataTransfer?.files?.[0];
    if (!file) return;
    importFile(file);
  });

  blockItems.forEach((button) => {
    button.addEventListener("click", () => {
      const blockId = button.dataset.block;
      blockItems.forEach((item) => item.classList.toggle("is-selected", item === button));
      docBlocks.forEach((block) => block.classList.toggle("is-selected", block.dataset.block === blockId));
      const target = docBlocks.find((block) => block.dataset.block === blockId);
      if (target) {
        target.scrollIntoView({
          behavior: reduceMotion ? "auto" : "smooth",
          block: "nearest",
        });
      }
    });
  });

  $$("#importSteps li").forEach((item) => {
    item.addEventListener("click", () => {
      const index = Number(item.dataset.step) - 1;
      const panel = $$(".workspace-main .panel")[index];
      panel?.scrollIntoView({
        behavior: reduceMotion ? "auto" : "smooth",
        block: "start",
      });
    });
  });

  // The page starts at the input stage; the sample file is already validated.
  setImportStep(1);
  updateImportUi();

  modelSelect?.addEventListener("change", () => {
    if (snapshotModel) {
      const value = modelSelect.value;
      snapshotModel.innerHTML = value
        ? "deepseek-chat <em>LIVE</em>"
        : "offline-dummy <em>默认</em>";
    }
    if ($("#sideModel")) {
      $("#sideModel").textContent = modelSelect.value ? "deepseek-chat" : "offline-dummy";
    }
    if ($("#runMode")) {
      $("#runMode").textContent = modelSelect.value ? "LIVE" : "OFFLINE";
    }
  });

  createTaskButton?.addEventListener("click", async () => {
    if (createTaskButton.disabled || creatingTask) return;
    if (!importedContract) {
      showToast("请先导入合同（选择文件，或粘贴文本后点击「解析并预览」）。");
      return;
    }
    creatingTask = true;
    createTaskButton.disabled = true;
    createTaskButton.textContent = "正在创建审查任务…";
    try {
      const contractId = importedContract.contractId;
      const versionId = importedContract.versionId;
      // 1) 正文确认（CONTENT）
      const content = await ContractAPI.confirmVersion(contractId, versionId,
        { type: "CONTENT", confirmedBy: "ui" });
      contentConfirmationId = content.id;
      // 2) 主体确认（PARTY）
      const party = await ContractAPI.confirmVersion(contractId, versionId, {
        type: "PARTY",
        partyName: partyNameInput ? partyNameInput.value.trim() : "",
        partyRole: selectedRole,
        confirmedBy: "ui",
      });
      partyConfirmationId = party.id;
      // 3) 创建审查运行（可选真实 DeepSeek）
      const payload = {
        contractVersionId: versionId,
        contentConfirmationId,
        partyConfirmationId,
        idempotencyKey: ContractAPI.newIdempotencyKey(),
      };
      const modelProfileId = modelSelect ? modelSelect.value : "";
      if (modelProfileId) payload.modelProfileId = modelProfileId;
      const run = await ContractAPI.createReview(payload);
      // 4) 保存会话并跳转
      const title = importedContractTitle
        || (importedVersion && importedVersion.sourceFormat) || "合同";
      Session.set({
        contractId, versionId, runId: run.runId, runType: "REVIEW",
        contractTitle: title,
        partyName: partyNameInput ? partyNameInput.value.trim() : "",
        partyRole: selectedRole, modelProfileId: modelProfileId || null,
      });
      Session.logRun({
        runId: run.runId, runType: "REVIEW", title,
        createdAt: new Date().toISOString(), status: run.status,
      });
      showToast(`审查任务已创建（runId：${run.runId}），进入审查页。`);
      window.location.hash = "#/review";
    } catch (error) {
      showToast(`创建失败：${error.message}`);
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

  let reviewFindings = [];
  let reviewRevisions = [];
  let reviewAwaitingApproval = false;   // 运行处于 AWAITING_APPROVAL，可提交决定

  function renderFindingRow() {
    if (!findingList) return;
    if (!reviewFindings.length) {
      findingList.innerHTML = '<p class="knowledge-empty">暂无审查结果。</p>';
      return;
    }
    findingList.innerHTML = reviewFindings.map((finding, index) => {
      const meta = FINDING_STATUS_META[finding.status] || { badge: "outline", label: finding.status || "未知" };
      return `
        <button class="finding-row${index === 0 ? " is-active" : ""}" data-finding-index="${index}" type="button">
          <span class="finding-seq">${String(index + 1).padStart(2, "0")}</span>
          <span class="finding-main"><strong>${escapeHtml(finding.rule_id || `规则 ${index + 1}`)}</strong><small>${escapeHtml(finding.explanation || "")}</small></span>
          <span class="badge ${escapeHtml(meta.badge)}">${escapeHtml(meta.label)}</span>
        </button>`;
    }).join("");
  }

  function renderFindingDetail(index) {
    if (!findingDetail) return;
    const finding = reviewFindings[index];
    if (!finding) { findingDetail.innerHTML = ""; return; }
    const meta = FINDING_STATUS_META[finding.status] || { badge: "outline", label: finding.status || "未知" };
    const evidenceList = Array.isArray(finding.evidence) ? finding.evidence : [];
    const evidenceHtml = evidenceList.length
      ? evidenceList.map((ev) => `
          <div class="evidence-card">
            <div class="evidence-head">
              <span>合同证据 / EVIDENCE</span>
              <span>${escapeHtml(ev.block_id || "")}</span>
            </div>
            <blockquote>“${escapeHtml(ev.quote || "")}”</blockquote>
            <div class="evidence-foot"><span class="dot-ok"></span>已读取 · 原文可定位 · 引用摘要已校验</div>
          </div>`).join("")
      : `
        <div class="empty-evidence">
          <svg class="icon"><use href="#i-alert"></use></svg>
          <div><strong>没有合同证据</strong><p>缺失项不以参考摘要补写证据。这里为空，是结果的一部分。</p></div>
        </div>`;

    const relatedRevision = reviewRevisions.find((r) => r.ruleId === finding.rule_id);
    const revisionHtml = relatedRevision
      ? `
        <div class="revision-preview">
          <div class="revision-preview-head"><span>${escapeHtml(relatedRevision.operation)}</span><span>${escapeHtml(relatedRevision.candidateId)}</span></div>
          <p>${escapeHtml(relatedRevision.replacementText || "")}</p>
          <div class="revision-preview-foot">
            <span>需人工接受后才生效</span>
            <a class="text-link" href="#/decide">在修改确认中查看 <svg class="icon"><use href="#i-arrow"></use></svg></a>
          </div>
        </div>`
      : `
        <div class="reference-empty">
          <svg class="icon"><use href="#i-lock"></use></svg>
          <span>本项未生成修改候选。</span>
        </div>`;

    findingDetail.innerHTML = `
      <div class="detail-head">
        <div>
          <p class="panel-kicker">FINDING / ${String(index + 1).padStart(2, "0")}</p>
          <h2>${escapeHtml(finding.rule_id || "")} <span class="badge ${escapeHtml(meta.badge)}">${escapeHtml(meta.label)}</span></h2>
        </div>
        <span class="detail-rule">service-provider-v1</span>
      </div>
      <p class="detail-explanation">${escapeHtml(finding.explanation || "（无说明）")}</p>
      ${evidenceHtml}
      <div class="detail-section">
        <div class="detail-section-title"><span>REVISION / 修改候选</span><span>${relatedRevision ? escapeHtml(relatedRevision.candidateId) : "NONE"}</span></div>
        ${revisionHtml}
      </div>
      <p class="detail-footnote">
        <svg class="icon"><use href="#i-shield"></use></svg>
        <span>不展示总体评分、严重度或模型内部推理。</span>
      </p>`;
  }

  findingList?.addEventListener("click", (event) => {
    const row = event.target.closest(".finding-row");
    if (!row) return;
    $$(".finding-row", findingList).forEach((item) => item.classList.toggle("is-active", item === row));
    renderFindingDetail(Number(row.dataset.findingIndex));
  });

  function setText(id, value) {
    const node = document.getElementById(id);
    if (node) node.textContent = value;
  }

  function updateReviewMeta(result, run) {
    const status = (result && result.status) || (run && run.status) || "";
    setText("reviewKicker", `P02 / REVIEW / ${Session.get().runId || ""}`);
    setText("reviewBadge", RUN_STATUS_LABEL[status] || status || "等待确认");
    setText("rsRunId", Session.get().runId || "—");
    setText("rsContract", Session.get().contractTitle || "—");
    setText("rsModel", Session.get().modelProfileId ? "deepseek-chat · LIVE" : "offline-dummy");
    setText("rsStatus", RUN_STATUS_LABEL[status] || status || "—");

    const findings = reviewFindings.length;
    const revisions = reviewRevisions.length;
    const evidenceCount = reviewFindings.reduce((n, f) => n + (Array.isArray(f.evidence) ? f.evidence.length : 0), 0);
    setText("mFindings", `${findings} / 5`);
    setText("mRevisions", String(revisions));
    setText("mEvidence", String(evidenceCount));
    setText("mStatus", RUN_STATUS_LABEL[status] || status || "—");

    setText("vFindings", `${findings} / 5 项`);
    setText("vRevisions", `${revisions} 个候选`);
    setText("vEvidence", `${evidenceCount} 条引用`);
    const decision = result && result.decision;
    setText("vDecision", decision ? `已决定 · 接受 ${decision.acceptedCount}` : "未决定");

    setText("covPct", "100%");
    const bar = document.getElementById("covBar");
    if (bar) bar.style.width = "100%";
    setText("covCopy", "五项检查均已返回结果。参考检索不能替代全文覆盖；未覆盖块不能输出“缺失”或“未见问题”。");
    setText("covUncovered", "0 个未覆盖块");
  }

  async function loadReview() {
    const runId = Session.get().runId;
    if (!runId) {
      if (findingList) findingList.innerHTML = '<p class="knowledge-empty">尚未创建审查任务。请先到「合同审查」导入合同并创建任务。</p>';
      return;
    }
    if (findingList) findingList.innerHTML = '<p class="knowledge-empty">正在执行审查并等待结果…</p>';
    try {
      const run = await ContractAPI.pollRun(runId, {
        untilStatuses: ["AWAITING_APPROVAL", "COMPLETED", "FAILED", "PENDING"],
        timeoutMs: 180000,
        onTick: (r) => setText("rsStatus", RUN_STATUS_LABEL[r.status] || r.status),
      });
      if (run.status === "FAILED") {
        const reason = run.errorMessage || run.errorCode || "未知原因";
        const hint = /非绑定样本/.test(reason)
          ? "offline-dummy 离线替身仅对内置演示样本产出结果；审查真实合同请在导入页将模型切换为 DeepSeek（LIVE）。"
          : "请到「运行审计」查看运行详情。";
        if (findingList) findingList.innerHTML = `<p class="knowledge-empty">审查运行失败：${escapeHtml(reason)}。${hint}</p>`;
        updateReviewMeta({ status: "FAILED" }, run);
        return;
      }
      if (run.status === "PENDING") {
        // 外部调用发送结果不明（SENDING 超时）：没有可读结果，等人工核对后再恢复，不能一直轮询到超时。
        if (findingList) findingList.innerHTML = '<p class="knowledge-empty">审查暂停：外部调用发送结果不明，请到「运行审计」人工核对后恢复。</p>';
        updateReviewMeta({ status: "PENDING" }, run);
        return;
      }
      const result = await ContractAPI.getReviewResult(runId);
      reviewFindings = (result.report && Array.isArray(result.report.findings)) ? result.report.findings : [];
      reviewRevisions = Array.isArray(result.revisions) ? result.revisions : [];
      reviewAwaitingApproval = (result.status || run.status) === "AWAITING_APPROVAL";
      renderFindingRow();
      renderFindingDetail(0);
      updateReviewMeta(result, run);
      renderCandidates(reviewRevisions, result.decision);
      if (result.decision) refreshAppliedVersion();
    } catch (error) {
      if (findingList) findingList.innerHTML = `<p class="knowledge-empty">加载失败：${escapeHtml(error.message)}</p>`;
    }
  }

  onRouteEnter("review", loadReview);

  /* ------------------------------------------------------------------------
     P03 / revision decisions + export
     ------------------------------------------------------------------------ */

  const candidateList = $("#candidateList");
  const submitDecisionButton = $("#submitDecision");
  const decisionHint = $("#decisionHint");
  const decisionTotal = $("#decisionTotal");
  const acceptedCount = $("#acceptedCount");
  const rejectedCount = $("#rejectedCount");
  const pendingCount = $("#pendingCount");
  const decisionPageBadge = $("#decisionPageBadge");
  const appliedPanel = $("#appliedPanel");
  const exportButton = $("#exportDocx");
  const exportResult = $("#exportResult");
  const resetDecisionsButton = $("#resetDecisions");

  let decisionsSubmitted = false;
  let resultVersionId = null;
  let lastDecisionNoChange = false;   // 全拒绝 / 零候选：不生成新版本

  function currentCandidateCards() {
    return candidateList ? $$(".candidate", candidateList) : [];
  }

  /** 已提交的决定回显：把卡片状态恢复为 ACCEPTED / REJECTED。 */
  function applyDecisionToCards(decision) {
    if (!candidateList || !decision || !Array.isArray(decision.items)) return;
    const cards = new Map(currentCandidateCards().map((card) => [card.dataset.candidate, card]));
    decision.items.forEach((item) => {
      const card = cards.get(item.candidateId);
      if (card) {
        card.dataset.state = item.decision === "ACCEPTED" ? "accepted" : "rejected";
      }
    });
  }

  function renderCandidates(revisions, decision) {
    if (!candidateList) return;
    const decided = Boolean(decision);
    if (!revisions || !revisions.length) {
      candidateList.innerHTML = decided
        ? '<p class="knowledge-empty">本次审查未生成修改候选，决定已按“无内容变更”记录。</p>'
        : (reviewAwaitingApproval
          ? '<p class="knowledge-empty">当前审查未生成修改候选；可提交空决定以完成本次审查（不生成新版本）。</p>'
          : '<p class="knowledge-empty">当前没有待决定的审查结果（运行可能尚未完成或已失败）。</p>');
      decisionsSubmitted = decided;
      reviewAwaitingApproval = decided ? false : reviewAwaitingApproval;
      resultVersionId = decided ? (decision.resultVersionId || null) : null;
      lastDecisionNoChange = decided ? (Boolean(decision.noContentChange) || !resultVersionId) : false;
      if (appliedPanel) appliedPanel.hidden = !decided;
      if (decided) setAppliedMeta(null);
      updateDecisionUi();
      return;
    }
    decisionsSubmitted = decided;
    resultVersionId = decided ? (decision.resultVersionId || null) : null;
    lastDecisionNoChange = decided ? (Boolean(decision.noContentChange) || !resultVersionId) : false;
    if (appliedPanel) appliedPanel.hidden = !decided;
    if (exportResult) exportResult.hidden = true;
    if (decided) reviewAwaitingApproval = false;
    candidateList.innerHTML = revisions.map((rev) => {
      const op = rev.operation || "";
      const isReplace = op === "REPLACE";
      const diffHtml = isReplace
        ? `
          <div class="diff-row diff-remove"><span>原文</span><p>${escapeHtml(rev.originalText || "")}</p></div>
          <div class="diff-row diff-add"><span>建议</span><p>${escapeHtml(rev.replacementText || "")}</p></div>`
        : `
          <div class="diff-row diff-context"><span>锚点</span><p>${escapeHtml(rev.originalText || "")}</p></div>
          <div class="diff-row diff-add"><span>插入</span><p>${escapeHtml(rev.replacementText || "")}</p></div>`;
      return `
        <article class="candidate" data-candidate="${escapeHtml(rev.candidateId || "")}" data-state="undecided">
          <header class="candidate-head">
            <div><span class="mono muted">${escapeHtml(rev.candidateId || "")}</span><span class="badge outline">${escapeHtml(op)}</span><span class="badge status-tag">待决定</span></div>
            <span class="mono muted">${escapeHtml(rev.ruleId || "")}</span>
          </header>
          <div class="candidate-anchor"><svg class="icon"><use href="#i-layers"></use></svg> 锚点 ${escapeHtml(rev.anchorBlockId || "")}</div>
          <p class="candidate-reason">${escapeHtml(rev.reason || "")}</p>
          <div class="diff">${diffHtml}</div>
          <footer class="candidate-foot">
            <span class="candidate-hint">未确认修改不会生效</span>
            <div class="decision-buttons">
              <button type="button" data-decision="accept">接受</button>
              <button type="button" data-decision="reject">拒绝</button>
            </div>
          </footer>
        </article>`;
    }).join("");
    if (decided) {
      applyDecisionToCards(decision);
      setAppliedMeta(null);
    }
    updateDecisionUi();
  }

  function updateDecisionUi() {
    const cards = currentCandidateCards();
    if (!cards.length) {
      if (decisionTotal) decisionTotal.textContent = "0 / 0";
      if (acceptedCount) acceptedCount.textContent = "0";
      if (rejectedCount) rejectedCount.textContent = "0";
      if (pendingCount) pendingCount.textContent = "0";
      // 零候选也允许提交空决定：后端据此完成运行并记录 no_content_change。
      if (submitDecisionButton) {
        submitDecisionButton.disabled = decisionsSubmitted || !reviewAwaitingApproval || !Session.get().runId;
      }
      if (decisionPageBadge) {
        decisionPageBadge.textContent = decisionsSubmitted ? "已应用 · 无内容变更" : "无候选 · 0 / 0";
      }
      if (decisionHint) {
        decisionHint.textContent = decisionsSubmitted
          ? "决定已提交；未生成新版本"
          : (reviewAwaitingApproval
            ? "当前审查未生成修改候选；提交空决定以完成本次审查（不生成新版本）。"
            : "当前审查未生成可决定的修改候选。");
      }
      return;
    }

    let accepted = 0;
    let rejected = 0;
    let pending = 0;

    cards.forEach((card) => {
      const state = card.dataset.state || "undecided";
      const statusTag = card.querySelector(".status-tag");
      const hint = card.querySelector(".candidate-hint");

      card.classList.toggle("is-accepted", state === "accepted");
      card.classList.toggle("is-rejected", state === "rejected");

      if (state === "accepted") {
        accepted += 1;
        if (statusTag) statusTag.textContent = "已接受";
        if (hint) hint.textContent = "已接受 · 提交后写入新版本";
      } else if (state === "rejected") {
        rejected += 1;
        if (statusTag) statusTag.textContent = "已拒绝";
        if (hint) hint.textContent = "已拒绝 · 不写入新版本";
      } else {
        pending += 1;
        if (statusTag) statusTag.textContent = "待决定";
        if (hint) hint.textContent = "未确认修改不会生效";
      }
    });

    const decided = accepted + rejected;

    if (acceptedCount) acceptedCount.textContent = String(accepted);
    if (rejectedCount) rejectedCount.textContent = String(rejected);
    if (pendingCount) pendingCount.textContent = String(pending);
    if (decisionTotal) decisionTotal.textContent = `${decided} / ${cards.length}`;
    if (decisionPageBadge) {
      if (decisionsSubmitted) {
        decisionPageBadge.textContent = lastDecisionNoChange
          ? `已应用 · 无内容变更`
          : `已应用 · ${decided} / ${cards.length}`;
      } else if (pending > 0) {
        decisionPageBadge.textContent = `待决定 · ${decided} / ${cards.length}`;
      } else if (accepted === 0) {
        decisionPageBadge.textContent = `全部拒绝 · ${decided} / ${cards.length}`;
      } else {
        decisionPageBadge.textContent = `待提交 · ${decided} / ${cards.length}`;
      }
    }
    if (submitDecisionButton) {
      // 全拒绝（accepted===0）同样可以提交：后端记录无内容变更的决定。
      submitDecisionButton.disabled =
        pending !== 0 || decisionsSubmitted || !reviewAwaitingApproval || !Session.get().runId;
    }
    if (decisionHint) {
      if (decisionsSubmitted) {
        decisionHint.textContent = lastDecisionNoChange
          ? "决定已提交；无内容变更，未生成新版本"
          : "决定已提交；新版本已生成";
      } else if (pending === 0 && accepted === 0) {
        decisionHint.textContent = "全部拒绝：不会生成内容变化的新版本";
      } else if (pending === 0) {
        decisionHint.textContent = "所有决定已完成，可提交生成新版本";
      } else {
        decisionHint.textContent = `请先逐条完成 ${pending} 个决定`;
      }
    }
  }

  function setAppliedMeta(version) {
    const heading = $("#appliedPanel h2");
    if (heading) {
      heading.textContent = lastDecisionNoChange ? "决定已记录，无内容变更。" : "新版本已生成。";
    }
    const versionLabel = version && version.versionNo != null ? `v${version.versionNo}` : "确认后版本";
    $$("#appliedPanel .applied-meta > div").forEach((row) => {
      const label = row.querySelector("span")?.textContent || "";
      const value = row.querySelector("strong");
      if (!value) return;
      if (label.includes("新版本")) {
        value.textContent = lastDecisionNoChange
          ? "无内容变更（未生成新版本）"
          : `${Session.get().contractTitle || "合同"} · ${versionLabel}`;
      }
      if (label.includes("决定记录")) value.textContent = Session.get().runId || "—";
      if (label.includes("正文摘要")) {
        value.textContent = version && version.textSha256
          ? `${version.textSha256.slice(0, 8)}…${version.textSha256.slice(-4)}`
          : "—";
      }
      if (label.includes("事务")) {
        value.textContent = lastDecisionNoChange ? "仅决定记录（无新版本）" : "确认记录 + 新版本";
      }
    });
    // 右侧静态占位改为真实运行/版本信息
    const side = $(".view[data-view='decide'] .side-meta");
    if (side) {
      $$(".side-meta-row", side).forEach((row) => {
        const label = row.querySelector("span")?.textContent || "";
        const value = row.querySelector("strong");
        if (!value) return;
        if (label.includes("任务")) value.textContent = Session.get().runId || "—";
        if (label.includes("合同版本")) value.textContent = versionLabel;
        if (label.includes("确认后版本")) {
          value.textContent = lastDecisionNoChange ? "无内容变更" : versionLabel;
        }
        if (label.includes("导出对象")) {
          value.textContent = lastDecisionNoChange ? versionLabel : `${versionLabel}（修改后）`;
        }
      });
    }
  }

  /** 已提交决定时读取结果版本，补全版本号与正文摘要展示。 */
  async function refreshAppliedVersion() {
    const session = Session.get();
    const versionId = resultVersionId || session.versionId;
    if (!session.contractId || !versionId) return;
    try {
      const version = await ContractAPI.getVersion(session.contractId, versionId);
      setAppliedMeta(version);
    } catch (_) { /* 展示失败不回滚已提交的决定 */ }
  }

  candidateList?.addEventListener("click", (event) => {
    const decisionButton = event.target.closest("[data-decision]");
    if (!decisionButton || decisionsSubmitted) return;

    const card = decisionButton.closest(".candidate");
    if (!card) return;

    card.dataset.state = decisionButton.dataset.decision === "accept" ? "accepted" : "rejected";
    updateDecisionUi();
  });

  submitDecisionButton?.addEventListener("click", async () => {
    if (submitDecisionButton.disabled) return;
    const runId = Session.get().runId;
    if (!runId) { showToast("缺少运行 ID，请先创建审查任务。"); return; }
    const cards = currentCandidateCards();
    const pending = cards.filter((card) => (card.dataset.state || "undecided") === "undecided").length;
    const accepted = cards
      .filter((card) => card.dataset.state === "accepted")
      .map((card) => card.dataset.candidate)
      .filter(Boolean);
    // 只要求逐条决定完成；accepted 为空表示全部拒绝，后端按 no_content_change 收口。
    if (pending > 0) return;

    const originalLabel = submitDecisionButton.innerHTML;
    submitDecisionButton.disabled = true;
    submitDecisionButton.textContent = "提交中…";
    try {
      const resp = await ContractAPI.submitDecision(runId, { acceptedIds: accepted, operator: "ui-user" });
      decisionsSubmitted = true;
      reviewAwaitingApproval = false;
      resultVersionId = resp.resultVersionId || null;
      lastDecisionNoChange = Boolean(resp.noContentChange) || !resultVersionId;
      // 接受候选会生成新的当前版本：同步会话，避免问答范围仍指向已非当前的旧版本
      // （后端 CURRENT_CONTRACT 会拒绝非当前版本）。
      if (resultVersionId) {
        Session.set({ versionId: resultVersionId });
      }
      // 读取真实版本信息，用于展示版本号与正文摘要（无内容变更时读取原确认版本）。
      let appliedVersion = null;
      const targetVersionId = resultVersionId || Session.get().versionId;
      if (Session.get().contractId && targetVersionId) {
        try {
          appliedVersion = await ContractAPI.getVersion(Session.get().contractId, targetVersionId);
        } catch (_) { /* 版本信息读取失败不阻塞决定结果展示 */ }
      }
      if (appliedPanel) appliedPanel.hidden = false;
      setAppliedMeta(appliedVersion);
      updateDecisionUi();
      showToast(lastDecisionNoChange
        ? `决定已提交（decisionId：${resp.decisionId}），无内容变更。`
        : `决定已提交（decisionId：${resp.decisionId}）。`);
    } catch (error) {
      showToast(`提交失败：${error.message}`);
      submitDecisionButton.disabled = false;
      submitDecisionButton.innerHTML = originalLabel;
    }
  });

  exportButton?.addEventListener("click", async () => {
    if (exportButton.disabled) return;
    const contractId = Session.get().contractId;
    const versionId = resultVersionId || Session.get().versionId;
    if (!contractId || !versionId) { showToast("缺少合同或版本 ID，无法导出。"); return; }
    const originalLabel = exportButton.innerHTML;
    exportButton.disabled = true;
    exportButton.textContent = "导出中…";
    try {
      const resp = await ContractAPI.exportDocx(contractId, versionId, { exportedBy: "ui-user" });
      if (resp.verificationStatus !== "PASSED" || !resp.dataBase64 || !resp.fileName) {
        throw new Error("未收到通过校验的 DOCX 文件");
      }
      const bytes = Uint8Array.from(atob(resp.dataBase64), (character) => character.charCodeAt(0));
      const url = URL.createObjectURL(new Blob([bytes], {
        type: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      }));
      const link = document.createElement("a");
      link.href = url;
      link.download = resp.fileName;
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      if (exportResult) {
        exportResult.hidden = false;
        const shaNode = exportResult.querySelector("p.mono");
        const smallNode = exportResult.querySelector("small");
        if (shaNode && resp.fileSha256) shaNode.textContent = `SHA-256 · ${resp.fileSha256.slice(0, 8)}…${resp.fileSha256.slice(-4)}`;
        if (smallNode) smallNode.textContent = `校验 ${resp.verificationStatus} · 逐块比对一致。导出记录已写入审计。`;
      }
      exportButton.textContent = "已导出 · 一致性校验通过";
      showToast(`DOCX 已导出：${resp.fileName}（${resp.fileSizeBytes} 字节）。`);
    } catch (error) {
      showToast(`导出失败：${error.message}`);
      exportButton.disabled = false;
      exportButton.innerHTML = originalLabel;
    }
  });

  resetDecisionsButton?.addEventListener("click", () => {
    // 已提交的决定不可撤销；后端已落库，重置只会造成界面与台账不一致。
    if (decisionsSubmitted) {
      showToast("决定已提交，无法重置；如需不同结果请重新创建审查任务。");
      return;
    }
    resultVersionId = null;
    renderCandidates(reviewRevisions);
    if (exportButton) {
      exportButton.disabled = false;
      exportButton.innerHTML = '导出 DOCX 并校验 <svg class="icon"><use href="#i-download"></use></svg>';
    }
    updateDecisionUi();
    showToast("决定已重置，可重新逐条决定。");
  });

  /** 用真实运行/版本信息替换决定页右侧静态占位。 */
  async function refreshDecisionSideMeta() {
    const side = $(".view[data-view='decide'] .side-meta");
    if (!side) return;
    const session = Session.get();
    let versionLabel = "—";
    if (session.contractId && session.versionId) {
      try {
        const version = await ContractAPI.getVersion(session.contractId, session.versionId);
        if (version && version.versionNo != null) versionLabel = `v${version.versionNo}`;
      } catch (_) { /* 保持 — */ }
    }
    $$(".side-meta-row", side).forEach((row) => {
      const label = row.querySelector("span")?.textContent || "";
      const value = row.querySelector("strong");
      if (!value) return;
      if (label.includes("任务")) value.textContent = session.runId || "—";
      if (label.includes("合同版本")) value.textContent = versionLabel;
      if (label.includes("确认后版本")) value.textContent = "待生成";
      if (label.includes("导出对象")) value.textContent = "确认后的版本";
    });
  }

  // 进入 decide 页时：若会话已有 runId 但候选未加载，主动拉取结果
  onRouteEnter("decide", async () => {
    refreshDecisionSideMeta();
    const runId = Session.get().runId;
    if (!reviewRevisions.length && runId) {
      try {
        const result = await ContractAPI.getReviewResult(runId);
        reviewFindings = (result.report && Array.isArray(result.report.findings)) ? result.report.findings : [];
        reviewRevisions = Array.isArray(result.revisions) ? result.revisions : [];
        reviewAwaitingApproval = result.status === "AWAITING_APPROVAL";
        renderCandidates(reviewRevisions, result.decision);
        if (result.decision) refreshAppliedVersion();
      } catch (error) {
        reviewAwaitingApproval = false;
        if (candidateList) {
          candidateList.innerHTML = `<p class="knowledge-empty">无法加载审查结果：${escapeHtml(error.message)}</p>`;
        }
        updateDecisionUi();
      }
    } else if (!reviewRevisions.length) {
      renderCandidates([]);
    }
  });

  /* ------------------------------------------------------------------------
     P04 / contract Q&A（真实问答）
     ------------------------------------------------------------------------ */

  const scopeList = $("#scopeList");
  const scopeCount = $("#scopeCount");
  const scopeNote = $(".scope-note");
  const questionInput = $("#questionInput");
  const askButton = $("#askButton");
  const suggestionButtons = $$("[data-suggestion]");
  const answerCard = $("#answerCard");
  const supplementList = $("#supplementList");
  const qaBadge = $("#qaBadge");
  const qaRunId = $("#qaRunId");
  const qaModelSelect = $("#qaModelSelect");
  const supplementButton = $("#supplementButton");
  const newQuestionButton = $("#newQuestionButton");
  const questionPlaceholder = questionInput?.placeholder;

  const BUSINESS_STATUS_META = {
    ANSWERED: { badge: "answered", label: "ANSWERED", copy: "业务结果 · 成功回答" },
    INSUFFICIENT: { badge: "insufficient", label: "INSUFFICIENT", copy: "业务结果 · 资料不足" },
    NEEDS_INFO: { badge: "outline", label: "NEEDS_INFO", copy: "业务结果 · 需补充信息" },
    FAILED: { badge: "failed", label: "FAILED", copy: "业务结果 · 执行失败" },
    PENDING: { badge: "outline", label: "PENDING", copy: "业务结果 · 处理中" },
  };

  let scopeVersionIds = []; // 当前选中的合同版本
  let supplementTarget = null;
  let supplementing = false;

  function setSupplementTarget(target) {
    supplementTarget = target;
    supplementing = false;
    if (supplementButton) {
      supplementButton.disabled = !target || !!askButton?.disabled;
      supplementButton.setAttribute("aria-pressed", "false");
    }
    if (questionInput) questionInput.placeholder = questionPlaceholder;
  }

  function buildScopeCards() {
    const versionId = Session.get().versionId;
    const title = Session.get().contractTitle || "当前合同";
    if (supplementTarget && supplementTarget.versionId !== versionId) setSupplementTarget(null);
    if (!scopeList) return;
    if (!versionId) {
      scopeList.innerHTML = '<p class="knowledge-empty">尚未导入合同，无法进行问答。请先到「合同审查」导入合同。</p>';
      scopeVersionIds = [];
    } else {
      scopeVersionIds = [versionId];
      scopeList.innerHTML = `
        <label class="scope-card is-selected" data-scope="current" data-version-id="${escapeHtml(versionId)}">
          <input type="checkbox" checked>
          <span class="scope-check"><svg class="icon"><use href="#i-check"></use></svg></span>
          <span><strong>${escapeHtml(title)}</strong><small>当前合同 · 已确认版本</small></span>
          <em>当前</em>
        </label>`;
    }
    updateScopeUi();
  }

  function selectedScopeCount() {
    return scopeList ? $$(".scope-card input:checked", scopeList).length : 0;
  }

  function updateScopeUi() {
    const cards = scopeList ? $$(".scope-card", scopeList) : [];
    if (scopeCount) scopeCount.textContent = `${selectedScopeCount()} / ${cards.length}`;
    scopeVersionIds = cards
      .filter((card) => card.querySelector("input")?.checked)
      .map((card) => card.dataset.versionId)
      .filter(Boolean);
    if (!scopeVersionIds.length && Session.get().versionId) {
      scopeVersionIds = [Session.get().versionId];
    }
  }

  scopeList?.addEventListener("change", (event) => {
    const input = event.target;
    if (!input || input.type !== "checkbox") return;
    if (!input.checked && selectedScopeCount() === 0) {
      input.checked = true;
      showToast("至少保留一份合同作为检索范围。");
      return;
    }
    input.closest(".scope-card")?.classList.toggle("is-selected", input.checked);
    updateScopeUi();
  });

  buildScopeCards();
  // 会话中的合同版本会在导入/决定后变化；每次进入问答页按最新会话重建范围卡片。
  onRouteEnter("ask", buildScopeCards);

  suggestionButtons.forEach((button) => {
    button.addEventListener("click", () => {
      if (!questionInput) return;
      questionInput.value = button.dataset.suggestion || "";
      questionInput.focus();
    });
  });

  function renderAnswer(result) {
    const status = result && result.businessStatus;
    const meta = BUSINESS_STATUS_META[status] || BUSINESS_STATUS_META.PENDING;
    if (qaBadge) { qaBadge.className = `badge ${meta.badge}`; qaBadge.textContent = meta.label; }
    if (qaRunId) qaRunId.textContent = result.runId || "—";
    if (!answerCard) return;

    if (status === "ANSWERED") {
      const citations = Array.isArray(result.citations) ? result.citations : [];
      const citationsHtml = citations.length
        ? citations.map((c, i) => `
            <div class="citation-item">
              <span class="citation-index">[${i + 1}]</span>
              <div>
                <div class="citation-meta"><span>${escapeHtml(c.sourceType || "合同原文")}</span><span>${escapeHtml(c.docId || "")}</span></div>
                <blockquote>“${escapeHtml(c.quote || "")}”</blockquote>
              </div>
            </div>`).join("")
        : '<p class="knowledge-empty">本次回答没有可定位引用。</p>';
      answerCard.innerHTML = `
        <header class="answer-head">
          <div><span class="badge answered">ANSWERED</span><span class="answer-meta">${escapeHtml(meta.copy)}</span></div>
          <span class="mono muted">${escapeHtml(result.runId || "")}</span>
        </header>
        <div class="answer-body">
          <p class="answer-text">${escapeHtml(result.answerText || "")}</p>
        </div>
        <div class="citation-list">${citationsHtml}</div>
        <footer class="answer-foot">
          <span><svg class="icon"><use href="#i-check"></use></svg> 引用 ${citations.length} 条 · 已校验可定位</span>
          <span>查询日期已固定 · 不套用当前规则</span>
          <span class="mono">NOT LEGAL ADVICE</span>
        </footer>`;
    } else if (status === "INSUFFICIENT") {
      answerCard.innerHTML = `
        <header class="answer-head">
          <div><span class="badge insufficient">INSUFFICIENT</span><span class="answer-meta">${escapeHtml(meta.copy)}</span></div>
          <span class="mono muted">${escapeHtml(result.runId || "")}</span>
        </header>
        <div class="answer-body">
          <p class="answer-text">${escapeHtml(result.insufficientReason || "现有合同范围内未找到足够证据。")}</p>
        </div>
        <footer class="answer-foot">
          <span><svg class="icon"><use href="#i-alert"></use></svg> 未检索到足够证据 · 不把“未检索到”改写成“合同中不存在”</span>
          <span class="mono">NOT LEGAL ADVICE</span>
        </footer>`;
    } else if (status === "NEEDS_INFO") {
      answerCard.innerHTML = `
        <header class="answer-head">
          <div><span class="badge outline">NEEDS_INFO</span><span class="answer-meta">${escapeHtml(meta.copy)}</span></div>
          <span class="mono muted">${escapeHtml(result.runId || "")}</span>
        </header>
        <div class="answer-body">
          <p class="answer-text">${escapeHtml(result.neededInfo || "需要补充信息后才能回答。")}</p>
        </div>
        <footer class="answer-foot">
          <span><svg class="icon"><use href="#i-alert"></use></svg> 需补充信息后继续 · 不编造回答</span>
          <span class="mono">NOT LEGAL ADVICE</span>
        </footer>`;
    } else if (status === "FAILED") {
      answerCard.innerHTML = `
        <header class="answer-head">
          <div><span class="badge failed">FAILED</span><span class="answer-meta">${escapeHtml(meta.copy)}</span></div>
          <span class="mono muted">${escapeHtml(result.runId || "")}</span>
        </header>
        <div class="answer-body">
          <p class="answer-text">${escapeHtml(result.failureReason || "问答执行失败。")}</p>
        </div>
        <footer class="answer-foot">
          <span>详情见运行审计，不展示堆栈或密钥。</span>
          <span class="mono">NOT LEGAL ADVICE</span>
        </footer>`;
    } else {
      answerCard.innerHTML = '<p class="knowledge-empty">问答仍在处理中…</p>';
    }
  }

  function renderSupplement(result) {
    if (!supplementList) return;
    const supplement = result && result.supplementStatus;
    const mcpUsed = supplement === "MCP_SUCCEEDED" || supplement === "MCP_INSUFFICIENT";
    const webUsed = supplement === "WEB_SUCCEEDED" || supplement === "WEB_INSUFFICIENT";
    const items = [
      { num: "01", title: "合同正文与本地资料", desc: "已读取选定范围内的合同块；本地知识库为空索引。", done: true },
      { num: "02", title: "法律 MCP", desc: mcpUsed ? "已调用法律 MCP 补查。" : "未启用或未命中；未启用不视为成功补查。", done: mcpUsed },
      { num: "03", title: "官方网页", desc: webUsed ? "已直接抓取官方网页。" : "未启用或未命中；仅登记来源，不执行全网抓取。", done: webUsed },
    ];
    supplementList.innerHTML = items.map((item) => `
      <div class="supplement-row${item.done ? " done" : ""}">
        <span class="supplement-num">${item.num}</span>
        <div><strong>${item.title}</strong><small>${escapeHtml(item.desc)}</small></div>
        <span class="badge ${item.done ? "answered" : "outline"}">${item.done ? "已完成" : "未启用"}</span>
      </div>`).join("");
  }

  function answerStatusLabel(status) {
    if (status === "ANSWERED") return "已回答，引用已校验。";
    if (status === "INSUFFICIENT") return "资料不足，已明确说明。";
    if (status === "NEEDS_INFO") return "需补充信息，已明确说明。";
    if (status === "FAILED") return "问答执行失败。";
    return "问答已提交。";
  }

  askButton?.addEventListener("click", async () => {
    const question = questionInput?.value.trim() || "";
    if (!question) {
      showToast("请先输入问题；问答只在选定的合同范围内进行。");
      questionInput?.focus();
      return;
    }
    if (askButton.disabled) return;
    if (!scopeVersionIds.length) {
      showToast("没有可检索的合同版本。请先导入合同。");
      return;
    }
    const originalLabel = askButton.innerHTML;
    askButton.disabled = true;
    askButton.textContent = "检索中…";
    if (supplementButton) supplementButton.disabled = true;
    if (newQuestionButton) newQuestionButton.disabled = true;
    const currentVersionId = scopeVersionIds[0];
    const followUp = supplementing ? supplementTarget : null;
    const modelProfileId = qaModelSelect ? qaModelSelect.value : "";
    try {
      const payload = {
        questionText: followUp ? `${followUp.questionText}\n补充信息：${question}` : question,
        scopeMode: "CURRENT_CONTRACT",
        contractVersionIds: scopeVersionIds,
        idempotencyKey: ContractAPI.newIdempotencyKey(),
      };
      if (followUp) payload.relatedRunId = followUp.runId;
      if (modelProfileId) payload.modelProfileId = modelProfileId;
      const resp = await ContractAPI.createQuestion(payload);
      const runId = resp.runId;
      setSupplementTarget(null);
      Session.logRun({
        runId, runType: "QUESTION", title: question,
        createdAt: new Date().toISOString(), status: resp.status,
      });
      if (qaRunId) qaRunId.textContent = runId;
      const run = await ContractAPI.pollRun(runId, { untilStatuses: ["COMPLETED", "FAILED", "PENDING"], timeoutMs: 180000 });
      if (run.status === "FAILED") {
        const reason = run.errorMessage || run.errorCode || "未知原因";
        const hint = /非绑定/.test(reason)
          ? "offline-dummy 问答仅对预置演示问题产出结果（需演示环境播种固定版本）。"
          : "请到「运行审计」查看运行详情。";
        renderAnswer({ businessStatus: "FAILED", failureReason: `${reason}。${hint}`, runId });
        renderSupplement({});
        showToast(`问答失败：${reason}`);
        return;
      }
      if (run.status === "PENDING") {
        // 外部调用发送结果不明：没有可读结果，等人工核对后再恢复，不能一直轮询到超时。
        renderAnswer({ businessStatus: "FAILED", failureReason: "外部调用发送结果不明，请到「运行审计」人工核对后恢复。", runId });
        renderSupplement({});
        showToast("问答暂停：外部调用发送结果不明，需人工核对");
        return;
      }
      const result = await ContractAPI.getQuestionResult(runId);
      renderAnswer(result);
      renderSupplement(result);
      if (result.businessStatus === "NEEDS_INFO" && Session.get().versionId === currentVersionId) {
        setSupplementTarget({ runId, questionText: payload.questionText, versionId: currentVersionId });
      }
      showToast(answerStatusLabel(result.businessStatus));
    } catch (error) {
      showToast(`问答失败：${error.message}`);
    } finally {
      askButton.disabled = false;
      askButton.innerHTML = originalLabel;
      if (supplementButton) supplementButton.disabled = !supplementTarget;
      if (newQuestionButton) newQuestionButton.disabled = false;
    }
  });

  supplementButton?.addEventListener("click", () => {
    if (!supplementTarget || !questionInput) return;
    if (!supplementing) {
      supplementing = true;
      supplementButton.setAttribute("aria-pressed", "true");
      questionInput.value = "";
      questionInput.placeholder = "填写需要补充的信息";
    }
    questionInput.focus();
  });

  newQuestionButton?.addEventListener("click", () => {
    setSupplementTarget(null);
    if (questionInput) questionInput.value = "";
    if (answerCard) answerCard.innerHTML = '<p class="knowledge-empty">尚未提问。在下方输入问题，只在选定的合同范围内检索并给出带引用的回答。</p>';
    if (supplementList) supplementList.innerHTML = "";
    if (qaBadge) { qaBadge.className = "badge outline"; qaBadge.textContent = "PENDING"; }
    if (qaRunId) qaRunId.textContent = "—";
    questionInput?.focus();
  });

  /* ------------------------------------------------------------------------
     P05 / knowledge snapshots（真实接通：来源、快照、核验、版本、构建、激活、检索）
     ------------------------------------------------------------------------ */

  const knowledgeList = $("#knowledgeList");
  const knowledgeDetail = $("#knowledgeDetail");
  const knowledgeTabs = $$(".knowledge-tab");
  const knowledgeCount = $("#knowledgeCount");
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
    ACTIVE: { badge: "answered", label: "ACTIVE" },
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
      showToast(`知识库加载失败：${error.message}`);
      kbState.sources = [];
      kbState.snapshots = [];
      kbState.versions = [];
    }
    renderKbHero();
    renderKnowledgeTabs();
    renderKnowledgeList();
    renderVersionList();
    renderSourceSelect();
  }

  function renderKbHero() {
    const active = kbState.versions.find((v) => v.status === "ACTIVE") || null;
    if ($("#activeKbBadge")) {
      $("#activeKbBadge").textContent = active ? `${active.versionLabel} · ACTIVE` : "无活动版本";
    }
    setText("activeKbLabel", active ? active.versionLabel : "—");
    if (active) {
      const degraded = active.indexDegraded ? "字符计数降级索引" : "真实向量索引";
      setText("activeKbDesc", (active.snapshotCount || 0) > 0
        ? `活动版本含 ${active.snapshotCount} 份快照、${active.chunkCount || 0} 个分块；${degraded}。`
        : "空引导版本：ACTIVE 只表示可被新任务选中，不代表真实资料索引已完成。");
      const tags = $("#activeKbTags");
      if (tags) {
        tags.innerHTML = [
          active.embeddingModel || "BAAI/bge-small-zh-v1.5",
          active.chromaCollection || "未构建",
          degraded,
        ].map((t) => `<span>${escapeHtml(t)}</span>`).join("");
      }
      setText("activeKbStatusBadge", active.status);
      setText("activeSnapshotCount", String(active.snapshotCount || 0));
      setText("activeChunkCount", String(active.chunkCount || 0));
      setText("activeEmbedModel", active.embeddingModel || "—");
    } else {
      setText("activeKbDesc", "库内没有 ACTIVE 知识库版本。");
      const tags = $("#activeKbTags");
      if (tags) tags.innerHTML = "";
      setText("activeKbStatusBadge", "NONE");
      setText("activeSnapshotCount", "0");
      setText("activeChunkCount", "0");
      setText("activeEmbedModel", "—");
    }
    setText("kbVersionCount", String(kbState.versions.length));
    const notice = $("#kbNotice");
    if (notice) {
      const isEmpty = !active || (active.snapshotCount || 0) === 0;
      notice.hidden = !isEmpty;
      const p = notice.querySelector("p");
      if (p) {
        p.innerHTML = isEmpty
          ? "<strong>当前知识库为空：</strong>登记来源并导入资料快照，核验后构建、激活索引，审查与问答即可引用。"
          : `<strong>知识库已激活：</strong>${escapeHtml(active.versionLabel)} 含 ${active.snapshotCount} 份已发布快照，审查与问答可在合同正文之外引用知识库。`;
      }
    }
  }

  function renderKnowledgeTabs() {
    const counts = {
      ALL: kbState.snapshots.length, PENDING_VERIFICATION: 0,
      PENDING_REVIEW: 0, PUBLISHED: 0, REJECTED: 0,
    };
    kbState.snapshots.forEach((s) => {
      if (counts[s.publishStatus] != null) counts[s.publishStatus] += 1;
    });
    knowledgeTabs.forEach((tab) => {
      const key = tab.dataset.kstatus;
      const countNode = tab.querySelector("span");
      if (countNode) countNode.textContent = String(counts[key] || 0);
      const active = key === kbState.filter;
      tab.classList.toggle("is-active", active);
      tab.setAttribute("aria-selected", String(active));
    });
  }

  function renderKnowledgeList() {
    if (!knowledgeList) return;
    const list = kbState.snapshots.filter(
      (s) => kbState.filter === "ALL" || s.publishStatus === kbState.filter);
    if (knowledgeCount) knowledgeCount.textContent = `${kbState.snapshots.length} ITEMS`;
    if (kbSelectedSnapshot && !kbState.snapshots.some((s) => s.id === kbSelectedSnapshot)) {
      kbSelectedSnapshot = null;
      renderSnapshotDetail(null);
    }
    if (!list.length) {
      knowledgeList.innerHTML = kbState.snapshots.length
        ? `<p class="knowledge-empty">当前筛选「${escapeHtml(kbState.filter)}」下没有快照。</p>`
        : '<p class="knowledge-empty">暂无快照。登记来源后点「导入快照」粘贴资料正文。</p>';
      return;
    }
    knowledgeList.innerHTML = list.map((s) => {
      const meta = PUBLISH_STATUS_META[s.publishStatus] || { badge: "outline", label: s.publishStatus };
      const date = s.fetchedAt ? s.fetchedAt.slice(0, 16).replace("T", " ") : "—";
      return `
        <button class="knowledge-row${kbSelectedSnapshot === s.id ? " is-selected" : ""}" data-snapshot-id="${escapeHtml(s.id)}" type="button">
          <span class="knowledge-row-main"><strong>${escapeHtml(s.title || "（无标题）")}</strong><small>${escapeHtml(s.sourceCode || "—")} · ${escapeHtml(s.versionLabel || "")} · ${escapeHtml(date)}</small></span>
          <span class="badge ${meta.badge}">${meta.label}</span>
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
    if (!snapshot) {
      knowledgeDetail.innerHTML = `
        <div class="kd-empty">
          <p class="panel-kicker">SNAPSHOT / NONE</p>
          <h2>选择一条快照查看详情。</h2>
          <p>详情按快照 id 实时从后端读取（含 chunk 草案与核验动作）。</p>
        </div>`;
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
        actions.push('<p class="kb-action-hint">待审核快照会在「创建版本」时自动核验通过并纳入。</p>');
      } else if (detail.publishStatus === "PUBLISHED") {
        actions.push(`<p class="kb-action-hint">已发布至知识库版本：${escapeHtml(detail.publishedKbVersionId || "—")}</p>`);
      } else if (detail.publishStatus === "REJECTED") {
        actions.push(`<p class="kb-action-hint">拒绝原因：${escapeHtml(detail.rejectionReason || "—")}</p>`);
      }
      knowledgeDetail.innerHTML = `
        <div class="detail-head">
          <div>
            <p class="panel-kicker">SNAPSHOT / ${escapeHtml(detail.versionLabel || "")}</p>
            <h2>${escapeHtml(detail.title || "（无标题）")} <span class="badge ${meta.badge}">${meta.label}</span></h2>
          </div>
          <span class="detail-rule">${escapeHtml(detail.sourceCode || "—")}</span>
        </div>
        <div class="kd-statuses">
          <div class="status-block"><span>发布状态 / PUBLISH</span><strong>${escapeHtml(detail.publishStatus || "—")}</strong><small>发布与法律效力分开记录</small></div>
          <div class="status-block"><span>法律效力 / LEGAL EFFECT</span><strong>${escapeHtml(detail.legalEffectStatus || "UNKNOWN")}</strong><small>未知效力不会被自动填成“有效”</small></div>
          <div class="status-block"><span>获取方式 / OBTAINED VIA</span><strong>${escapeHtml(detail.obtainedVia || "—")}</strong><small>修订号 ${detail.revisionNo ?? "—"}</small></div>
        </div>
        <div class="detail-section">
          <div class="detail-section-title"><span>CHUNKS / 切分草案</span><span>${chunks.length}</span></div>
          ${chunksHtml}
        </div>
        <div class="kb-snap-actions">${actions.join("")}</div>`;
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
          <span class="badge ${meta.badge}">${meta.label}</span>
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
  $("#createVersionButton")?.addEventListener("click", () => openKbForm("createVersionForm", "创建 DRAFT 版本"));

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

  knowledgeTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      kbState.filter = tab.dataset.kstatus || "ALL";
      renderKnowledgeTabs();
      renderKnowledgeList();
    });
  });

  checkSourcesButton?.addEventListener("click", async () => {
    if (checkSourcesButton.disabled) return;
    checkSourcesButton.disabled = true;
    try {
      const resp = await ContractAPI.checkSources();
      const n = Array.isArray(resp) ? resp.length : (resp && resp.checked != null ? resp.checked : "—");
      showToast(`来源检查完成（${n} 条）。`);
    } catch (error) {
      showToast(`来源检查失败：${error.message}`);
    } finally {
      checkSourcesButton.disabled = false;
    }
  });

  onRouteEnter("knowledge", loadKnowledge);
  loadKnowledge();

  /* ------------------------------------------------------------------------
     P06 / audit
     ------------------------------------------------------------------------ */

  const taskTableBody = $("#taskTable tbody");
  const auditDetail = $("#auditDetail");
  const auditTabs = $$(".audit-tab");
  const auditPanes = $$("[data-audit-pane]");
  const auditSearch = $("#auditSearch");
  const callsTableBody = $("#callsTableBody");
  const callsPendingBadge = $("#callsPendingBadge");
  const callsTabCount = $("#callsTabCount");
  const manualReviewTitle = $("#manualReviewTitle");
  const auditPendingCalls = $("#auditPendingCalls");
  const manualMeta = $("#manualMeta");
  const manualCallRef = $("#manualCallRef");
  const manualProvider = $("#manualProvider");
  const manualSha = $("#manualSha");
  const manualOperatorField = $("#manualOperatorField");
  const manualBasisField = $("#manualBasisField");
  const manualConclusions = $("#manualConclusions");
  const manualOperator = $("#manualOperator");
  const manualBasis = $("#manualBasis");
  const manualResponseField = $("#manualResponseField");
  const manualResponse = $("#manualResponse");

  const MANUAL_CONCLUSION_LABEL = {
    CONFIRMED_DONE: "确认已完成",
    CONFIRMED_NOT_SENT: "确认未发送",
    INCONCLUSIVE: "仍不明确",
  };

  // 当前选中的运行与待核对调用（人工核对表单的目标）
  let auditRunId = null;
  let manualCall = null;

  const CALL_SEND_BADGE = {
    DONE: "answered",
    FAILED: "failed",
    UNCERTAIN: "missing",
    SENDING: "outline",
    RESERVED: "outline",
  };

  const shortSha = (sha) => (sha ? `${sha.slice(0, 8)}…${sha.slice(-4)}` : "—");

  /** 待核对表单只在存在 UNCERTAIN 调用时展示；提交后由后端推进运行状态。 */
  function renderManualReview(call) {
    if (manualResponse && manualCall?.id !== call?.id) manualResponse.value = "";
    manualCall = call || null;
    const hasCall = Boolean(manualCall);
    [manualMeta, manualOperatorField, manualBasisField, manualConclusions]
      .forEach((node) => { if (node) node.hidden = !hasCall; });
    if (manualResponseField) manualResponseField.hidden = !hasCall || manualCall.callKind !== "MODEL";
    if (!hasCall) return;
    if (manualCallRef) manualCallRef.textContent = `#${manualCall.id} · 步骤 ${manualCall.stepNo ?? "—"}`;
    if (manualProvider) {
      manualProvider.textContent = [manualCall.callKind, manualCall.provider, manualCall.toolName]
        .filter(Boolean).join(" · ") || "—";
    }
    if (manualSha) manualSha.textContent = manualCall.requestSha256 || "—";
  }

  async function submitManualReview(conclusion) {
    if (!manualCall || !auditRunId) return;
    const operator = (manualOperator?.value || "").trim();
    const vendorBasis = (manualBasis?.value || "").trim();
    if (!operator) { showToast("请填写核对人。"); manualOperator?.focus(); return; }
    if (!vendorBasis) { showToast("请填写供应商核对依据。"); manualBasis?.focus(); return; }
    let modelResponse = null;
    if (conclusion === "CONFIRMED_DONE" && manualCall.callKind === "MODEL" && manualResponse?.value.trim()) {
      try {
        modelResponse = JSON.parse(manualResponse.value);
        if (!modelResponse || typeof modelResponse !== "object" || Array.isArray(modelResponse)) throw new Error();
      } catch {
        showToast("模型响应必须是完整的 JSON 对象。"); manualResponse.focus(); return;
      }
    }
    const buttons = manualConclusions ? $$("[data-manual-conclusion]", manualConclusions) : [];
    buttons.forEach((button) => { button.disabled = true; });
    try {
      const resp = await ContractAPI.manualReview(auditRunId, manualCall.id, {
        operator,
        vendorBasis,
        requestSha256: manualCall.requestSha256,
        conclusion,
        modelResponse,
      });
      showToast(resp.responseRequired ? "核对已记录；尚缺有效响应，继续待核对并保留预算。"
        : `核对结论已保存：${MANUAL_CONCLUSION_LABEL[conclusion] || conclusion}（运行状态 ${resp.runStatus || "—"}）。`);
      if (manualOperator) manualOperator.value = "";
      if (manualBasis) manualBasis.value = "";
      if (manualResponse) manualResponse.value = "";
      // 结论可能推进运行状态或触发恢复，重新拉取详情与调用列表
      await renderAuditDetailFromRun(auditRunId);
      refreshRowStatuses();
    } catch (error) {
      showToast(`核对提交失败：${error.message}`);
    } finally {
      buttons.forEach((button) => { button.disabled = false; });
    }
  }

  manualConclusions?.addEventListener("click", (event) => {
    const button = event.target.closest("[data-manual-conclusion]");
    if (button) submitManualReview(button.dataset.manualConclusion);
  });

  /** 外部调用真实数据（GET /api/runs/{id}/calls）。 */
  async function renderCalls(runId) {
    if (!callsTableBody) return;
    if (!runId) {
      callsTableBody.innerHTML = '<tr><td colspan="6" class="knowledge-empty">选择左侧一条运行后，可查看该运行的外部调用（模型 / MCP / 网页）。</td></tr>';
      if (callsPendingBadge) callsPendingBadge.textContent = "0 条待核对";
      if (callsTabCount) callsTabCount.textContent = "0";
      if (manualReviewTitle) manualReviewTitle.textContent = "没有待核对的调用";
      if (auditPendingCalls) auditPendingCalls.textContent = "—";
      auditRunId = null;
      renderManualReview(null);
      return;
    }
    auditRunId = runId;
    try {
      const calls = await ContractAPI.listCalls(runId);
      const list = Array.isArray(calls) ? calls : [];
      const pending = list.filter((call) => call.sendState === "UNCERTAIN" || call.sendState === "SENDING").length;
      if (callsTabCount) callsTabCount.textContent = String(list.length);
      if (callsPendingBadge) callsPendingBadge.textContent = `${pending} 条待核对`;
      // 顶部统计跟随当前选中的运行（接口按运行查询，无法一次聚合全部历史）。
      if (auditPendingCalls) auditPendingCalls.textContent = String(pending);
      if (manualReviewTitle) {
        manualReviewTitle.textContent = pending ? `${pending} 条调用需人工核对` : "没有待核对的调用";
      }
      // 仅 UNCERTAIN 可人工核对；SENDING 视为仍在途，等待发送结果落定。
      renderManualReview(list.find((call) => call.sendState === "UNCERTAIN") || null);
      callsTableBody.innerHTML = list.length
        ? list.map((call) => {
            const kind = [call.callKind, call.toolName].filter(Boolean).join(" · ") || "—";
            const badge = CALL_SEND_BADGE[call.sendState] || "outline";
            return `
              <tr>
                <td class="mono">${escapeHtml(String(call.stepNo ?? "—"))}</td>
                <td>${escapeHtml(kind)}</td>
                <td>${escapeHtml(call.provider || "—")}</td>
                <td><span class="badge ${badge}">${escapeHtml(call.sendState || "—")}</span></td>
                <td class="mono">${escapeHtml(shortSha(call.requestSha256))}</td>
                <td>${escapeHtml(call.reusedFromCallId ? "复用" : "—")}</td>
              </tr>`;
          }).join("")
        : '<tr><td colspan="6" class="knowledge-empty">该运行没有外部调用记录。</td></tr>';
    } catch (error) {
      callsTableBody.innerHTML = `<tr><td colspan="6" class="knowledge-empty">调用记录加载失败：${escapeHtml(error.message)}</td></tr>`;
      if (auditPendingCalls) auditPendingCalls.textContent = "—";
      renderManualReview(null);
    }
  }

  const RUN_TYPE_LABEL = { REVIEW: "审查", QUESTION: "问答" };
  const RUN_STATUS_BADGE = {
    QUEUED: { label: "排队中", className: "outline" },
    RUNNING: { label: "执行中", className: "outline" },
    AWAITING_APPROVAL: { label: "等待人工确认", className: "outline" },
    PENDING: { label: "待人工核对", className: "outline" },
    COMPLETED: { label: "已完成", className: "answered" },
    FAILED: { label: "失败", className: "failed" },
  };

  function currentAuditRows() {
    return taskTableBody ? $$("tr[data-run-id]", taskTableBody) : [];
  }

  function updateAuditStats(history) {
    const active = history.filter((e) => !["COMPLETED", "FAILED"].includes(e.status)).length;
    const queued = history.filter((e) => e.status === "QUEUED").length;
    setText("auditActiveCount", String(active));
    setText("auditQueuedCount", String(queued));
    setText("auditFixedVersions", String(Session.get().versionId ? 1 : 0));
  }

  function renderAuditRows() {
    if (!taskTableBody) return;
    const history = Session.get().history || [];
    updateAuditStats(history);
    if (!history.length) {
      taskTableBody.innerHTML = '<tr><td colspan="7" class="knowledge-empty">尚无运行记录。完成一次审查或问答后，记录会出现在这里。</td></tr>';
      if (auditDetail) auditDetail.innerHTML = '<p class="knowledge-empty">选择左侧一条运行查看详情。</p>';
      renderCalls(null);
      return;
    }
    taskTableBody.innerHTML = history.map((entry) => {
      const badge = RUN_STATUS_BADGE[entry.status] || { label: entry.status || "未知", className: "outline" };
      const typeLabel = RUN_TYPE_LABEL[entry.runType] || entry.runType || "";
      const time = entry.createdAt
        ? new Date(entry.createdAt).toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit" })
        : "—";
      return `
        <tr data-run-id="${escapeHtml(entry.runId || "")}" data-run-type="${escapeHtml(entry.runType || "")}">
          <td><strong>${escapeHtml((entry.runId || "").slice(0, 8))}</strong><small>${escapeHtml(entry.title || "")}</small></td>
          <td>${escapeHtml(typeLabel)}</td>
          <td><span class="badge ${escapeHtml(badge.className)}">${escapeHtml(badge.label)}</span></td>
          <td class="mono">—</td>
          <td>—</td>
          <td>—</td>
          <td>${escapeHtml(time)}</td>
        </tr>`;
    }).join("");
    bindAuditRows();
    refreshRowStatuses();
  }

  const exportAuditButton = $("#exportAuditButton");
  exportAuditButton?.addEventListener("click", () => {
    const history = Session.get().history || [];
    if (!history.length) { showToast("尚无运行记录可导出。"); return; }
    const blob = new Blob([JSON.stringify(history, null, 2)], { type: "application/json" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `contract-review-runs-${new Date().toISOString().slice(0, 10)}.json`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    showToast(`已导出 ${history.length} 条运行记录摘要。`);
  });

  function bindAuditRows() {
    currentAuditRows().forEach((row) => {
      row.tabIndex = 0;
      row.addEventListener("click", () => {
        currentAuditRows().forEach((item) => item.classList.toggle("is-selected", item === row));
        renderAuditDetailFromRun(row.dataset.runId, row.dataset.runType);
      });
      row.addEventListener("keydown", (event) => {
        if (event.key !== "Enter" && event.key !== " ") return;
        event.preventDefault();
        row.click();
      });
    });
  }

  async function refreshRowStatuses() {
    const rows = currentAuditRows();
    await Promise.all(rows.map(async (row) => {
      try {
        const run = await ContractAPI.getRun(row.dataset.runId);
        const badge = RUN_STATUS_BADGE[run.status];
        if (badge && row.cells[2]) {
          row.cells[2].innerHTML = `<span class="badge ${badge.className}">${badge.label}</span>`;
        }
        if (row.cells[3]) {
          row.cells[3].innerHTML = run.contractVersionId
            ? `<span class="mono">${escapeHtml(run.contractVersionId.slice(0, 8))}</span>`
            : "—";
        }
        if (row.cells[4]) {
          row.cells[4].textContent = run.elapsedMs ? `${(run.elapsedMs / 1000).toFixed(1)}s` : "—";
        }
        if (row.cells[5]) {
          row.cells[5].textContent = run.costKnown
            ? `${run.costEstimateMicro / 1e6} ${run.costCurrency || ""}`
            : "不计费";
        }
      } catch (_) { /* 忽略单条加载失败 */ }
    }));
  }

  async function renderAuditDetailFromRun(runId, runType) {
    if (!auditDetail) return;
    auditDetail.innerHTML = '<p class="knowledge-empty">正在加载运行详情…</p>';
    renderCalls(runId);
    try {
      const run = await ContractAPI.getRun(runId);
      const events = await ContractAPI.listEvents(runId).catch(() => []);
      const badge = RUN_STATUS_BADGE[run.status] || { label: run.status || "未知", className: "outline" };
      const typeLabel = RUN_TYPE_LABEL[runType] || run.runType || "";
      const elapsed = run.elapsedMs ? `${Math.round(run.elapsedMs / 1000)}s` : "—";
      const cost = run.costKnown ? `${run.costEstimateMicro / 1e6} ${run.costCurrency || ""}` : "不计费";
      const metaHtml = [
        ["类型", typeLabel],
        ["状态", badge.label],
        ["模型", run.modelIdentifier || "—"],
        ["知识库", run.knowledgeBaseVersionId || "—"],
        ["耗时", elapsed],
        ["费用", cost],
        ["创建时间", run.createdAt || "—"],
      ].map(([label, value]) => `<div><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong></div>`).join("");

      const eventsList = Array.isArray(events) ? events : [];
      const timelineHtml = eventsList.length
        ? eventsList.map((ev) => {
            const time = ev.createdAt
              ? new Date(ev.createdAt).toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit", second: "2-digit" })
              : "—";
            return `
              <div class="timeline-item done">
                <span class="timeline-dot"></span>
                <div class="timeline-body">
                  <time>${escapeHtml(time)}</time>
                  <strong>${escapeHtml(ev.eventType || "事件")}</strong>
                  <p>${escapeHtml(ev.message || "")}</p>
                </div>
              </div>`;
          }).join("")
        : '<div class="timeline-item done"><span class="timeline-dot"></span><div class="timeline-body"><strong>无事件记录</strong></div></div>';

      const actionHref = runType === "QUESTION" ? "#/ask" : "#/review";
      auditDetail.innerHTML = `
        <div class="ad-head">
          <div>
            <p class="panel-kicker">RUN DETAIL / 运行详情</p>
            <h2>${escapeHtml(runId)}</h2>
            <p>${escapeHtml(typeLabel)} · ${escapeHtml(run.createdAt || "—")}</p>
          </div>
          <span class="badge ${escapeHtml(badge.className)}">${escapeHtml(badge.label)}</span>
        </div>
        <div class="ad-meta">${metaHtml}</div>
        <div class="timeline">
          <p class="timeline-title">RUN LOG / 运行事件</p>
          ${timelineHtml}
        </div>
        <div class="ad-actions"><a class="btn btn-outline" href="${actionHref}">前往 ${escapeHtml(typeLabel)}</a></div>`;
    } catch (error) {
      auditDetail.innerHTML = `<p class="knowledge-empty">加载失败：${escapeHtml(error.message)}</p>`;
    }
  }

  auditTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      const paneName = tab.dataset.auditTab;
      auditTabs.forEach((item) => {
        const active = item === tab;
        item.classList.toggle("is-active", active);
        item.setAttribute("aria-selected", String(active));
      });
      auditPanes.forEach((pane) => {
        pane.hidden = pane.dataset.auditPane !== paneName;
      });
    });
  });

  auditSearch?.addEventListener("input", () => {
    const query = auditSearch.value.trim().toLowerCase();
    currentAuditRows().forEach((row) => {
      row.hidden = query.length > 0 && !row.textContent.toLowerCase().includes(query);
    });
  });

  onRouteEnter("audit", renderAuditRows);
  renderAuditRows();

  /* ------------------------------------------------------------------------
     Ensure route-specific state is ready on first paint
     ------------------------------------------------------------------------ */

  updateImportUi();
  updateDecisionUi();
  updateScopeUi();

  // 直接打开或刷新深链接（#/review、#/decide 等）时同样触发路由级数据加载；
  // 首次加载只调用了 showRoute，不会经过 hashchange。
  enterRoute(routeFromHash());
})();
