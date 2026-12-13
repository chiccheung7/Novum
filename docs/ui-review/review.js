"use strict";

const officialLayouts = "https://developer.android.com/design/ui/tv/guides/styles/layouts?hl=zh-cn";
const officialDrawer = "https://developer.android.com/design/ui/tv/guides/components/navigation-drawer?hl=zh-cn#modal-navigation-drawer";
const jetstreamRoot = "https://github.com/android/tv-samples/tree/c2987fd91dc64e4e9249bf421bef1860840f3898/JetStreamCompose";
const jetstreamProfile = "https://raw.githubusercontent.com/android/tv-samples/c2987fd91dc64e4e9249bf421bef1860840f3898/JetStreamCompose/jetstream/src/main/java/com/google/jetstream/presentation/screens/profile/ProfileScreen.kt";
const jetstreamPlayer = "https://raw.githubusercontent.com/android/tv-samples/c2987fd91dc64e4e9249bf421bef1860840f3898/JetStreamCompose/jetstream/src/main/java/com/google/jetstream/presentation/screens/videoPlayer/components/VideoPlayerMainFrame.kt";
const fixtureCaption = "离线 Compose fixture 截图；无真实影视素材，点击可放大。";

// Confirmed in the continuation chat on 2026-12-12. Local edits remain review notes.
const confirmedChoices = { home: "current", detail: "proposal", settings: "current", osd: "proposal", exit: "current", search: "proposal" };
const deliveredProposals = {
  detail: { image: "detail-cast-restored.png", alt: "从人物作品页返回后，原演员卡保持焦点，演职员行与页面位置恢复", copy: "已实现返回原演员卡与列表位置。页面重建后仍保存入口，演员变化时回退到有效人物或播放操作。" },
  osd: { image: "player-osd-selected.png", alt: "采用 B 的日常播放 OSD，标题操作与进度集中在底部，右上不显示速率或缓冲秒数", copy: "已将实时网速与缓冲秒数集中到设置中的信息页；日常 OSD 保留播放控制、缓冲状态和进度缓冲段。" },
  search: { image: "search-voice.png", alt: "系统支持语音识别时，搜索输入框旁展示语音按钮", copy: "已增加系统语音入口。识别结果填回原输入框；取消保留关键词，系统不支持时继续使用键盘和搜索历史。" },
};

