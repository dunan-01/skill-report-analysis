// 原生 ES module 入口：只做事件绑定与启动，业务逻辑按阶段放在 js/ 下，浏览器零构建直接加载。
import { $, form, store, busy, showState, remember, deliveredJob } from './js/state.js';
import { request, registerLibraryFields } from './js/api.js';
import { formatDuration, agentStatus } from './js/progress.js';
import { poll, loadInvestigation, controlJob, scheduleRecovery } from './js/execution.js';
import { navigateCompleted, showReportStage, leaveReportPhase, closeCompletionDialog, resetCompletedViews } from './js/review.js';
import { openLibrary, closeLibrary, renderLibrary } from './js/library.js';

function showNewInvestigation() {}

form.addEventListener('submit', async event => {
  event.preventDefault();
  if (document.body.dataset?.jobId || !form.reportValidity()) return;
  clearTimeout(store.pollTimer);
  $('form-error').hidden = true;
  resetCompletedViews();
  $('report-actions').hidden = true;
  $('all-downloads').hidden = true;
  $('report-preview').hidden = true;
  $('report-preview').removeAttribute('src');
  busy(true);
  // 授信项目展示字段不参与调查分析：从 /api/jobs 请求体剥离，改为随任务登记到服务端资料库。
  const submitted = Object.fromEntries(new FormData(form));
  const displayFields = {};
  const fieldNames = {project_product:'product', project_amount:'amount', project_term:'term',
    project_purpose:'purpose', project_data_scope:'data_scope'};
  for (const [key, value] of Object.entries(submitted)) {
    if (fieldNames[key]) {
      displayFields[fieldNames[key]] = String(value || '').trim();
      delete submitted[key];
    }
  }
  let job;
  try {
    job = await request('/api/jobs', {
      method: 'POST', headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(submitted),
    });
    store.libraryLoaded = false; // 新任务完成后资料库需重新拉取
    registerLibraryFields(job.id, displayFields);
  } catch (error) {
    // 只有提交本身失败才回到表单报错；任务已创建后的加载问题由执行页提示。
    $('form-error').textContent = error.message;
    $('form-error').hidden = false;
    busy(false);
    return;
  }
  store.activeJob = job.id;
  remember(store.activeJob);
  // 202 已确认后台受理：立即切换执行页，元数据/历史/实时订阅随后异步补齐。
  void loadInvestigation(store.activeJob);
});

$('retry-status').addEventListener('click', () => store.readyJob === store.activeJob ? poll() : loadInvestigation(store.activeJob));
$('stop-job').addEventListener('click', () => {
  if (window.confirm('停止本次调查？已保存的断点可用于续跑。'))
    controlJob(store.activeJob, 'cancel', {}, $('stop-job'));
});

// A dedicated workbench is bound to its server-supplied task ID, never browser history.
const workbenchJob = document.body.dataset?.jobId || null;
if (workbenchJob) store.activeJob = workbenchJob;
else try { store.activeJob = sessionStorage.getItem('investigation-job'); } catch (_) {}

$('event-connection').addEventListener('click', () => {
  if (!store.activeJob || !['retrying','connecting'].includes($('event-connection').dataset.state)) return;
  scheduleRecovery(store.activeJob, store.streamGeneration, true);
});

$('to-redline-review').addEventListener('click',()=>navigateCompleted('review'));
$('review-back').addEventListener('click',()=>navigateCompleted('execution'));
$('review-to-report').addEventListener('click',()=>navigateCompleted('report'));

// 顶部“报告产出”随时可进入：运行中的任务只展示已生成的单技能报告。
const openReportPhase = () => {
  if (!store.activeJob) return;
  const job = store.reportJob || store.completedJob;
  if (job) showReportStage(job);
  else void poll();
};
$('phase-report').addEventListener('click', openReportPhase);
$('phase-report').addEventListener('keydown', event => {
  if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); openReportPhase(); }
});
$('report-back-to-review').addEventListener('click', () => {
  const job = store.reportJob || store.completedJob;
  if (job && deliveredJob(job)) navigateCompleted('review');
  else leaveReportPhase();
});

// 项目资料库为常驻入口：任何阶段、无任务时均可切到整页；返回即回到原工作台。
$('library-open').addEventListener('click', openLibrary);
$('library-close').addEventListener('click', closeLibrary);
$('library-search').addEventListener('input',renderLibrary);
$('library-product-filter').addEventListener('change',renderLibrary);

// 完成提示框的交互：下一步沿用既有只读导航，不留在本页则仅关闭。
$('completion-to-review').addEventListener('click', () => { closeCompletionDialog(); navigateCompleted('review'); });
$('completion-to-report').addEventListener('click', () => { closeCompletionDialog(); navigateCompleted('report'); });
$('completion-to-library').addEventListener('click', () => { closeCompletionDialog(); openLibrary(); });
$('completion-dismiss').addEventListener('click', closeCompletionDialog);
$('completion-close').addEventListener('click', closeCompletionDialog);
$('completion-dialog').querySelector?.('[data-close-completion]')?.addEventListener('click', closeCompletionDialog);
globalThis.addEventListener?.('keydown', event => {
  if (event.key !== 'Escape') return;
  if (!$('library-page').hidden) closeLibrary();
  else if (!$('completion-dialog').hidden) closeCompletionDialog();
});

setInterval(() => {
  if (!store.jobStarted) return;
  const seconds = Math.max(0, Math.floor(((store.jobEnded || Date.now()) - store.jobStarted) / 1000));
  for (const item of $('agent-steps').querySelectorAll('[data-started]')) {
    if (!item.dataset.started) continue;
    const small = item.querySelector('small');
    if (small) small.textContent = `执行中 · 已等待 ${Math.max(0, Math.floor((Date.now() - Date.parse(item.dataset.started)) / 1000))} 秒`;
  }
  $('elapsed').textContent = ' · 累计 ' + formatDuration(seconds);
  for (const agent of store.agents.values()) {
    if (agent.clock && agent.status === 'running') agent.clock.textContent = agentStatus(agent);
  }
}, 1000);

if (store.activeJob) loadInvestigation(store.activeJob);

// Read-only accessor used by the isolated global Q&A widget.
globalThis.getCurrentInvestigationId = () => store.activeJob;
