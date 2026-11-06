/* ==========================================================================
   智审合同 · EVIDENCE EDITION
   Prototype interactions only. All contracts, knowledge records and runs on
   screen are demonstration data; no backend is connected.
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

  function handleRouteChange() {
    showRoute(routeFromHash());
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

  let selectedRole = null;
  let creatingTask = false;
  let pasteOverLimit = false;

  const sampleSourceText = [
    "甲方：示例科技有限公司",
    "乙方：示例承接方",
    "第一条　服务范围",
    "乙方应完成需求分析、系统设计与演示部署，并在交付前提交一份操作说明。",
    "第二条　交付与验收",
    "乙方应于 2026 年 12 月 15 日前交付。甲方应在收到交付物后 10 个工作日内完成验收。",
    "第三条　付款",
    "合同总价为人民币 120,000 元，验收后支付。",
    "第四条　知识产权与责任",
    "本项目成果归甲方所有。乙方对间接损失承担全部赔偿责任。",
  ].join("\n");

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
    const nameMatches = name.length > 0 && sampleSourceText.includes(name);
    const canConfirmParty = nameMatches && Boolean(selectedRole);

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

  function announceSelectedFile(file) {
    if (!file || !fileName || !fileMeta) return;
    const extension = (file.name.split(".").pop() || "FILE").toUpperCase();
    fileName.textContent = file.name;
    fileMeta.textContent = `${extension} · ${formatFileSize(file.size)} · 演示`;
    showToast("演示原型：只展示文件名与大小，不会真正上传文件。");
  }

  fileInput?.addEventListener("change", () => {
    const file = fileInput.files && fileInput.files[0];
    if (file) announceSelectedFile(file);
  });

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
    try {
      if (fileInput) {
        const transfer = new DataTransfer();
        transfer.items.add(file);
        fileInput.files = transfer.files;
      }
    } catch (error) {
      // File assignment is not supported in every browser; the visual demo still works.
    }
    announceSelectedFile(file);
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

  createTaskButton?.addEventListener("click", () => {
    if (createTaskButton.disabled || creatingTask) return;
    creatingTask = true;
    createTaskButton.disabled = true;
    createTaskButton.textContent = "正在创建审查任务…";
    showToast("演示原型：正在创建任务 R-015（模拟），不会写入数据库。");

    window.setTimeout(() => {
      window.location.hash = "#/review";
      window.setTimeout(() => {
        creatingTask = false;
        createTaskButton.innerHTML = createTaskLabel;
        updateImportUi();
        showToast("演示原型：已打开示例报告；当前页面不代表真实模型输出。");
      }, 450);
    }, 650);
  });

  /* ------------------------------------------------------------------------
     P02 / findings
     ------------------------------------------------------------------------ */

  const findingData = {
    PAYMENT: {
      seq: "01",
      title: "付款条件",
      status: "RISK",
      badge: "risk",
      label: "风险",
      rule: "RULE-PAYMENT / service-provider-v1",
      explanation:
        "合同将付款绑在“验收后”，但没有约定验收不通过时如何整改、何时再次付款，也没有约定甲方逾期验收的后果。风险不来自某一个词，而来自付款触发条件与验收机制之间缺少闭环。",
      evidence: {
        ref: "B-004 · 段落 04 · 块 1",
        quote: "合同总价为人民币 120,000 元，验收后支付。",
      },
      references: [
        {
          title: "规则说明 · 付款条件",
          body: "检查付款触发事件、期限与验收结果是否形成闭环；本项要求至少一条合同证据。",
        },
      ],
      revision: {
        id: "C-01",
        op: "REPLACE",
        text: "合同总价为人民币 120,000 元，验收合格后 10 个工作日内支付；验收未通过的，按第二条整改后重新验收。",
      },
      checks: ["合同证据可定位", "锚点原文摘要匹配", "修改候选未引入新金额"],
    },
    DELIVERY: {
      seq: "02",
      title: "交付范围",
      status: "NO_ISSUE",
      badge: "noissue",
      label: "未见问题",
      rule: "RULE-DELIVERY / service-provider-v1",
      explanation:
        "第一条列明需求分析、系统设计与演示部署，交付物可以识别；合同也给出了明确的交付日期。该检查项能够在合同正文中找到直接依据。",
      evidence: {
        ref: "B-002 · 段落 02 · 块 1",
        quote: "乙方应完成需求分析、系统设计与演示部署，并在交付前提交一份操作说明。",
      },
      references: [
        {
          title: "规则说明 · 交付范围",
          body: "检查服务范围、交付物和完成时间是否可识别；未见问题同样必须附合同证据。",
        },
      ],
      revision: null,
      checks: ["合同证据可定位", "全文覆盖 24 / 24", "未生成无依据的修改"],
    },
    ACCEPTANCE: {
      seq: "03",
      title: "验收机制",
      status: "UNCERTAIN",
      badge: "uncertain",
      label: "不确定",
      rule: "RULE-ACCEPTANCE / service-provider-v1",
      explanation:
        "合同约定了 10 个工作日的验收期限，但没有给出验收标准或可执行的验收清单。期限明确不等于标准明确，因此保留“不确定”，不擅自补写。",
      evidence: {
        ref: "B-003 · 段落 03 · 块 1",
        quote: "甲方应在收到交付物后 10 个工作日内完成验收。",
      },
      references: [
        {
          title: "规则说明 · 验收机制",
          body: "检查验收期限、验收标准和反馈后果；原文不足以支持明确结论时，保留“不确定”。",
        },
      ],
      revision: {
        id: "C-02",
        op: "INSERT_AFTER",
        text: "验收标准以双方确认的《验收清单》为准。甲方逾期未反馈的，视为验收通过。【待确认：反馈期限】",
      },
      checks: ["合同证据可定位", "不确定状态未改写为结论", "新增事实保留待确认占位"],
    },
    IP: {
      seq: "04",
      title: "知识产权",
      status: "MISSING",
      badge: "missing",
      label: "缺失",
      rule: "RULE-IP / service-provider-v1",
      explanation:
        "合同只写“本项目成果归甲方所有”，没有区分乙方既有技术、第三方材料和为本项目新形成的成果。没有合同证据支持更具体的结论，因此标记为缺失，不展示伪造证据。",
      evidence: null,
      references: [
        {
          title: "规则说明 · 知识产权",
          body: "缺失项不生成合同证据；参考依据不能替代原文。当前知识库为空索引，未引入外部法规。",
        },
      ],
      revision: {
        id: "C-03",
        op: "INSERT_AFTER",
        text: "乙方既有技术及第三方材料不因本项目成果归属而转移；乙方授予甲方为使用交付成果所需的许可。【待确认：许可范围】",
      },
      checks: ["缺失项无合同证据", "全文覆盖 24 / 24", "新增事实保留待确认占位"],
    },
    LIABILITY: {
      seq: "05",
      title: "责任限制",
      status: "RISK",
      badge: "risk",
      label: "风险",
      rule: "RULE-LIABILITY / service-provider-v1",
      explanation:
        "合同要求乙方对间接损失承担全部赔偿责任，没有责任上限，也没有故意或重大过失的例外。该表述把不可预估的间接损失全部放在乙方一侧。",
      evidence: {
        ref: "B-005 · 段落 05 · 块 1",
        quote: "乙方对间接损失承担全部赔偿责任。",
      },
      references: [
        {
          title: "规则说明 · 责任限制",
          body: "检查责任范围、责任上限和例外情形；本项要求合同证据，不输出总体严重度。",
        },
      ],
      revision: {
        id: "C-04",
        op: "REPLACE",
        text: "乙方仅对直接损失承担赔偿责任，累计以合同总价为上限；因故意或重大过失造成的损失不受此限。",
      },
      checks: ["合同证据可定位", "锚点原文摘要匹配", "未展示模型内部推理"],
    },
  };

  const findingList = $("#findingList");
  const findingDetail = $("#findingDetail");

  function renderFinding(findingId) {
    const finding = findingData[findingId];
    if (!finding || !findingDetail) return;

    const evidenceHtml = finding.evidence
      ? `
        <div class="evidence-card">
          <div class="evidence-head">
            <span>合同证据 / EVIDENCE</span>
            <span>${escapeHtml(finding.evidence.ref)}</span>
          </div>
          <blockquote>“${escapeHtml(finding.evidence.quote)}”</blockquote>
          <div class="evidence-foot"><span class="dot-ok"></span>已读取 · 原文可定位 · 引用摘要已校验</div>
        </div>`
      : `
        <div class="empty-evidence">
          <svg class="icon"><use href="#i-alert"></use></svg>
          <div>
            <strong>没有合同证据</strong>
            <p>缺失项不以参考摘要补写证据。这里为空，是结果的一部分。</p>
          </div>
        </div>`;

    const referencesHtml = finding.references
      .map(
        (reference, index) => `
          <div class="reference-item">
            <span class="reference-index">${String(index + 1).padStart(2, "0")}</span>
            <div><strong>${escapeHtml(reference.title)}</strong><p>${escapeHtml(reference.body)}</p></div>
          </div>`
      )
      .join("");

    const revisionHtml = finding.revision
      ? `
        <div class="revision-preview">
          <div class="revision-preview-head"><span>${escapeHtml(finding.revision.op)}</span><span>${escapeHtml(finding.revision.id)}</span></div>
          <p>${escapeHtml(finding.revision.text)}</p>
          <div class="revision-preview-foot">
            <span>需人工接受后才生效</span>
            <a class="text-link" href="#/decide">在修改确认中查看 <svg class="icon"><use href="#i-arrow"></use></svg></a>
          </div>
        </div>`
      : `
        <div class="reference-empty">
          <svg class="icon"><use href="#i-lock"></use></svg>
          <span>本项未生成修改候选。未见问题不强行生成修改。</span>
        </div>`;

    findingDetail.innerHTML = `
      <div class="detail-head">
        <div>
          <p class="panel-kicker">FINDING / ${escapeHtml(finding.seq)}</p>
          <h2>${escapeHtml(finding.title)} <span class="badge ${escapeHtml(finding.badge)}">${escapeHtml(finding.label)}</span></h2>
        </div>
        <span class="detail-rule">${escapeHtml(finding.rule)}</span>
      </div>
      <p class="detail-explanation">${escapeHtml(finding.explanation)}</p>
      ${evidenceHtml}
      <div class="detail-section">
        <div class="detail-section-title"><span>REFERENCE / 参考依据</span><span>${finding.references.length} 条</span></div>
        <div class="reference-list">${referencesHtml}</div>
      </div>
      <div class="detail-section">
        <div class="detail-section-title"><span>REVISION / 修改候选</span><span>${escapeHtml(finding.revision ? finding.revision.id : "NONE")}</span></div>
        ${revisionHtml}
      </div>
      <p class="detail-footnote">
        <svg class="icon"><use href="#i-shield"></use></svg>
        <span>校验：${escapeHtml(finding.checks.join(" · "))}。不展示总体评分、严重度或模型内部推理。</span>
      </p>`;
  }

  findingList?.addEventListener("click", (event) => {
    const row = event.target.closest(".finding-row");
    if (!row) return;
    $$(".finding-row", findingList).forEach((item) => {
      item.classList.toggle("is-active", item === row);
    });
    renderFinding(row.dataset.finding);
  });

  renderFinding("PAYMENT");

  /* ------------------------------------------------------------------------
     P03 / revision decisions + export
     ------------------------------------------------------------------------ */

  const candidateList = $("#candidateList");
  const candidateCards = $$(".candidate");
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

  function updateDecisionUi() {
    if (!candidateCards.length) return;

    let accepted = 0;
    let rejected = 0;
    let pending = 0;

    candidateCards.forEach((card) => {
      const state = card.dataset.state;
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
    if (decisionTotal) decisionTotal.textContent = `${decided} / ${candidateCards.length}`;
    if (decisionPageBadge) {
      if (decisionsSubmitted) {
        decisionPageBadge.textContent = `已应用 · ${decided} / ${candidateCards.length}`;
      } else if (pending > 0) {
        decisionPageBadge.textContent = `待决定 · ${decided} / ${candidateCards.length}`;
      } else if (accepted === 0) {
        decisionPageBadge.textContent = `全部拒绝 · ${decided} / ${candidateCards.length}`;
      } else {
        decisionPageBadge.textContent = `待提交 · ${decided} / ${candidateCards.length}`;
      }
    }
    if (submitDecisionButton) {
      submitDecisionButton.disabled = pending !== 0 || decisionsSubmitted || accepted === 0;
    }
    if (decisionHint) {
      if (decisionsSubmitted) {
        decisionHint.textContent = "决定已提交；新版本已生成";
      } else if (pending === 0 && accepted === 0) {
        decisionHint.textContent = "全部拒绝：不会生成内容变化的新版本";
      } else if (pending === 0) {
        decisionHint.textContent = "所有决定已完成，可提交生成新版本";
      } else {
        decisionHint.textContent = `请先逐条完成 ${pending} 个决定`;
      }
    }
  }

  candidateList?.addEventListener("click", (event) => {
    const decisionButton = event.target.closest("[data-decision]");
    if (!decisionButton || decisionsSubmitted) return;

    const card = decisionButton.closest(".candidate");
    if (!card) return;

    card.dataset.state = decisionButton.dataset.decision === "accept" ? "accepted" : "rejected";
    updateDecisionUi();
  });

  submitDecisionButton?.addEventListener("click", () => {
    if (submitDecisionButton.disabled) return;
    const pending = candidateCards.filter((card) => card.dataset.state === "undecided").length;
    const accepted = candidateCards.filter((card) => card.dataset.state === "accepted").length;
    if (pending > 0 || accepted === 0) return;

    decisionsSubmitted = true;
    candidateCards.forEach((card) => {
      $$("[data-decision]", card).forEach((button) => {
        button.disabled = true;
      });
    });

    if (appliedPanel) appliedPanel.hidden = false;
    updateDecisionUi();

    const metaRows = $$('[data-view="decide"] .side-meta-row');
    metaRows.forEach((row) => {
      const label = row.querySelector("span")?.textContent || "";
      const value = row.querySelector("strong");
      if (!value) return;
      if (label.includes("确认后版本")) value.textContent = "v3";
      if (label.includes("导出对象")) value.textContent = "确认后的 v3";
    });

    showToast("演示原型：已模拟生成新版本 v3；不会写入数据库或产生真实文件。");
    window.setTimeout(() => {
      appliedPanel?.scrollIntoView({
        behavior: reduceMotion ? "auto" : "smooth",
        block: "center",
      });
    }, 80);
  });

  exportButton?.addEventListener("click", () => {
    if (exportButton.disabled) return;
    exportButton.disabled = true;
    exportButton.textContent = "已导出 · 一致性校验通过";
    if (exportResult) exportResult.hidden = false;
    showToast("演示原型：DOCX 导出与回读校验仅展示界面状态，不会生成真实文件。");
  });

  resetDecisionsButton?.addEventListener("click", () => {
    decisionsSubmitted = false;
    candidateCards.forEach((card) => {
      card.dataset.state = "undecided";
      $$("[data-decision]", card).forEach((button) => {
        button.disabled = false;
      });
    });
    if (appliedPanel) appliedPanel.hidden = true;
    if (exportResult) exportResult.hidden = true;
    if (exportButton) {
      exportButton.disabled = false;
      exportButton.innerHTML = '导出 DOCX 并校验 <svg class="icon"><use href="#i-download"></use></svg>';
    }

    const metaRows = $$('[data-view="decide"] .side-meta-row');
    metaRows.forEach((row) => {
      const label = row.querySelector("span")?.textContent || "";
      const value = row.querySelector("strong");
      if (!value) return;
      if (label.includes("确认后版本")) value.textContent = "待生成";
      if (label.includes("导出对象")) value.textContent = "确认后的版本";
    });

    updateDecisionUi();
    showToast("演示状态已重置，可以重新逐条决定。");
  });

  updateDecisionUi();

  /* ------------------------------------------------------------------------
     P04 / contract Q&A scope
     ------------------------------------------------------------------------ */

  const scopeCards = $$(".scope-card");
  const scopeCount = $("#scopeCount");
  const scopeNote = $(".scope-note");
  const questionInput = $("#questionInput");
  const askButton = $("#askButton");
  const suggestionButtons = $$("[data-suggestion]");
  const initialScopeIds = new Set(["current", "history-1"]);
  const baseScopeNoteHtml = scopeNote ? scopeNote.innerHTML : "";
  let scopeChanged = false;

  function selectedScopeCount() {
    return $$(".scope-card input:checked").length;
  }

  function updateScopeUi() {
    // 总数取实际卡片数，避免与界面展示的历史合同数量脱节
    if (scopeCount) scopeCount.textContent = `${selectedScopeCount()} / ${scopeCards.length}`;

    scopeChanged = scopeCards.some((card) => {
      const input = card.querySelector("input");
      return Boolean(input?.checked) !== initialScopeIds.has(card.dataset.scope);
    });

    if (scopeNote) {
      scopeNote.classList.toggle("is-warning", scopeChanged);
      scopeNote.innerHTML = scopeChanged
        ? '<svg class="icon"><use href="#i-alert"></use></svg> 检索范围已变更。当前示例回答仍对应初始范围；重新提问后才会按新范围检索。'
        : baseScopeNoteHtml;
    }
  }

  scopeCards.forEach((card) => {
    const input = card.querySelector("input");
    if (!input) return;
    input.addEventListener("change", () => {
      if (!input.checked && selectedScopeCount() === 0) {
        input.checked = true;
        showToast("至少保留一份合同作为检索范围。");
        return;
      }
      card.classList.toggle("is-selected", input.checked);
      updateScopeUi();
    });
    card.classList.toggle("is-selected", input.checked);
  });

  updateScopeUi();

  suggestionButtons.forEach((button) => {
    button.addEventListener("click", () => {
      if (!questionInput) return;
      questionInput.value = button.dataset.suggestion || "";
      questionInput.focus();
    });
  });

  askButton?.addEventListener("click", () => {
    const question = questionInput?.value.trim() || "";
    if (!question) {
      showToast("请先输入问题；问答只在选定的合同范围内进行。");
      questionInput?.focus();
      return;
    }
    if (askButton.disabled) return;

    askButton.disabled = true;
    askButton.textContent = "检索中…";
    window.setTimeout(() => {
      askButton.disabled = false;
      askButton.innerHTML = '提问 <svg class="icon"><use href="#i-arrow"></use></svg>';
      showToast(
        scopeChanged
          ? "演示原型：范围已变更，但未连接问答接口；当前回答仍对应初始范围，需重新检索才会更新。"
          : "演示原型：未连接问答接口；当前回答是固定示例，未生成新的法律结论。"
      );
    }, 700);
  });

  /* ------------------------------------------------------------------------
     P05 / knowledge snapshots
     ------------------------------------------------------------------------ */

  const knowledgeData = [
    {
      id: "K-2026-014",
      title: "合同履行示范条例（演示数据）",
      sourceType: "LOCAL_FILE",
      sourceTypeLabel: "本地文件",
      source: "演示来源 · 本地文件",
      version: "2026-01 修订",
      status: "PENDING_REVIEW",
      effect: "UNKNOWN",
      received: "2026-11-02 14:20",
      digest: "a91f4c…7d02",
      publisher: "演示出版机构",
      effective: "未提供",
      inActiveKb: false,
      issues: ["来源机关待补充", "法律效力来源未填写"],
      content: [
        "【演示数据】第一条 当事人应当按照约定全面履行义务，并保留履行过程中的书面记录。",
        "【演示数据】第二条 履行过程中形成的书面记录，可以作为核对合同履行情况的依据。",
      ],
      timeline: ["11-02 14:20 接收快照", "11-02 14:26 内容摘要校验", "11-02 15:10 提交待审核"],
    },
    {
      id: "K-2026-013",
      title: "技术服务合同示范条款（演示数据）",
      sourceType: "STAFF_UPLOAD",
      sourceTypeLabel: "工作人员上传",
      source: "演示来源 · 工作人员上传",
      version: "未提供版本",
      status: "PENDING_VERIFICATION",
      effect: "UNKNOWN",
      received: "2026-11-02 11:08",
      digest: "3ef70b…c418",
      publisher: "未填写",
      effective: "未提供",
      inActiveKb: false,
      issues: ["扫描件来源页缺失", "需人工比对发布机关"],
      content: [
        "【演示数据】本资料用于展示技术服务合同的示范条款结构，不代表真实发布的法规或示范文本。",
        "【演示数据】示例条款包括服务范围、交付、验收、付款与知识产权边界。",
      ],
      timeline: ["11-02 11:08 工作人员上传", "11-02 11:12 转入待核验", "尚未提交审核"],
    },
    {
      id: "K-2026-012",
      title: "电子签名应用说明（演示数据）",
      sourceType: "OFFICIAL_WEB",
      sourceTypeLabel: "官方网页 · 来源未启用抓取",
      source: "演示来源 · 官方网页（未启用）",
      version: "未提供版本",
      status: "PENDING_VERIFICATION",
      effect: "UNKNOWN",
      received: "2026-11-01 17:34",
      digest: "77ba20…1e9f",
      publisher: "未核验",
      effective: "未提供",
      inActiveKb: false,
      issues: ["官方网页抓取未启用", "页面日期与效力来源均未核验"],
      content: [
        "【演示数据】本记录用于展示外部网页资料在核验队列中的状态，不代表真实网页内容已经入库。",
        "【演示数据】在来源、发布时间和效力状态完成核验之前，资料不得被问答引用。",
      ],
      timeline: ["11-01 17:34 登记来源链接", "11-01 17:35 抓取未启用", "11-01 17:40 转入待核验"],
    },
    {
      id: "K-2026-009",
      title: "采购合同审查要点（演示数据）",
      sourceType: "LOCAL_DIGEST",
      sourceTypeLabel: "本地整理",
      source: "演示来源 · 本地整理",
      version: "2026-03 整理",
      status: "PUBLISHED",
      effect: "UNKNOWN",
      received: "2026-10-28 15:16",
      digest: "5c04de…8b71",
      publisher: "演示整理人",
      effective: "未提供",
      inActiveKb: false,
      issues: ["法律效力状态仍为 UNKNOWN", "未纳入当前活动知识库版本"],
      content: [
        "【演示数据】本资料为内部整理的界面演示内容，不是真实法规，也不构成法律意见。",
        "【演示数据】审查要点示例：核对采购标的、交付条件、验收标准、付款安排和责任限制。",
      ],
      timeline: ["10-28 15:16 快照接收", "10-28 15:40 人工核验", "10-28 16:05 发布", "未纳入活动索引"],
    },
    {
      id: "K-2026-007",
      title: "责任限制条款摘录（演示数据）",
      sourceType: "UNVERIFIED",
      sourceTypeLabel: "来源不可核验",
      source: "演示来源 · 无法核验",
      version: "未提供版本",
      status: "REJECTED",
      effect: "UNKNOWN",
      received: "2026-10-26 10:02",
      digest: "d182a7…44c0",
      publisher: "未提供",
      effective: "未提供",
      inActiveKb: false,
      issues: ["来源不可核验", "内容缺少完整上下文", "拒绝记录保留，不进入索引"],
      content: [
        "【演示数据】该记录模拟一条无法核验来源的摘录，用于展示拒绝状态。",
        "【演示数据】拒绝不会删除原始快照；资料不会进入发布队列或索引。",
      ],
      timeline: ["10-26 10:02 快照接收", "10-26 10:18 来源核验失败", "10-26 10:30 拒绝"],
    },
  ];

  const knowledgeStatusMeta = {
    PENDING_VERIFICATION: { label: "待核验", className: "outline" },
    PENDING_REVIEW: { label: "待审核", className: "outline" },
    PUBLISHED: { label: "已发布", className: "answered" },
    REJECTED: { label: "已拒绝", className: "failed" },
  };

  const knowledgeList = $("#knowledgeList");
  const knowledgeDetail = $("#knowledgeDetail");
  const knowledgeTabs = $$(".knowledge-tab");
  const knowledgeCount = $("#knowledgeCount");

  let activeKnowledgeStatus = "ALL";
  let activeKnowledgeId = knowledgeData[0]?.id;

  function statusMeta(status) {
    return knowledgeStatusMeta[status] || { label: status, className: "outline" };
  }

  function filteredKnowledge() {
    if (activeKnowledgeStatus === "ALL") return knowledgeData;
    return knowledgeData.filter((item) => item.status === activeKnowledgeStatus);
  }

  function updateKnowledgeTabCounts() {
    knowledgeTabs.forEach((tab) => {
      const status = tab.dataset.kstatus;
      const count = status === "ALL" ? knowledgeData.length : knowledgeData.filter((item) => item.status === status).length;
      const countNode = tab.querySelector("span");
      if (countNode) countNode.textContent = String(count);
    });
  }

  function renderKnowledgeList() {
    if (!knowledgeList) return;
    const items = filteredKnowledge();

    if (!items.length) {
      knowledgeList.innerHTML = '<p class="knowledge-empty">这个状态下没有资料。</p>';
      return;
    }

    knowledgeList.innerHTML = items
      .map((item) => {
        const meta = statusMeta(item.status);
        return `
          <button class="knowledge-item${item.id === activeKnowledgeId ? " is-active" : ""}" data-kid="${escapeHtml(item.id)}" type="button">
            <h3>${escapeHtml(item.title)}</h3>
            <span class="badge ${escapeHtml(meta.className)}">${escapeHtml(meta.label)}</span>
            <div class="ki-meta">
              <span>${escapeHtml(item.id)}</span>
              <span>${escapeHtml(item.sourceTypeLabel)}</span>
              <span>效力 ${escapeHtml(item.effect)}</span>
            </div>
          </button>`;
      })
      .join("");
  }

  function publishStatusCopy(item) {
    if (item.status === "PUBLISHED") {
      return item.inActiveKb
        ? "已发布 · 已纳入当前活动版本"
        : "已发布 · 未纳入当前活动版本";
    }
    if (item.status === "REJECTED") return "已拒绝 · 不进入索引";
    if (item.status === "PENDING_REVIEW") return "待审核 · 尚未发布";
    return "待核验 · 尚未进入发布审核";
  }

  function renderKnowledgeDetail(item) {
    if (!knowledgeDetail || !item) return;
    const meta = statusMeta(item.status);

    const issuesHtml = item.issues?.length
      ? `<div class="kd-issues"><strong>待处理问题</strong><ul>${item.issues.map((issue) => `<li>${escapeHtml(issue)}</li>`).join("")}</ul></div>`
      : "";

    const timelineHtml = item.timeline?.length
      ? `<div class="kd-timeline">${item.timeline.map((event) => `<span><i></i>${escapeHtml(event)}</span>`).join("")}</div>`
      : "";

    let actionHtml = "";
    let note = "";

    if (item.status === "PENDING_VERIFICATION") {
      actionHtml = `
        <button class="btn btn-dark" type="button" data-toast="演示原型：核验流程未接入，状态保持不变">提交人工核验</button>
        <button class="btn btn-outline" type="button" data-toast="演示原型：退回修改未接入">退回修改</button>`;
      note = "来源核验完成前不得发布";
    } else if (item.status === "PENDING_REVIEW") {
      actionHtml = `
        <button class="btn btn-dark" type="button" data-toast="演示原型：发布接口未接入，状态保持不变">发布资料</button>
        <button class="btn btn-outline" type="button" data-toast="演示原型：拒绝流程未接入">拒绝</button>`;
      note = "发布前需完成来源与效力核验";
    } else if (item.status === "PUBLISHED") {
      actionHtml = `
        <button class="btn btn-outline" type="button" data-toast="演示原型：发布记录查看未接入">查看发布记录</button>
        <button class="btn btn-outline" type="button" data-toast="演示原型：索引构建未接入；当前活动版本保持不变">构建并验证索引</button>`;
      note = "已发布，但未纳入当前活动版本";
    } else if (item.status === "REJECTED") {
      actionHtml = `
        <button class="btn btn-outline" type="button" data-toast="演示原型：修正版本流程未接入">创建修正版本</button>`;
      note = "拒绝记录保留，不自动删除";
    }

    knowledgeDetail.innerHTML = `
      <div class="kd-head">
        <div>
          <p class="panel-kicker">SNAPSHOT / ${escapeHtml(item.id)}</p>
          <h2>${escapeHtml(item.title)}</h2>
          <p class="kd-source"><span>${escapeHtml(item.sourceTypeLabel)}</span>${escapeHtml(item.source)}</p>
        </div>
        <span class="badge ${escapeHtml(meta.className)}">${escapeHtml(meta.label)}</span>
      </div>
      <div class="kd-statuses">
        <div class="status-block">
          <span>发布状态 / PUBLISH</span>
          <strong>${escapeHtml(meta.label)}</strong>
          <small>${escapeHtml(publishStatusCopy(item))}。发布状态与法律效力分开记录。</small>
        </div>
        <div class="status-block">
          <span>法律效力 / LEGAL EFFECT</span>
          <strong>UNKNOWN · 效力未知</strong>
          <small>未知效力不会被自动填成“有效”；页面不作推断。</small>
        </div>
      </div>
      <div class="kd-meta">
        <div><span>版本</span><strong>${escapeHtml(item.version)}</strong></div>
        <div><span>收到时间</span><strong>${escapeHtml(item.received)}</strong></div>
        <div><span>发布机关</span><strong>${escapeHtml(item.publisher)}</strong></div>
        <div><span>生效日期</span><strong>${escapeHtml(item.effective)}</strong></div>
        <div><span>内容摘要</span><strong class="mono">${escapeHtml(item.digest)}</strong></div>
        <div><span>来源类型</span><strong class="mono">${escapeHtml(item.sourceType)}</strong></div>
      </div>
      <div class="kd-content">${item.content.map((paragraph) => `<p>${escapeHtml(paragraph)}</p>`).join("")}</div>
      <p class="kd-content-note">以上内容为界面演示数据，不是真实法规文本，不构成法律意见。</p>
      ${issuesHtml}
      ${timelineHtml}
      <div class="kd-actions">${actionHtml}<span class="note">${note}</span></div>`;
  }

  function refreshKnowledge() {
    const items = filteredKnowledge();
    if (!items.some((item) => item.id === activeKnowledgeId)) {
      activeKnowledgeId = items[0]?.id;
    }
    renderKnowledgeList();
    const activeItem = knowledgeData.find((item) => item.id === activeKnowledgeId);
    renderKnowledgeDetail(activeItem);

    if (knowledgeCount) {
      knowledgeCount.textContent = `${items.length} ITEM${items.length === 1 ? "" : "S"}`;
    }
  }

  knowledgeList?.addEventListener("click", (event) => {
    const itemButton = event.target.closest(".knowledge-item");
    if (!itemButton) return;
    activeKnowledgeId = itemButton.dataset.kid;
    refreshKnowledge();
  });

  knowledgeTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      activeKnowledgeStatus = tab.dataset.kstatus || "ALL";
      knowledgeTabs.forEach((item) => {
        const active = item === tab;
        item.classList.toggle("is-active", active);
        item.setAttribute("aria-selected", String(active));
      });
      refreshKnowledge();
    });
  });

  updateKnowledgeTabCounts();
  refreshKnowledge();

  /* ------------------------------------------------------------------------
     P06 / audit
     ------------------------------------------------------------------------ */

  const auditData = {
    "R-014": {
      type: "审查",
      contract: "技术服务合同",
      status: "等待人工确认",
      className: "outline",
      version: "v2",
      duration: "01:42",
      cost: "不计费",
      createdAt: "2026-11-03 09:41",
      meta: [
        ["审查规则", "service-provider-v1"],
        ["知识库版本", "kb-bootstrap-empty-v1"],
        ["模型标识", "offline-dummy"],
        ["全文覆盖", "24 / 24 块"],
      ],
      timeline: [
        ["09:41:12", "任务创建", "固定合同版本 v2、规则 service-provider-v1 与空知识库版本。", "done"],
        ["09:41:28", "全文读取完成", "已读取 24 / 24 个合同块，共 7,842 字符。", "done"],
        ["09:42:54", "五项检查完成", "结构、覆盖与引用校验通过；4 条修改候选待确认。", "done"],
        ["09:43:10", "等待人工确认", "未提交决定，未生成新版本，未提供导出。", "current"],
      ],
      actions: [
        ['进入审查', "#/review"],
        ['查看修改决定', "#/decide"],
      ],
    },
    "Q-008": {
      type: "问答",
      contract: "技术服务合同",
      status: "已完成",
      className: "answered",
      version: "v2",
      duration: "00:18",
      cost: "不计费",
      createdAt: "2026-11-03 09:28",
      meta: [
        ["业务结果", "ANSWERED"],
        ["检索范围", "2 份合同版本"],
        ["引用校验", "2 / 2 可定位"],
        ["补查状态", "MCP / 网页未启用"],
      ],
      timeline: [
        ["09:28:02", "问题创建", "问题与查询日期固定为 2026-11-03。", "done"],
        ["09:28:03", "检索范围固定", "当前合同 v2 与采购框架协议 v1；未选合同不参与。", "done"],
        ["09:28:19", "回答与引用完成", "两条合同引用均通过定位校验。", "done"],
        ["09:28:20", "问答完成", "业务结果 ANSWERED；外部补查未启用，不计为成功。", "current"],
      ],
      actions: [
        ['查看问答', "#/ask"],
        ['返回审计', "#/audit"],
      ],
    },
    "R-013": {
      type: "审查",
      contract: "采购框架协议",
      status: "失败",
      className: "failed",
      version: "v1",
      duration: "00:06",
      cost: "未知",
      createdAt: "2026-11-03 09:12",
      meta: [
        ["失败类型", "MODEL_CALL_FAILED"],
        ["知识库版本", "kb-bootstrap-empty-v1"],
        ["模型标识", "offline-dummy"],
        ["费用", "未知 · 未填 0"],
      ],
      timeline: [
        ["09:12:04", "任务创建", "固定合同版本 v1 与空知识库版本。", "done"],
        ["09:12:10", "模型调用失败", "未产生有效审查结果；错误详情不展示堆栈或密钥。", "current"],
        ["09:12:10", "任务失败", "未生成报告、决定或导出；费用保留为未知。", "current"],
      ],
      actions: [
        ['重试为演示', "演示原型：重试会创建新的模拟任务，不复用失败结果。"],
        ['查看审查', "#/review"],
      ],
    },
    "Q-007": {
      type: "问答",
      contract: "采购框架协议",
      status: "资料不足",
      className: "insufficient",
      version: "v1",
      duration: "00:11",
      cost: "不计费",
      createdAt: "2026-11-03 08:54",
      meta: [
        ["业务结果", "INSUFFICIENT"],
        ["检索范围", "1 份合同版本"],
        ["引用校验", "0 条引用"],
        ["补查状态", "法律 MCP 未启用"],
      ],
      timeline: [
        ["08:54:10", "问题创建", "固定合同版本 v1 与查询日期。", "done"],
        ["08:54:12", "本地检索完成", "合同内未找到足够证据；空知识库未提供补充资料。", "done"],
        ["08:54:21", "返回资料不足", "外部补查未启用，不显示成功回答。", "current"],
      ],
      actions: [
        ['查看问答', "#/ask"],
        ['返回审计', "#/audit"],
      ],
    },
  };

  const taskRows = $$("#taskTable tbody tr");
  const auditDetail = $("#auditDetail");
  const auditTabs = $$(".audit-tab");
  const auditPanes = $$("[data-audit-pane]");
  const auditSearch = $("#auditSearch");

  function renderAuditDetail(taskId) {
    const data = auditData[taskId];
    if (!data || !auditDetail) return;

    const metaHtml = data.meta
      .map(([label, value]) => `<div><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong></div>`)
      .join("");

    const timelineHtml = data.timeline
      .map(
        ([time, title, body, state]) => `
          <div class="timeline-item ${escapeHtml(state)}">
            <span class="timeline-dot"></span>
            <div class="timeline-body">
              <time>${escapeHtml(time)}</time>
              <strong>${escapeHtml(title)}</strong>
              <p>${escapeHtml(body)}</p>
            </div>
          </div>`
      )
      .join("");

    const actionsHtml = data.actions
      .map(([label, target]) => {
        if (target.startsWith("#/")) {
          return `<a class="btn btn-outline" href="${escapeHtml(target)}">${escapeHtml(label)}</a>`;
        }
        return `<button class="btn btn-outline" type="button" data-toast="${escapeHtml(target)}">${escapeHtml(label)}</button>`;
      })
      .join("");

    auditDetail.innerHTML = `
      <div class="ad-head">
        <div>
          <p class="panel-kicker">RUN DETAIL / 运行详情</p>
          <h2>${escapeHtml(taskId)}</h2>
          <p>${escapeHtml(data.type)} · ${escapeHtml(data.contract)} · ${escapeHtml(data.version)} · ${escapeHtml(data.createdAt)}</p>
        </div>
        <span class="badge ${escapeHtml(data.className)}">${escapeHtml(data.status)}</span>
      </div>
      <div class="ad-meta">${metaHtml}</div>
      <div class="timeline">
        <p class="timeline-title">RUN LOG / 运行时间线</p>
        ${timelineHtml}
      </div>
      <div class="ad-actions">${actionsHtml}</div>`;
  }

  taskRows.forEach((row) => {
    row.tabIndex = 0;
    row.addEventListener("click", () => {
      taskRows.forEach((item) => item.classList.toggle("is-selected", item === row));
      renderAuditDetail(row.dataset.task);
    });
    row.addEventListener("keydown", (event) => {
      if (event.key !== "Enter" && event.key !== " ") return;
      event.preventDefault();
      row.click();
    });
  });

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
    taskRows.forEach((row) => {
      row.hidden = query.length > 0 && !row.textContent.toLowerCase().includes(query);
    });
  });

  renderAuditDetail("R-014");

  /* ------------------------------------------------------------------------
     Ensure route-specific state is ready on first paint
     ------------------------------------------------------------------------ */

  updateImportUi();
  updateDecisionUi();
  updateScopeUi();
})();