const pages = [
  {
    id: "home", name: "首页", heading: "首页：精选内容还是继续观看优先",
    description: "保留 Browse 布局与模态侧栏，比较进入首页后的第一落点。",
    image: "home-modal-collapsed.png", imageAlt: "当前首页的精选内容、内容行和收起的模态导航侧栏",
    currentTitle: "精选内容先获焦",
    currentCopy: "Hero 展示推荐，下面首先是继续观看，再接媒体库内容。搜索固定在侧栏顶部，主目的地居中，设置位于底部；确认后才切换页面。",
    currentFacts: [["适合", "进入首页先看推荐，再向下找进度内容。"], ["已检查", "侧栏覆盖内容；收起时返回原卡片与滚动位置。"]],
    proposalTitle: "有进度内容时，先落在继续观看",
    proposalCopy: "Hero 与现有行顺序保留。存在继续观看内容时，首次进入直接聚焦该行；上键仍可返回 Hero。没有进度内容时沿用当前首焦。",
    proposalFacts: [["收益", "常看剧集少按一次下键，更快回到上次进度。"], ["代价", "首屏可能为焦点滚动，推荐 Hero 不再每次都是第一视觉落点。"]],
    recommendation: "先保留 A。若使用习惯以追剧续播为主，再选 B；B 改变首焦策略，不是重排已经位于第一行的继续观看。",
    sources: [["Browse 与左侧叠加层", officialLayouts], ["模态导航抽屉", officialDrawer]],
    diagram: `<div class="mockup" role="img" aria-label="备选首页示意：保留精选内容，在继续观看第一张卡片上显示焦点"><div class="mock-rail"><span>⌕</span><span>⌂</span><span>▦</span><span>♡</span><span class="rail-settings">⚙</span></div><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-hero"><strong class="mock-title">精选推荐</strong><span class="mock-sub">Hero 与现有内容顺序保留</span><span class="mock-play">播放</span></div><span class="mock-focus-note">有继续观看时，首焦下方卡片</span><div class="mock-row"><div class="mock-row-title">继续观看</div><div class="mock-cards"><div class="mock-card active"><span>上次看到这里</span><i class="progress-track"></i></div><div class="mock-card"><i class="progress-track"></i></div><div class="mock-card"><i class="progress-track"></i></div><div class="mock-card"></div></div></div></div>`,
  },
  {
    id: "detail", name: "详情与演职员", heading: "详情：从人物页回到刚才的演员",
    description: "保持 Content details 模板与 JetStream 风格演职员卡，优化跨页返回的连续性。",
    image: "detail-content-template.png", imageAlt: "当前内容详情模板：左侧标题、元信息、简介和操作，右侧主视觉区域",
    currentTitle: "内容详情与竖版演职员卡",
    currentCopy: "标题、元信息、简介和播放动作位于左侧，主视觉留在右侧。选集与演职员继续在同一纵向列表，演职员采用图下姓名和角色的竖版卡片。",
    currentFacts: [["适合", "先确认作品信息，再下移浏览选集或人物。"], ["待细化", "人物作品页返回详情时，仍可能回到播放首焦；需要完整导航回归确认。"]],
    proposalTitle: "返回原演员卡与原滚动位置",
    proposalCopy: "进入人物作品页前记录演员标识和演职员行位置，返回时优先恢复触发入口；演员数据已移除时，再回退到有效卡片或播放按钮。",
    proposalFacts: [["收益", "连续查看多位演员时，不用每次从播放按钮重新向下找。"], ["代价", "需处理人物数据刷新、重复职务和页面重建，并覆盖完整返回路径。"]],
    recommendation: "推荐 B 作为后续交互优化。它保留当前模板与视觉，只补跨页返回位置；本轮尚未落地。",
    extraImage: "detail-cast-template.png", extraImageAlt: "当前 JetStream 风格竖版演职员卡，姓名与角色位于图片下方",
    sources: [["Content details", `${officialLayouts}#content-details`], ["JetStreamCompose 参考版本", jetstreamRoot]],
    diagram: `<div class="mockup" role="img" aria-label="备选详情返回示意：从人物作品页返回后，演职员行中的原演员卡保持焦点"><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-detail-top"><span>人物作品页</span><span>返回</span><strong>详情 · 演职员</strong></div><div class="mock-detail-cast"><div class="mock-row-title">演职员</div><div class="mock-portraits"><div class="mock-person"><div class="mock-avatar">♙</div><div class="mock-person-name">演员甲</div><div class="mock-person-role">主演</div></div><div class="mock-person active"><div class="mock-avatar">♙</div><div class="mock-person-name">演员乙</div><div class="mock-person-role">主演</div><span class="return-target">回到原卡片</span></div><div class="mock-person"><div class="mock-avatar">♙</div><div class="mock-person-name">演员丙</div><div class="mock-person-role">配角</div></div><div class="mock-person"><div class="mock-avatar">♙</div><div class="mock-person-name">导演</div><div class="mock-person-role">导演</div></div></div></div></div>`,
  },
  {
    id: "settings", name: "设置", heading: "设置：常用项先出现，高级项按需展开",
    description: "保持 JetStream Profile 的左右分栏，比较长设置页的组织方式。",
    image: "settings-playback.png", imageAlt: "当前设置页的左侧分类和右侧播放选项，右栏行接收焦点",
    currentTitle: "左分类，右侧独立滚动",
    currentCopy: "分类获焦即预览，确认或右键进入选项；返回先回到当前分类。右侧保留全部设置，标题固定、选项独立滚动。",
    currentFacts: [["适合", "熟悉设置项位置，愿意在同一页连续调整。"], ["取舍", "功能入口直接，但字幕、播放等长列表需要多次下移。"]],
    proposalTitle: "在分类内再分常用与高级",
    proposalCopy: "保留现有分类。在较长的页面中把高频操作放前面，较少使用的细调项放入明确命名的二级组，例如字幕样式与同步微调。",
    proposalFacts: [["收益", "减少首次进入的可见选项，让常用设置更快到达。"], ["代价", "进入高级项多一步；需保存子组返回焦点，所有功能继续可达。"]],
    recommendation: "暂保留 A；若长列表使用负担明显，再选 B。二级分组属于 Novum 的产品选择，不是官方模板的强制要求。",
    sources: [["JetStream ProfileScreen", jetstreamProfile], ["TV 布局模板", officialLayouts]],
    diagram: `<div class="mockup" role="img" aria-label="备选设置示意：左侧分类不变，右侧显示常用播放设置并提供高级选项入口"><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-settings-sidebar"><strong>NOVUM</strong><span>账户信息</span><span>首页与外观</span><span>播放设置</span><span>字幕与弹幕</span><span>网络与测速</span><span>关于</span></div><div class="mock-preferences"><strong>播放设置</strong><div class="mock-pref active"><span>优先视频质量</span><small>默认</small></div><div class="mock-pref"><span>自动连播</span><small>开启</small></div><div class="mock-pref"><span>快进 / 快退步长</span><small>10 秒</small></div><div class="mock-pref muted"><span>高级播放选项</span><small>进入</small></div></div></div>`,
  },
  {
    id: "osd", name: "播放 OSD", heading: "播放 OSD：观看信息更集中",
    description: "保留 JetStream 的底部两层框架，比较网络状态的默认展示范围。",
    image: "player-osd-960.png", imageAlt: "当前播放 OSD：底部标题与操作行，下方为播放键、时间和进度条",
    currentTitle: "标题与操作在上，播放与进度在下",
    currentCopy: "底部第一层展示作品和次要操作，第二层展示播放键、时间及进度。倍速、画幅、快进和设置均保留，实时网速或缓冲提示仍可在右上出现。",
    currentFacts: [["适合", "希望随时了解传输状态、排查播放问题。"], ["取舍", "信息更全，但网络状态与作品控制分散在画面两端。"]],
    proposalTitle: "日常 OSD 聚焦作品与控制",
    proposalCopy: "日常呼出 OSD 时不显示实时网速或缓冲秒数；需要时从信息页查看。保留缓冲状态反馈、进度缓冲段和所有现有控制能力。",
    proposalFacts: [["收益", "画面更安静，日常操作集中在底部。"], ["代价", "查看实时传输数据需要再打开信息页。"]],
    recommendation: "偏向 B，但由你决定。诊断信息按需查看能减少日常干扰，播放器能力与错误反馈继续保留。",
    sources: [["JetStream VideoPlayerMainFrame", jetstreamPlayer], ["TV 布局模板", officialLayouts]],
    diagram: `<div class="mockup" role="img" aria-label="备选播放 OSD 示意：标题、倍速、画幅与进度集中底部，右上不显示日常网络速率"><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-info-note">网络诊断移至信息页<br>缓冲状态与进度段保留</div><div class="mock-osd-title">正在播放的作品</div><div class="mock-osd-subtitle">S01E02 · 第二集</div><div class="mock-osd-actions"><span class="mock-chip">◀◀</span><span class="mock-chip">▶▶</span><span class="mock-chip">1.0x</span><span class="mock-chip">画幅</span><span class="mock-chip">☰</span></div><div class="mock-timeline"><span class="mock-pause">Ⅱ</span><span>12:34</span><span class="mock-timeline-line"></span><span>−32:26</span></div></div>`,
  },
  {
    id: "exit", name: "退出提醒", heading: "退出提醒：保留作品图，还是始终简洁",
    description: "两种方案都使用全屏 Alert，默认取消，确认后才退出播放。",
    image: "player-exit-alert.png", imageAlt: "无图片回退状态下的退出提醒，居中标题说明和退出、取消动作，取消默认聚焦",
    caption: "当前无图回退状态的离线截图；有图时展示作品横图，加载失败依次回退 logo、无图。",
    currentTitle: "有作品图则显示，无图时收起图片区",
    currentCopy: "全屏 Alert 居中展示作品图、提示与动作。横图不可用时回退 logo，两者都失败则移除图片区与间隔，保证文字和操作完整可见。",
    currentFacts: [["已保留", "默认焦点为取消，返回继续播放，确认才退出。"], ["取舍", "作品识别更直观；图片需加载并随可用性回退。"]],
    proposalTitle: "始终使用无图简洁版",
    proposalCopy: "所有退出提醒都只保留标题、进度说明和两个操作；仍使用全屏 Alert 的居中布局，大字号和短视口优先保证可读性。",
    proposalFacts: [["收益", "布局始终一致，不依赖图片加载。"], ["代价", "减少当前作品的视觉识别，提醒更通用。"]],
    recommendation: "保留 A。现有回退已经覆盖无图场景；除非明确偏好统一的简洁提醒，否则无需额外删去作品图。",
    sources: [["Alert 布局模板", `${officialLayouts}#layout-templates`]],
    diagram: `<div class="mockup" role="img" aria-label="备选退出提醒示意：始终无图，居中标题和说明，下方退出与默认聚焦的取消按钮"><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-alert"><strong class="mock-title">退出播放？</strong><span class="mock-sub">当前进度已保存，下次可以从这里继续看</span><div class="mock-alert-actions"><span class="mock-alert-action">退出</span><span class="mock-alert-action active">取消</span></div></div></div>`,
  },
  {
    id: "search", name: "搜索", heading: "搜索：减少用遥控器输入的次数",
    description: "保持输入、分类和结果的当前布局，比较是否补充系统语音识别入口。",
    image: "search-history.png", imageAlt: "当前搜索页的输入框、分类选择和最近搜索历史，使用模态侧栏宿主",
    currentTitle: "输入关键词，按分类筛选",
    currentCopy: "保留最近搜索、输入防抖和分类筛选；有结果时使用海报网格。输入框作为稳定入口，筛选对话框关闭后返回原控件。",
    currentFacts: [["适合", "键盘输入或从历史中选择，设备兼容面较广。"], ["取舍", "没有历史可用时，遥控器输入中文片名较慢。"]],
    proposalTitle: "增加可用时显示的语音入口",
    proposalCopy: "输入框旁增加语音按钮，先检查设备是否提供系统识别能力；不可用时保留键盘路径。识别结果填入同一搜索框，由用户继续编辑或搜索。",
    proposalFacts: [["收益", "中文长片名更容易输入，历史与分类流程不变。"], ["代价", "设备识别服务、语言与麦克风支持各异，需取消和失败回退。"]],
    recommendation: "B 是较有价值的可选项。先确认目标电视的系统识别支持，再决定实现；本审查稿不会申请麦克风权限或调用识别服务。",
    sources: [["TV Grid 与布局", officialLayouts], ["模态导航抽屉", officialDrawer]],
    diagram: `<div class="mockup" role="img" aria-label="备选搜索示意：输入框旁有语音按钮，下方仍显示最近搜索；设备不支持时保留键盘输入"><div class="mock-rail"><span>⌕</span><span>⌂</span><span>▦</span><span>♡</span><span class="rail-settings">⚙</span></div><span class="mock-label">方案示意 · 尚未落地</span><div class="mock-search"><div class="mock-search-toolbar"><div class="mock-search-field">片名 / 剧名</div><div class="mock-voice"><i class="mock-voice-glyph"></i>语音</div></div><div class="mock-search-history"><span>最近搜索</span><span>⌕　上次查找的作品</span><span>⌕　最近看过的剧集</span></div><div class="mock-search-note">系统支持时使用语音；键盘路径始终保留</div></div></div>`,
  },
];

