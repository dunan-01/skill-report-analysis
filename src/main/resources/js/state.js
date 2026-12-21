// 极简 state store：所有通道（轮询、SSE、渲染、导航）共享同一份状态，避免各自读写 DOM 造成漂移。
export const $ = id => document.getElementById(id);
export const form = $('investigation-form');

let activeJob = null;
let pollTimer = null;
let completedJob = null;
let reportJob = null;
let selectedReport = '';
let displayedStage = 'input';
let loadingJob = null;
let readyJob = null;
let recoveryTimer = null;
let streamGeneration = 0;
let reconnectAttempt = 0;
let libraryProjects = [];
let libraryLoaded = false;
let libraryLoading = false;
let agents = new Map();
let auditEvents = [];
let selectedAgent = 'industry';
let eventSource = null;
let eventCursor = 0;
let jobStarted = null;
let jobEnded = null;
let rerunAvailable = false;
let pipelineStatus = 'running';

export const stateNames = {waiting: '等待执行', running: '执行中', succeeded: '已完成', failed: '失败', retrying: '正在修正', cancelled: '已取消', skipped: '不适用或未执行', limited: '已执行 · 资料不足'};
export const agentNames = {financial: '财报分析', related_party: '关联交易识别', system: '调查任务'};
export const observedRunningJobs = new Set();
export const completionPrompted = new Set();

export const store = {
  get activeJob() { return activeJob; }, set activeJob(v) { activeJob = v; },
  get pollTimer() { return pollTimer; }, set pollTimer(v) { pollTimer = v; },
  get completedJob() { return completedJob; }, set completedJob(v) { completedJob = v; },
  get reportJob() { return reportJob; }, set reportJob(v) { reportJob = v; },
  get selectedReport() { return selectedReport; }, set selectedReport(v) { selectedReport = v; },
  get displayedStage() { return displayedStage; }, set displayedStage(v) { displayedStage = v; },
  get loadingJob() { return loadingJob; }, set loadingJob(v) { loadingJob = v; },
  get readyJob() { return readyJob; }, set readyJob(v) { readyJob = v; },
  get recoveryTimer() { return recoveryTimer; }, set recoveryTimer(v) { recoveryTimer = v; },
  get streamGeneration() { return streamGeneration; }, set streamGeneration(v) { streamGeneration = v; },
  get reconnectAttempt() { return reconnectAttempt; }, set reconnectAttempt(v) { reconnectAttempt = v; },
  get libraryProjects() { return libraryProjects; }, set libraryProjects(v) { libraryProjects = v; },
  get libraryLoaded() { return libraryLoaded; }, set libraryLoaded(v) { libraryLoaded = v; },
  get libraryLoading() { return libraryLoading; }, set libraryLoading(v) { libraryLoading = v; },
  get agents() { return agents; }, set agents(v) { agents = v; },
  get auditEvents() { return auditEvents; }, set auditEvents(v) { auditEvents = v; },
  get selectedAgent() { return selectedAgent; }, set selectedAgent(v) { selectedAgent = v; },
  get eventSource() { return eventSource; }, set eventSource(v) { eventSource = v; },
  get eventCursor() { return eventCursor; }, set eventCursor(v) { eventCursor = v; },
  get jobStarted() { return jobStarted; }, set jobStarted(v) { jobStarted = v; },
  get jobEnded() { return jobEnded; }, set jobEnded(v) { jobEnded = v; },
  get rerunAvailable() { return rerunAvailable; }, set rerunAvailable(v) { rerunAvailable = v; },
  get pipelineStatus() { return pipelineStatus; }, set pipelineStatus(v) { pipelineStatus = v; },
  get agentNames() { return agentNames; },
  get stateNames() { return stateNames; },
  get observedRunningJobs() { return observedRunningJobs; },
  get completionPrompted() { return completionPrompted; },
  // 由 execution.js 注入，progress.js 在终态事件与单智能体重跑时回调，避免模块循环依赖。
  poll: () => null,
  controlJob: () => null,
  patch(values) {
    for (const [key, value] of Object.entries(values || {})) this[key] = value;
  }
};
// 只读 Q&A 组件与回归测试通过全局引用观察状态，业务代码只使用 store。
globalThis.workbenchState = store;

export function remember(id) {
  if (typeof CustomEvent !== 'undefined') globalThis.dispatchEvent?.(new CustomEvent('investigation-change'));
  if (document.body.dataset?.jobId) return;
  try { id ? sessionStorage.setItem('investigation-job', id) : sessionStorage.removeItem('investigation-job'); } catch (_) {}
}

export function node(tag, text, className) {
  const element = document.createElement(tag);
  if (text !== undefined) element.textContent = text;
  if (className) element.className = className;
  return element;
}

export function ensureAgent(name) {
  if (!agents.has(name)) agents.set(name, {status:'waiting', steps:new Map(), plan:[]});
  return agents.get(name);
}

export function deliveredJob(job) {
  return job?.status === 'succeeded' || (job?.status === 'limited' && !!job.reports?.html);
}

export function busy(value) {
  $('start-button').disabled = value;
  $('start-button').textContent = value ? '调查进行中…' : '开始调查 ↗';
}

export function showState(title, message, state) {
  $('empty-state').hidden = true;
  $('job-state').hidden = false;
  $('job-title').textContent = title;
  $('job-message').textContent = message;
  $('status-badge').dataset.state = state;
  $('activity').className = 'activity' + (state === 'succeeded' ? ' done' : state === 'failed' ? ' failed' : '');
}

export function setPhase(phase) {
  displayedStage = phase;
  document.body.classList.toggle('is-report-stage', phase === 'report');
  for (const name of ['input', 'execution', 'review', 'report']) $('phase-' + name).classList.toggle('active', name === phase);
}

export function setConnection(state) {
  const element = $('event-connection'); element.dataset.state = state;
  element.hidden = state !== 'retrying';
  element.textContent = state === 'retrying' ? '重连中' : '';
}

/** 切换任务或进入终态时统一作废旧订阅回调，防止旧任务覆盖当前页面。 */
export function stopLiveStream() {
  clearTimeout(recoveryTimer);
  recoveryTimer = null;
  streamGeneration++;
  eventSource?.close();
  eventSource = null;
}