const storageKey = "novum-ui-review-2026-12-v1";
const allowedChoices = ["current", "proposal", "pending"];
const choiceLabels = { current: "保留当前 A", proposal: "采用备选 B", pending: "待定" };
let storageAvailable = true;
let choices = { ...confirmedChoices };
try {
  const stored = JSON.parse(localStorage.getItem(storageKey) || "{}");
  if (stored && typeof stored === "object") {
    for (const page of pages) if (allowedChoices.includes(stored[page.id])) choices[page.id] = stored[page.id];
  }
} catch (_) { storageAvailable = false; }

const stage = document.getElementById("review-stage");
const nav = document.getElementById("page-navigation");
const summaryDialog = document.getElementById("summary-dialog");
const imageDialog = document.getElementById("image-dialog");
let activeIndex = Math.max(0, pages.findIndex((page) => `#${page.id}` === location.hash));
let homeExpanded = false;

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (character) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[character]));
}
function renderFacts(facts) {
  return `<dl class="facts">${facts.map(([label, copy]) => `<div class="fact"><dt>${escapeHtml(label)}</dt><dd>${escapeHtml(copy)}</dd></div>`).join("")}</dl>`;
}
function screenshotFile(page) {
  return page.id === "home" && homeExpanded ? "home-modal-expanded.png" : page.image;
}
function imageDescription(page) {
  return page.id === "home" && homeExpanded ? "当前首页展开的模态导航侧栏，覆盖在内容上方" : page.imageAlt;
}
function updateNavigation() {
  const decided = pages.filter((page) => choices[page.id] !== "pending").length;
  document.getElementById("selection-count").textContent = `${decided} / ${pages.length} 已决定`;
  for (const [index, button] of [...nav.querySelectorAll("button")].entries()) {
    if (index === activeIndex) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
    const decision = choices[pages[index].id];
    button.querySelector(".decision-indicator").textContent = decision === "pending" ? "" : decision === "current" ? "A" : "B";
  }
}
function render() {
  const page = pages[activeIndex];
  const delivered = deliveredProposals[page.id];
  const imagePath = `assets/${screenshotFile(page)}`;
  const caption = page.caption || fixtureCaption;
  document.title = `Novum 界面审查 · ${page.name}`;
  stage.innerHTML = `
    <div class="stage-heading">
      <div class="stage-title"><h1 id="current-page-title">${escapeHtml(page.heading)}</h1><p>${escapeHtml(page.description)}</p></div>
      <div class="page-stepper" aria-label="翻页"><span aria-live="polite">${activeIndex + 1} / ${pages.length}</span><button type="button" id="previous-page" aria-label="上一页" ${activeIndex === 0 ? "disabled" : ""}>‹</button><button type="button" id="next-page" aria-label="下一页" ${activeIndex === pages.length - 1 ? "disabled" : ""}>›</button></div>
    </div>
    <div class="comparison">
      <article class="approach" aria-labelledby="current-title">
        <div class="approach-header"><span class="option-letter" aria-hidden="true">A</span><h2>${delivered ? "原方案" : "当前实现"}</h2><span class="state">${delivered ? "对照基线" : "已保留"}</span></div>
        <div class="screen"><button class="screenshot-button" id="current-screenshot" type="button" aria-label="放大当前${escapeHtml(page.name)}截图"><img id="current-image" src="${imagePath}" alt="${escapeHtml(imageDescription(page))}"></button></div>
        ${page.id === "home" ? `<div class="view-switch" aria-label="首页侧栏状态"><button type="button" data-home-view="collapsed" aria-pressed="${!homeExpanded}">收起侧栏</button><button type="button" data-home-view="expanded" aria-pressed="${homeExpanded}">展开侧栏</button></div>` : ""}
        <p class="screen-caption">${escapeHtml(caption)}</p>
        ${page.extraImage ? `<div class="view-switch"><button type="button" id="extra-screenshot">查看演职员行截图</button></div>` : ""}
        <div class="approach-copy"><h3 id="current-title">${escapeHtml(page.currentTitle)}</h3><p>${escapeHtml(page.currentCopy)}</p>${renderFacts(page.currentFacts)}</div>
      </article>
      <article class="approach" aria-labelledby="proposal-title">
        <div class="approach-header"><span class="option-letter" aria-hidden="true">B</span><h2>${delivered ? "采用方案" : "备选方案"}</h2><span class="state">${delivered ? "已落地" : "未采用"}</span></div>
        <div class="screen">${delivered ? `<button class="screenshot-button" id="proposal-screenshot" type="button" aria-label="放大已采用${escapeHtml(page.name)}截图"><img src="assets/${delivered.image}" alt="${escapeHtml(delivered.alt)}"></button>` : page.diagram}</div>
        <p class="screen-caption">${escapeHtml(delivered ? fixtureCaption : "方案线框示意；本次保留 A，此方案未实施。")}</p>
        <div class="approach-copy"><h3 id="proposal-title">${escapeHtml(page.proposalTitle)}</h3><p>${escapeHtml(page.proposalCopy)}</p>${renderFacts(page.proposalFacts)}</div>
      </article>
    </div>
    <p class="recommendation"><strong>实施结果</strong>${escapeHtml(delivered ? delivered.copy : "已按你的选择保留 A。")}</p>
    <div class="decision-row">
      <fieldset><legend>后续审查记录</legend>${allowedChoices.map((value) => `<label class="decision-option"><input type="radio" name="page-choice" value="${value}" ${choices[page.id] === value ? "checked" : ""}>${escapeHtml(choiceLabels[value])}</label>`).join("")}</fieldset>
      <span class="save-status" role="status">${storageAvailable ? "选择仅保存在本机" : "本机存储不可用，选择暂存在此页"}</span>
    </div>
    <div class="references"><span>参考依据</span>${page.sources.map(([label, url]) => `<a href="${escapeHtml(url)}" target="_blank" rel="noopener noreferrer">${escapeHtml(label)}<span class="sr-only">（在新窗口打开）</span></a>`).join("")}</div>`;

  updateNavigation();
  document.getElementById("previous-page").addEventListener("click", () => navigateFromStepper(activeIndex - 1, "previous-page"));
  document.getElementById("next-page").addEventListener("click", () => navigateFromStepper(activeIndex + 1, "next-page"));
  stage.querySelectorAll("input[name=page-choice]").forEach((input) => {
    input.addEventListener("change", () => {
      choices[page.id] = input.value;
      try { localStorage.setItem(storageKey, JSON.stringify(choices)); }
      catch (_) { storageAvailable = false; }
      stage.querySelector(".save-status").textContent = storageAvailable ? "已保存到本机" : "本机存储不可用，可在摘要中复制选择";
      updateNavigation();
    });
  });
  stage.querySelectorAll("[data-home-view]").forEach((button) => button.addEventListener("click", () => {
    homeExpanded = button.dataset.homeView === "expanded";
    render();
    stage.querySelector(`[data-home-view=${homeExpanded ? "expanded" : "collapsed"}]`).focus();
  }));
  const currentImage = document.getElementById("current-image");
  currentImage.addEventListener("error", () => {
    const button = document.getElementById("current-screenshot");
    button.disabled = true;
    button.innerHTML = `<span class="screenshot-unavailable"><strong>当前布局截图待更新</strong>此位置将展示离线 fixture 截图。<br>可先比较下方说明与右侧备选。</span>`;
  });
  document.getElementById("current-screenshot").addEventListener("click", () => openImage(imagePath, imageDescription(page), caption));
  if (delivered) document.getElementById("proposal-screenshot").addEventListener("click", () => openImage(`assets/${delivered.image}`, delivered.alt, fixtureCaption, "采用方案 B"));
  if (page.extraImage) document.getElementById("extra-screenshot").addEventListener("click", () => openImage(`assets/${page.extraImage}`, page.extraImageAlt, fixtureCaption));
}
function navigate(index) {
  if (index < 0 || index >= pages.length) return;
  activeIndex = index;
  try { history.replaceState(null, "", `#${pages[index].id}`); }
  catch (_) { location.hash = pages[index].id; }
  render();
}
function navigateFromStepper(index, preferredControl) {
  navigate(index);
  const control = document.getElementById(preferredControl);
  if (!control.disabled) control.focus();
  else stage.focus();
}
function openImage(path, alt, caption, label = "方案 A") {
  const enlarged = document.getElementById("enlarged-image");
  enlarged.src = path;
  enlarged.alt = alt;
  document.getElementById("image-title").textContent = `${pages[activeIndex].name} · ${label}`;
  document.getElementById("image-caption").textContent = caption;
  imageDialog.showModal();
}
function selectionSummary() {
  return ["Novum 界面方案选择", "", ...pages.map((page) => `${page.name}：${choiceLabels[choices[page.id]]}${choices[page.id] === "proposal" ? `（${page.proposalTitle}）` : ""}`), "", "2026-12-12 已确认并实施：详情 B、OSD B、搜索 B，其余保留 A。", "后续更改仅作为审查记录，不会自动修改应用。"].join("\n");
}

nav.innerHTML = pages.map((page, index) => `<button type="button" class="page-link" data-index="${index}" aria-controls="review-stage"><span>${escapeHtml(page.name)}</span><span class="decision-indicator" aria-hidden="true"></span></button>`).join("");
nav.addEventListener("click", (event) => {
  const button = event.target.closest("[data-index]");
  if (button) navigate(Number(button.dataset.index));
});
nav.addEventListener("keydown", (event) => {
  const button = event.target.closest("[data-index]");
  if (!button) return;
  let next = Number(button.dataset.index);
  if (["ArrowDown", "ArrowRight"].includes(event.key)) next = (next + 1) % pages.length;
  else if (["ArrowUp", "ArrowLeft"].includes(event.key)) next = (next - 1 + pages.length) % pages.length;
  else if (event.key === "Home") next = 0;
  else if (event.key === "End") next = pages.length - 1;
  else return;
  event.preventDefault();
  navigate(next);
  nav.querySelector(`[data-index="${next}"]`).focus();
});
document.querySelectorAll(".summary-trigger").forEach((button) => button.addEventListener("click", () => {
  document.getElementById("summary-text").value = selectionSummary();
  document.getElementById("copy-status").textContent = "";
  summaryDialog.showModal();
}));
document.querySelectorAll(".dialog-close").forEach((button) => button.addEventListener("click", () => button.closest("dialog").close()));
document.getElementById("copy-summary").addEventListener("click", async () => {
  const textarea = document.getElementById("summary-text");
  try {
    await navigator.clipboard.writeText(textarea.value);
    document.getElementById("copy-status").textContent = "已复制";
  } catch (_) {
    textarea.focus();
    textarea.select();
    document.getElementById("copy-status").textContent = "请按 Ctrl+C，或长按复制所选文字";
  }
});
window.addEventListener("hashchange", () => {
  const index = pages.findIndex((page) => `#${page.id}` === location.hash);
  if (index >= 0) { activeIndex = index; render(); }
});
render();
