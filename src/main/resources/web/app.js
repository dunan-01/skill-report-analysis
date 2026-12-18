const $ = id => document.getElementById(id);
const form = $('investigation-form');
let activeJob = null;
let pollTimer = null;
let completedJob = null;
let displayedStage = 'input';
let loadingJob = null;
let readyJob = null;
// 实时连接的代次与退避状态：切换任务或任务结束后，旧的回调/定时器必须失效。
let recoveryTimer = null;
let streamGeneration = 0;
let reconnectAttempt = 0;
// 完成提示只对"本次会话中亲眼看到在运行、随后转为成功"的任务弹一次；
// 打开历史已完成记录不弹，避免每次刷新或回访都被打断。
const observedRunningJobs = new Set();
const completionPrompted = new Set();

function remember(id) {
  if (typeof CustomEvent !== 'undefined') globalThis.dispatchEvent?.(new CustomEvent('investigation-change'));
  if (document.body.dataset?.jobId) return;
  try { id ? sessionStorage.setItem('investigation-job', id) : sessionStorage.removeItem('investigation-job'); } catch (_) {}
}
// 项目资料库：只保存本机浏览器，不影响调查、报告或审计产物。
const LIBRARY_KEY = 'credit-workbench-library-v1';
const LIBRARY_FIELDS_KEY = 'credit-workbench-library-fields-v1';
function libraryStorage() {
  try { return typeof localStorage === 'undefined' ? null : localStorage; } catch (_) { return null; }
}
function readLibraryMap(key) {
  const store = libraryStorage(); if (!store) return {};
  try {
    const raw = store.getItem(key); const value = raw ? JSON.parse(raw) : null;
    return value && typeof value === 'object' && !Array.isArray(value) ? value : {};
  } catch (_) { return {}; }
}
function writeLibraryMap(key, value) {
  const store = libraryStorage(); if (!store) return;
  try { store.setItem(key, JSON.stringify(value)); } catch (_) { /* 隐私模式或容量不足时静默跳过 */ }
}
function rememberLibraryFields(jobId, fields) {
  const all = readLibraryMap(LIBRARY_FIELDS_KEY); all[jobId] = fields; writeLibraryMap(LIBRARY_FIELDS_KEY, all);
}
function forgetLibraryFields(jobId) {
  const store = libraryStorage(); if (!store) return;
  try {
    const raw = store.getItem(LIBRARY_FIELDS_KEY);
    const all = raw ? JSON.parse(raw) : null;
    if (!all || typeof all !== 'object' || Array.isArray(all) || !Object.prototype.hasOwnProperty.call(all, jobId)) return;
    delete all[jobId];
    if (Object.keys(all).length) store.setItem(LIBRARY_FIELDS_KEY, JSON.stringify(all));
    else store.removeItem(LIBRARY_FIELDS_KEY);
  } catch (_) { /* 存储不可用时跳过清理 */ }
}
function archiveLibraryJob(job) {
  if (!job || job.status !== 'succeeded') return;
  const fields = readLibraryMap(LIBRARY_FIELDS_KEY)[job.id] || {};
  const summary = job.summary || {};
  const companyName = String(summary.company_name || summary.company_id || '未命名客户').trim() || '未命名客户';
  const product = String(fields.project_product || '未标注产品').trim() || '未标注产品';
  const key = JSON.stringify([companyName, product]);
  const projects = readLibraryMap(LIBRARY_KEY);
  const now = job.finished_at || new Date().toISOString();
  // 同一次调查无论轮询多少次都只归档一次；展示字段被消费后再次调用也不能另建项目。
  for (const existingProject of Object.values(projects)) {
    if (existingProject && Array.isArray(existingProject.runs)
      && existingProject.runs.some(item => item && item.jobId === job.id)) return;
  }
  const reports = Object.keys(job.reports || {}).filter(name => name !== 'html').length;
  const run = {jobId:job.id, at:now, reports, mode:job.mode || ''};
  const previous = projects[key] && typeof projects[key] === 'object' ? projects[key] : null;
  const project = previous || {companyName, product, amount:'', term:'', purpose:'', dataScope:'', period:'', scenario:'', runs:[], createdAt:now};
  project.companyName = companyName; project.product = product;
  if (fields.project_amount) project.amount = fields.project_amount;
  if (fields.project_term) project.term = fields.project_term;
  if (fields.project_purpose) project.purpose = fields.project_purpose;
  if (fields.project_data_scope) project.dataScope = fields.project_data_scope;
  if (!project.period && summary.report_period) project.period = summary.report_period;
  if (!project.scenario && summary.scenario) project.scenario = summary.scenario;
  if (!Array.isArray(project.runs)) project.runs = [];
  const index = project.runs.findIndex(item => item && item.jobId === job.id);
  if (index >= 0) project.runs[index] = run; else project.runs.push(run);
  project.updatedAt = now;
  projects[key] = project;
  writeLibraryMap(LIBRARY_KEY, projects);
  forgetLibraryFields(job.id);
}
function busy(value) {
  $('start-button').disabled = value;
  $('start-button').textContent = value ? '调查进行中…' : '开始调查 ↗';
}
function showState(title, message, state) {
  $('empty-state').hidden = true;
  $('job-state').hidden = false;
  $('job-title').textContent = title;
  $('job-message').textContent = message;
  $('status-badge').dataset.state = state;
  $('activity').className = 'activity' + (state === 'succeeded' ? ' done' : state === 'failed' ? ' failed' : '');
}
async function request(url, options = {}) {
  const controller = typeof AbortController === 'function' ? new AbortController() : null;
  const timer = controller ? setTimeout(() => controller.abort(), 15000) : null;
  let response, data;
  try {
    const signal = controller?.signal ?? globalThis.AbortSignal?.timeout?.(15000);
    response = await fetch(url, {...options, signal});
    data = await response.json();
  } finally {
    if (timer !== null) clearTimeout(timer);
  }
  if (!response.ok) { const error = new Error(data.error || '请求未成功，请稍后重试。'); error.status = response.status; throw error; }
  return data;
}
async function poll() {
  clearTimeout(pollTimer);
  if (!activeJob) return;
  $('retry-status').hidden = true;
  const requestedJob = activeJob;
  try {
    const job = await request(`/api/jobs/${requestedJob}`);
    if (activeJob !== requestedJob) return;
    if (job.started_at && !jobStarted) jobStarted = Date.parse(job.started_at);
    if (job.finished_at) jobEnded = Date.parse(job.finished_at);
    configureWorkflow(job);
    renderRecovery(job);
    if (job.audit_url) { $('audit-download').href = job.audit_url; $('audit-download').hidden = false; }
    document.title = (job.summary?.company_name || '企业调查') + ' · 尽调工作台';
    $('job-reference').textContent = `调查编号：${job.id}`;
    // 状态轮询与事件流是两条独立通道；任一通道先发现终态，都要收敛连接并停止重试。
    if (['succeeded','failed','limited','partial','cancelled'].includes(job.status)) {
      stopLiveStream();
      setConnection('finished');
    }
    if (job.status === 'succeeded') {
      if (!completedJob || completedJob.id !== job.id) displayedStage = 'execution';
      completedJob = job;
      archiveLibraryJob(job);
      busy(false);
      showCompletedPhase(['review','report','library'].includes(displayedStage) ? displayedStage : 'execution');
      maybePromptCompletion(job);
    } else if (['failed','limited','partial','cancelled'].includes(job.status)) {
      const title = {failed:'调查未完成',partial:'部分完成',limited:'受限完成',cancelled:'已停止'}[job.status];
      showState(title, job.error, 'failed');
      $('status-badge').textContent = title;
      busy(false);
    } else {
      if (job.status === 'queued' || job.status === 'running') observedRunningJobs.add(requestedJob);
      $('job-state').hidden = true;
      $('status-badge').textContent = '进行中';
      busy(true);
      if (loadingJob !== requestedJob) pollTimer = setTimeout(poll, 1800);
    }
    return job;
  } catch (error) {
    if (activeJob !== requestedJob) return null;
    showState('暂时无法获取进度', `${error.message} 如果任务已提交，请先重新检查进度，避免重复调查。`, 'failed');
    $('status-badge').textContent = '连接中断';
    $('retry-status').hidden = false;
    busy(false);
      if (error.status === 404) { eventSource?.close(); }
    return null;
  }
}
function renderRecovery(job) {
  const area = $('job-recovery');
  area.hidden = job.status === 'succeeded' || !job.can_resume && !Object.keys(job.drafts || {}).length;
  $('stop-job').hidden = !job.can_cancel;
  if (area.dataset.job === job.id && area.dataset.status === job.status) return;
  area.dataset.job = job.id;
  area.dataset.status = job.status;
  area.replaceChildren();
  if (area.hidden) return;
  const choices = node('select');
  choices.setAttribute('aria-label','选择续跑范围');
  const option = (title,value) => {
    const item = node('option',title);
    item.value = value;
    choices.append(item);
  };
  option('复用有效断点，继续未完成部分','');
  for (const meta of job.nodes || []) {
    option('重新执行 · '+meta.label,meta.key);
    for (const [id,label] of Object.entries(meta.restart_steps || {}))
      option(meta.label+' · 从'+label+'重跑',meta.key+'/'+id);
  }
  if (job.can_resume) {
    const resume = node('button','新建续跑任务','secondary');
    resume.type = 'button';
    resume.addEventListener('click', () => {
      const [agent='',step=''] = choices.value.split('/');
      controlJob(job.id,'resume',{agent,step},resume);
    });
    area.append(choices,resume);
  }
  for (const [key,url] of Object.entries(job.drafts || {})) {
    const link = node('a',(job.nodes || []).find(n=>n.key===key)?.label || key);
    link.href = url; link.target = '_blank'; link.rel = 'noopener';
    area.append(link);
  }
}
async function controlJob(id,action,body,button) {
  if (!id || activeJob!==id || button.disabled) return;
  button.disabled=true;
  try {
    const result=await request('/api/jobs/'+id+'/'+action,{
      method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
    });
    if (id!==activeJob) return;
    if (action==='cancel') { await poll(); return; }
    const fields = readLibraryMap(LIBRARY_FIELDS_KEY)[id];
    if (fields) rememberLibraryFields(result.id,fields);
    remember(result.id);
    window.location.assign('/workbench/'+result.id);
  } catch (error) {
    if (activeJob===id) showState('操作未完成',error.message,'failed');
  } finally { button.disabled=false; }
}
$('stop-job').addEventListener('click', () => {
  if (window.confirm('停止本次调查？已保存的断点可用于续跑。'))
    controlJob(activeJob,'cancel',{},$('stop-job'));
});
form.addEventListener('submit', async event => {
  event.preventDefault();
  if (document.body.dataset?.jobId || !form.reportValidity()) return;
  clearTimeout(pollTimer);
  $('form-error').hidden = true;
  resetCompletedViews();
  $('report-actions').hidden = true;
  $('all-downloads').hidden = true;
  $('report-preview').hidden = true;
  $('report-preview').removeAttribute('src');
  busy(true);
  // 授信项目展示字段只存本机资料库，不提交服务端（服务端会拒绝未知参数）。
  const submitted = Object.fromEntries(new FormData(form));
  const displayFields = {};
  for (const [key, value] of Object.entries(submitted)) {
    if (key === 'project_product' || key === 'project_amount' || key === 'project_term'
      || key === 'project_purpose' || key === 'project_data_scope') {
      displayFields[key] = String(value || '').trim();
      delete submitted[key];
    }
  }
  let job;
  try {
    job = await request('/api/jobs', {
      method: 'POST', headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(submitted),
    });
    if (Object.keys(displayFields).length) rememberLibraryFields(job.id, displayFields);
  } catch (error) {
    // 只有提交本身失败才回到表单报错；任务已创建后的加载问题由执行页提示。
    $('form-error').textContent = error.message;
    $('form-error').hidden = false;
    busy(false);
    return;
  }
  activeJob = job.id;
  remember(activeJob);
  // 202 已确认后台受理：立即切换执行页，元数据/历史/实时订阅随后异步补齐。
  void loadInvestigation(activeJob);
});
$('retry-status').addEventListener('click', () => readyJob === activeJob ? poll() : loadInvestigation(activeJob));
// A dedicated workbench is bound to its server-supplied task ID, never browser history.
const workbenchJob = document.body.dataset?.jobId || null;
if (workbenchJob) activeJob = workbenchJob;
else try { activeJob = sessionStorage.getItem('investigation-job'); } catch (_) {}
// 在下方事件模块初始化后恢复订阅。

// SSE 按事件编号断线续传；界面状态仅依据事件，不模拟百分比或模型思考。
const agentNames = {financial: '财报分析', related_party: '关联交易识别', system: '调查任务'};
const stateNames = {waiting: '等待执行', running: '执行中', succeeded: '已完成', failed: '失败', retrying: '正在修正', cancelled: '已取消', skipped: '不适用或未执行', limited: '已执行 · 资料不足'};
function formatDuration(value) {
  const seconds = Number(value);
  return Number.isFinite(seconds) ? `${seconds.toFixed(1)}秒` : '';
}
const agents = new Map();
const auditEvents = [];
let selectedAgent = 'industry', eventSource = null, eventCursor = 0, jobStarted = null, jobEnded = null;
function node(tag, text, className) {
  const element = document.createElement(tag);
  if (text !== undefined) element.textContent = text;
  if (className) element.className = className;
  return element;
}
function ensureAgent(name) {
  if (!agents.has(name)) agents.set(name, {status:'waiting', steps:new Map(), plan:[]});
  return agents.get(name);
}
// BEGIN_PROGRESS_MODEL
// Keep first observation order across updates; completion/retry never moves a lookup to the end.
const LiveProgress = {
  merge(agent, event) {
    const previous = agent.steps.get(event.step);
    let parent = event.parent_step;
    if (!parent && event.step.startsWith('tool:')) {
      const active = [...agent.steps].filter(([key, value]) => key.startsWith('skill_step:') && ['running','retrying'].includes(value.status));
      parent = active.at(-1)?.[0] || (agent.steps.get('report')?.status === 'running' ? 'report' : undefined);
    }
    return {...event, parent_step:parent || previous?.parent_step,
      first_parent_step:previous?.first_parent_step || previous?.parent_step || parent,
      first_success_id:previous?.first_success_id || (previous?.status === 'succeeded' ? previous.id : undefined) || (event.status === 'succeeded' ? event.id : undefined),
      first_id:previous?.first_id || previous?.id || event.id,
      first_time:previous?.first_time || previous?.time || event.time};
  },
  ordered(agent) {
    const plan = new Map(agent.plan || []);
    const entries = new Map([...plan].map(([key, label]) => [key, agent.steps.get(key) || {message:label, status:'waiting'}]));
    for (const [key, event] of agent.steps) entries.set(key, event);
    const observed = [], pending = [];
    for (const entry of entries) ((entry[1].first_id || entry[1].id || entry[1].time) ? observed : pending).push(entry);
    observed.sort((a,b) => {
      const ai = a[1].first_id || a[1].id, bi = b[1].first_id || b[1].id;
      return ai && bi ? ai-bi : Date.parse(a[1].first_time || a[1].time)-Date.parse(b[1].first_time || b[1].time);
    });
    return [...observed, ...pending];
  },
  dataWarning(agent) {
    if (agent.mode === 'offline' || !(agent.plan || []).some(([key]) => key.startsWith('tool:'))) return '';
    const started = [...agent.steps].filter(([key,e]) => key.startsWith('skill_step:') && (e.first_id || e.id));
    if (!started.length) return '';
    const firstBusiness = Math.min(...started.map(([,e]) => e.first_id || e.id));
    const required = (agent.plan || []).map(([key]) => key).filter(key => key.startsWith('tool:'));
    if (required.some(key => {
      const e = agent.steps.get(key);
      const success = e?.first_success_id || (e?.status === 'succeeded' ? e.id : undefined);
      return !success || success >= firstBusiness;
    })) return '本次记录存在未完成前置取数就进入分析的情况。步骤摘要不能视为已核验结果，请重新发起调查。';
    return '';
  },
  checks(agent, key, event) {
    return event.step_focus || agent.stepDetails?.[key] || [];
  },
  current(agent) {
    if (['succeeded','limited','failed','cancelled'].includes(agent.status)) return agent.message || stateNames[agent.status];
    const active = [...agent.steps].filter(([,event]) => ['running','retrying'].includes(event.status) && (event.id || event.time));
    active.sort((a,b) => (b[1].id || 0)-(a[1].id || 0));
    const current = active.find(([key]) => key.startsWith('tool:'))
      || active.find(([key]) => key.startsWith('skill_step:')) || active[0];
    if (current) {
      const [key,event] = current;
      const label = key.startsWith('skill_step:') ? event.message : (new Map(agent.plan || []).get(key) || event.message);
      const checks = key.startsWith('skill_step:') ? this.checks(agent, key, event) : [];
      return (key === 'analysis' ? '当前调查：' : key === 'model' ? '当前状态：' : '当前执行：') + label
        + (checks.length ? '；检查项：' + checks[0] : '');
    }
    return agent.status === 'waiting' ? '等待管道派发任务' : (agent.message || '等待下一执行事件');
  }
};
// END_PROGRESS_MODEL
function renderAgents() {
  const list = $('agent-list'); list.replaceChildren();
  let completed = 0;
  for (const [name, agent] of agents) {
    if (name === 'system') continue;
    if (['succeeded','limited'].includes(agent.status)) completed++;
    const button = node('button', undefined, 'agent-card' + (name === selectedAgent ? ' selected' : ''));
    button.type = 'button'; button.dataset.state = agent.status;
    button.setAttribute('aria-pressed', name === selectedAgent ? 'true' : 'false');
    const label = agentNames[name] || name;
    button.title = label;
    agent.clock = node('span', agentStatus(agent));
    button.append(node('strong', label), agent.clock);
    button.onclick = () => { selectedAgent = name; renderAgents(); };
    list.append(button);
  }
  $('agent-count').textContent = completed + ' / ' + list.children.length + ' · 已完成';
  const agent = ensureAgent(selectedAgent);
  $('agent-detail-title').textContent = agentNames[selectedAgent] || selectedAgent;
  $('agent-summary').textContent = LiveProgress.current(agent);
  $('agent-steps').replaceChildren();
  const warning = LiveProgress.dataWarning(agent);
  if (warning) { const note = node('li', warning, 'data-prerequisite-warning'); note.dataset.state = 'failed'; $('agent-steps').append(note); }
  const orderedSteps = LiveProgress.ordered(agent);
  const labels = new Map(agent.plan || []);
  for (const [step, event] of orderedSteps) {
    const item = node('li', event.message || labels.get(step)); item.dataset.state = event.status;
    item.dataset.step = step;
    item.dataset.started = event.status === 'running' ? event.time || '' : '';
    const duration = formatDuration(event.duration);
    item.append(node('small', (step.startsWith('tool:') && event.status === 'waiting' ? '等待前置数据准备（完成后启动业务步骤）' : stateNames[event.status] || event.status) + (event.duration > 0 && duration ? ` · ${duration}` : '') + (event.attempt ? ` · 第${event.attempt}轮` : '')));
    if (step.startsWith('skill_step:') && ['running','retrying'].includes(event.status)) {
      const checks = LiveProgress.checks(agent, step, event);
      if (checks.length) item.append(node('p', '本步检查项：' + checks.join('；'), 'step-summary'));
    }
    if (step.startsWith('tool:') && event.parent_step) {
      item.classList.add('step-tool-call');
      const parentLabel = key => labels.get(key) || (key === 'report' ? '报告撰写' : key);
      item.append(node('small', '首次调用所属步骤：' + parentLabel(event.first_parent_step || event.parent_step)));
      if (event.first_parent_step && event.first_parent_step !== event.parent_step) item.append(node('small', '最近调用所属步骤：' + parentLabel(event.parent_step)));
    }
    const focus = event.focus || agent.focus;
    if (step === 'analysis' && focus?.length) item.append(node('p', '本轮调查范围：' + focus.join('；'), 'step-summary'));
    if (event.time) item.append(node('small', '最近更新：' + new Date(event.time).toLocaleTimeString('zh-CN', {timeZone:'Asia/Shanghai',hour12:false})));
    if (event.summary) item.append(node('p', event.summary, 'step-summary'));
    if (event.evidence_refs?.length) item.append(node('small', '证据引用：' + event.evidence_refs.join('、')));
    const gaps = [...(event.missing_sources || []), ...(event.unavailable_refs || []).map(ref => ref.reference)].filter(Boolean);
    if (gaps.length) item.append(node('small', '缺失或未取得的来源：' + [...new Set(gaps)].join('、')));
    if (event.summary_origin === 'model_reported') item.append(node('small', '模型步骤结果摘要，需结合证据复核'));
    $('agent-steps').append(item);
  }
  if (!agent.steps.size) $('agent-steps').append(node('li', '收到执行事件后展示实际步骤'));
}
function formatDuration(seconds) {
  const total = Math.max(0, Math.floor(seconds));
  if (total < 60) return total + '秒';
  if (total < 3600) return Math.floor(total / 60) + '分' + total % 60 + '秒';
  return Math.floor(total / 3600) + '小时' + Math.floor(total % 3600 / 60) + '分';
}
function agentStatus(agent) {
  const status = ({limited:'受限 · 待复核', skipped:'已跳过'})[agent.status] || stateNames[agent.status] || agent.status;
  const seconds = agent.duration ?? ((agent.endedAt ?? jobEnded ?? Date.now()) - agent.startedAt) / 1000;
  return Number.isFinite(seconds) ? status + ' · ' + formatDuration(seconds) : status;
}
const gates = [
  ['数据确认与验证','核对数据来源、授权范围和资料时效，排除未授权数据。'],
  ['基础材料合规检查','检查基础材料是否齐全，列明缺失项及可替代的公开信息。'],
  ['企业基本信息','核对注册资本、成立时间、行业分类及工商与税务公示信息。'],
  ['实际控制人与公司治理','核实实际控制人、股权结构、变更记录和公司治理情况。'],
  ['关联企业与风险信息排查','排查关联关系、对外担保、被执行与失信记录。'],
  ['经营情况与核心企业合作','核对合作年限、销售占比、结算周期与履约记录。'],
  ['经营指标与交易真实性核验','交叉核对交易明细、平台结算、发票和银行流水。'],
  ['财务情况','分析资产负债表、利润表、现金流量表及核心财务指标。'],
  ['金融机构合作与担保','确认征信授权，核实金融机构授信、担保及还款记录。'],
  ['授信额度测算与调查结论','结合经营与财务数据测算资金需求，汇总授信建议和风险提示。']
];
// 门控是全流水线的结果视图，尽调主引擎提前完成时仍等待其他节点。
let pipelineStatus = 'running';
function gatesReady() {
  if (pipelineStatus === 'succeeded') return true;
  const skills = [...agents].filter(([name]) => name !== 'system');
  return !['partial','cancelled','failed'].includes(pipelineStatus) && skills.length > 0 && skills.every(([,agent]) => ['succeeded','limited'].includes(agent.status));
}
function renderGates() {
  const ready = gatesReady();
  const main = agents.get('due_diligence');
  const list = $('workflow-gates');
  const labels = {waiting:'待执行', running:'执行中', retrying:'修正中', succeeded:'已完成', limited:'降级', skipped:'已跳过', failed:'失败', cancelled:'已取消'};
  let finished = 0;
  const items = gates.map(([title, description], index) => {
    const event = ready ? main?.steps.get('skill_step:' + index) : null;
    const status = event?.status || 'waiting';
    if (['succeeded','limited','skipped','failed','cancelled'].includes(status)) finished++;
    const item = node('li');
    item.dataset.state = status;
    const summary = event?.summary || event?.audit?.summary || description;
    const detail = node('p', summary);
    detail.title = summary;
    item.append(node('span', index, 'gate-index'), node('strong', title), node('span', ready ? labels[status] || status : '待汇总', 'gate-status'), detail);
    return item;
  });
  list.replaceChildren(...items);
  $('gate-count').textContent = ready
    ? (main?.mode === 'offline' ? '模拟 · ' : '') + finished + ' / 10'
    : ['failed','partial','cancelled'].includes(pipelineStatus) ? '流水线未完成' : '等待全部智能体完成';
}
// 日志是完整审计事件的展示投影：开始/结束更新同一行，保留首次出现顺序。
function auditLogRows(events) {
  const rows = [], current = new Map();
  const terminal = new Set(['succeeded','failed','cancelled','skipped','limited']);
  for (const event of events) {
    const audit = event.audit;
    if (!audit) continue;
    const step = audit.step || event.step;
    if (!step) { rows.push(event); continue; }
    const key = JSON.stringify([event.agent || audit.agent, step, audit.parent_step || event.parent_step || '', audit.attempt || event.attempt || '']);
    const index = current.get(key), previous = index === undefined ? null : rows[index];
    // 同一工具/步骤在结束后再次启动，属于新的执行；不能误合并成先前那次。
    const restarted = previous && terminal.has(previous.audit.status) && ['running','waiting'].includes(audit.status);
    if (!previous || restarted) {
      current.set(key, rows.length); rows.push(event);
    } else {
      const view = {...audit};
      if (previous.audit.input_refs && !view.input_refs) view.input_refs = previous.audit.input_refs;
      if (previous.audit.persistence === 'failed') view.persistence = 'failed';
      rows[index] = {...event, audit:view};
    }
  }
  return rows;
}
function renderExecutionLog() {
  const log = $('execution-log');
  const ready = gatesReady();
  const rows = auditLogRows(auditEvents).filter(({agent, step, audit}) => {
    const key = audit.step || step || '';
    return audit.persistence === 'failed' || ['failed','cancelled'].includes(audit.status)
      || ['agent','job'].includes(key) || audit.category === '智能体生命周期'
      || (key === 'report' && audit.status === 'succeeded')
      || (ready && agent === 'due_diligence' && key.startsWith('skill_step:') && ['succeeded','limited'].includes(audit.status));
  }).sort((a,b) => b.id - a.id).slice(0, 20);
  const entries = rows.map(({agent, audit, time}) => {
    const entry = node('div', undefined, 'log-entry');
    const lost = audit.persistence === 'failed';
    entry.dataset.state = lost ? 'failed' : audit.status;
    const text = lost ? '审计文件写入失败，请及时导出' : audit.action || stateNames[audit.status];
    entry.append(node('time', new Date(audit.time || time).toLocaleTimeString('zh-CN', {timeZone:'Asia/Shanghai',hour12:false})),
      node('span', (agentNames[agent] || agent) + ' · ' + text));
    return entry;
  });
  log.replaceChildren(...(entries.length ? entries : [node('p', '等待关键执行事件', 'live-note')]));
}
function applyEvent(event, replay = false) {
  if (event.id <= eventCursor) return;
  eventCursor = event.id;
  if (event.audit) auditEvents.push(event);
  const agent = ensureAgent(event.agent);
  if (event.step === 'agent' || !['succeeded','limited','failed','cancelled'].includes(agent.status)) agent.message = event.message;
  if (event.step === 'agent') {
    if (event.status === 'running') agent.startedAt = Date.parse(event.time);
    agent.status = event.status; agent.duration = event.duration;
    agent.endedAt = ['succeeded','limited','failed','cancelled'].includes(event.status) ? Date.parse(event.time) : null;
    if (['succeeded','limited','failed','cancelled'].includes(event.status)) {
      for (const [key, value] of agent.steps) {
        if (['waiting','running','retrying'].includes(value.status)) agent.steps.set(key, {...value, status: value.status === 'waiting' ? 'skipped' : 'cancelled'});
      }
    }
  }
  else agent.steps.set(event.step, LiveProgress.merge(agent, event));
  if (event.step === 'job') pipelineStatus = event.status;
  if (!replay) {
    renderExecutionLog();
    renderAgents();
    if (event.step === 'agent' || event.step === 'job' || event.agent === 'due_diligence') renderGates();
  }
  if (event.step === 'job' && ['succeeded','failed','limited','partial','cancelled'].includes(event.status)) { stopLiveStream(); setConnection('finished'); jobEnded = Date.parse(event.time); if (!replay) poll(); }
}
async function loadInvestigation(id) {
  if (!id) return;
  loadingJob = id; readyJob = null;
  clearTimeout(pollTimer); stopLiveStream();
  resetCompletedViews();
  $('job-recovery').hidden = true; $('stop-job').hidden = true;
  selectedAgent = 'industry'; eventCursor = 0; agents.clear(); auditEvents.length = 0;
  $('agent-list').replaceChildren(); $('agent-steps').replaceChildren(); $('execution-log').replaceChildren();
  jobStarted = null; jobEnded = null;
  $('elapsed').textContent = '';
  document.body.dataset.loadingInvestigation = 'true';
  document.body.classList.add('is-investigating');
  setPhase('execution');
  $('investigation-loading').hidden = false;
  $('live-workspace').hidden = true;
  $('investigation-loading-title').textContent = '正在加载调查记录…';
  $('investigation-loading-message').textContent = '正在读取企业信息、技能名称和执行进度，请稍候。';
  busy(true);
  try {
    const initial = await poll();
    if (activeJob !== id) return;
    if (!initial) throw new Error('任务信息暂时无法读取，请重新检查进度。');
    $('investigation-loading-message').textContent = ['succeeded','failed','limited','partial','cancelled'].includes(initial.status)
      ? '正在恢复已有调查记录，不会重新启动调查。' : '正在加载本次调查的执行记录。';
    const history = await request(`/api/jobs/${id}/events?history=1`);
    if (activeJob !== id) return;
    for (const event of history.events || []) applyEvent(event, true);
    eventCursor = Math.max(eventCursor, history.cursor || 0);
    // 取数期间任务可能刚好结束，回放后重新核对状态再展示。
    const current = await poll();
    if (activeJob !== id) return;
    if (!current) throw new Error('任务状态暂时无法核对，请重新检查进度。');
    readyJob = id;
    $('live-workspace').hidden = false;
    if (['succeeded','failed','limited','partial','cancelled'].includes(current.status)) {
      setConnection('finished');
    } else {
      connectEvents(id);
      pollTimer = setTimeout(poll, 1800);
    }
  } catch (error) {
    if (activeJob !== id) return;
    eventSource?.close();
    $('live-workspace').hidden = true;
    $('execution-complete-actions').hidden = true;
    showState('调查记录加载失败', error.message, 'failed');
    $('status-badge').textContent = '加载失败';
    $('retry-status').hidden = false;
    busy(false);
  } finally {
    if (activeJob === id && loadingJob === id) {
      loadingJob = null;
      delete document.body.dataset.loadingInvestigation;
      $('investigation-loading').hidden = true;
    }
  }
}
function stopLiveStream() {
  clearTimeout(recoveryTimer);
  recoveryTimer = null;
  streamGeneration++;
  eventSource?.close();
  eventSource = null;
}
function connectEvents(id) {
  stopLiveStream();
  const generation = streamGeneration;
  reconnectAttempt = 0;
  setPhase('execution');
  setConnection('connecting');
  document.body.classList.add('is-investigating'); $('live-workspace').hidden = false;
  const source = new EventSource(`/api/jobs/${id}/events?after=${eventCursor}`);
  eventSource = source;
  source.onopen = () => {
    if (id !== activeJob || generation !== streamGeneration) return;
    reconnectAttempt = 0;
    clearTimeout(recoveryTimer);
    setConnection('connected');
  };
  source.onmessage = message => {
    if (id !== activeJob || generation !== streamGeneration) return;
    let event; try { event = JSON.parse(message.data); } catch (_) { return; }
    applyEvent(event);
  };
  source.onerror = () => {
    if (id !== activeJob || generation !== streamGeneration) return;
    source.close();
    setConnection('retrying');
    $('job-message').textContent = '实时连接暂时中断，正在补齐进度；后台调查继续执行，无需重复提交。';
    scheduleRecovery(id, generation);
  };
}
function scheduleRecovery(id, generation, immediate = false) {
  clearTimeout(recoveryTimer);
  if (id !== activeJob || generation !== streamGeneration) return;
  const wait = immediate ? 0 : Math.min(15000, 1000 * Math.pow(2, reconnectAttempt++));
  recoveryTimer = setTimeout(() => {
    if (id !== activeJob || generation !== streamGeneration) return;
    (async () => {
      try {
        // 先回放断线期间的审计事件，再按最新游标重建订阅，避免重复或遗漏。
        const history = await request(`/api/jobs/${id}/events?history=1`);
        if (id !== activeJob || generation !== streamGeneration) return;
        for (const event of history.events || []) applyEvent(event, true);
        eventCursor = Math.max(eventCursor, history.cursor || 0);
        const current = await poll();
        if (id !== activeJob || generation !== streamGeneration) return;
        if (current && ['succeeded','failed','limited','partial','cancelled'].includes(current.status)) return;
        reconnectAttempt = 0;
        connectEvents(id);
      } catch (_) {
        if (id === activeJob && generation === streamGeneration) {
          setConnection('retrying');
          scheduleRecovery(id, generation);
        }
      }
    })();
  }, wait);
}
setInterval(() => {
  if (!jobStarted) return;
  const seconds = Math.max(0, Math.floor(((jobEnded || Date.now()) - jobStarted) / 1000));
  for (const item of $('agent-steps').querySelectorAll('[data-started]')) {
    if (!item.dataset.started) continue;
    const small = item.querySelector('small');
    if (small) small.textContent = `执行中 · 已等待 ${Math.max(0, Math.floor((Date.now() - Date.parse(item.dataset.started)) / 1000))} 秒`;
  }
  $('elapsed').textContent = ' · 累计 ' + formatDuration(seconds);
  for (const agent of agents.values()) {
    if (agent.clock && agent.status === 'running') agent.clock.textContent = agentStatus(agent);
  }
}, 1000);

if (activeJob) loadInvestigation(activeJob);

function showNewInvestigation() {}

function setPhase(phase) {
  displayedStage = phase;
  document.body.classList.toggle('is-report-stage',phase === 'report' || phase === 'library');
  document.body.classList.toggle('is-library-stage',phase === 'library');
  for (const name of ['input', 'execution', 'review', 'report', 'library']) $('phase-' + name).classList.toggle('active', name === phase);
}
function setConnection(state) {
  const element = $('event-connection'); element.dataset.state = state;
  element.hidden = state !== 'retrying';
  element.textContent = state === 'retrying' ? '重连中' : '';
}
// 连接标签可手动触发一次即时恢复（自动恢复仍在后台按退避进行）。
$('event-connection').addEventListener('click', () => {
  if (!activeJob || !['retrying','connecting'].includes($('event-connection').dataset.state)) return;
  scheduleRecovery(activeJob, streamGeneration, true);
});
function configureWorkflow(job) {
  pipelineStatus = job.status || 'running';
  for (const meta of job.nodes || []) {
    agentNames[meta.key] = meta.label;
    const agent = ensureAgent(meta.key); agent.mode = job.mode; agent.dependencies = meta.upstream; agent.focus = meta.focus || []; agent.stepDetails = meta.step_details || {};
  }
  if (job.nodes?.length && !job.nodes.some(item => item.key === selectedAgent)) selectedAgent = job.nodes[0].key;
  if (job.nodes?.length) {
    const ordered = job.nodes.map(meta => [meta.key, ensureAgent(meta.key)]);
    const system = agents.get('system'); agents.clear();
    for (const [name, agent] of ordered) agents.set(name, agent);
    if (system) agents.set('system', system);
  }
  for (const [name, steps] of Object.entries(job.workflow || {})) {
    const agent = ensureAgent(name); agent.plan = steps;
    const ordered = new Map();
    for (const [key, label] of steps) ordered.set(key, agent.steps.get(key) || {message:label, status:['succeeded','limited','failed','cancelled'].includes(agent.status) ? 'skipped' : 'waiting'});
    for (const [key, event] of agent.steps) if (!ordered.has(key)) ordered.set(key, event);
    agent.steps = ordered;
  }
  renderAgents();
  renderGates();
  renderExecutionLog();
}
function renderDownloads(job) {
  const container = $('all-downloads'); container.replaceChildren(); container.hidden = false;
  for (const [key, url] of Object.entries(job.reports || {})) {
    if (['html','financial','related_party'].includes(key)) continue;
    const link = node('a', '下载' + (agentNames[key] || key) + ' PDF'); link.href = job.pdf_reports?.[key] || `/api/jobs/${job.id}/pdf/${key}`; link.download = key + '.pdf'; container.append(link);
  }
}

// The review is a read-only result display. Navigation never approves or reruns an investigation.
function resetCompletedViews() {
  completedJob = null;
  closeCompletionDialog();
  for (const id of ['execution-complete-actions','redline-review','report-stage-back','report-actions','all-downloads','report-preview','report-to-library','project-library']) $(id).hidden = true;
  $('report-preview').removeAttribute('src');
}
function showCompletedPhase(phase) {
  if (!completedJob || completedJob.status !== 'succeeded') return;
  const job = completedJob;
  setPhase(phase);
  $('live-workspace').hidden = phase !== 'execution';
  $('execution-complete-actions').hidden = phase !== 'execution';
  $('redline-review').hidden = phase !== 'review';
  for (const id of ['report-stage-back','report-actions','all-downloads','report-preview','report-to-library']) $(id).hidden = phase !== 'report';
  $('project-library').hidden = phase !== 'library';
  $('status-badge').textContent = job.mode === 'offline' ? '预览完成' : '执行完成';
  if (phase === 'review') {
    renderRedlineReview(job);
    showState('红线复核 · 结果展示', '请查看各项判断、资料缺口和原文依据；下一步仅切换到报告展示，不代表审批通过。', 'succeeded');
  } else if (phase === 'library') {
    renderLibrary();
    showState('项目资料库 · 本机归档', '报告已归档；同一客户同一产品再次产出报告时记入该项目的下一次运行。', 'succeeded');
  } else if (phase === 'report') {
    renderDownloads(job);
    $('open-report').href = job.reports.html;
    $('merged-download').href = job.pdf_reports?.all || `/api/jobs/${job.id}/pdf/all`;
    $('financial-download').href = job.pdf_reports?.financial || `/api/jobs/${job.id}/pdf/financial`;
    $('related-download').href = job.pdf_reports?.related_party || `/api/jobs/${job.id}/pdf/related_party`;
    if ($('report-preview').getAttribute('src') !== job.reports.html) $('report-preview').src = job.reports.html;
    showState('报告产出', job.mode === 'offline' ? '当前为模拟数据离线预览，未执行模型业务分析。' : `${Object.keys(job.reports || {}).filter(key=>key!=='html').length}份技能报告已生成，可查看合并报告或下载各技能报告。`, 'succeeded');
  } else {
    $('job-state').hidden = true;
  }
}
// 完成提示：只针对本次会话亲眼看到运行、随后成功且尚未提示过的任务弹出一次。
// 打开历史已完成记录时 observedRunningJobs 不含该 id，因此不会打扰。
function maybePromptCompletion(job) {
  if (!job || job.status !== 'succeeded' || job.mode === 'offline') return;
  if (!observedRunningJobs.has(job.id) || completionPrompted.has(job.id)) return;
  if (document.body.classList.contains?.('is-completion-prompted')) return;
  completionPrompted.add(job.id);
  openCompletionDialog(job);
}
function openCompletionDialog(job) {
  const reports = Object.keys(job.reports || {}).filter(key => key !== 'html').length;
  const start = job.started_at ? Date.parse(job.started_at) : NaN;
  const end = job.finished_at ? Date.parse(job.finished_at) : NaN;
  const elapsed = Number.isFinite(start) && Number.isFinite(end) && end >= start
    ? `${((end - start) / 1000).toFixed(1)}秒` : '—';
  $('completion-title').textContent = '报告已生成';
  $('completion-message').textContent = '本次智能体调查已完成，报告与审计留痕已归档。下一步仅切换展示页面，不代表授信审批。';
  const meta = $('completion-meta'); meta.replaceChildren();
  for (const [label, value] of [['调查企业', job.summary?.company_name || job.summary?.company_id || '企业调查'], ['技能报告', `${reports} 份`], ['调查用时', elapsed], ['调查编号', job.id]]) {
    const cell = node('div'); cell.append(node('dt', label), node('dd', value)); meta.append(cell);
  }
  document.body.classList.add('is-completion-prompted');
  $('completion-dialog').hidden = false;
  $('completion-to-review').focus?.();
}
function closeCompletionDialog() {
  $('completion-dialog').hidden = true;
  document.body.classList.remove('is-completion-prompted');
}
function renderRedlineReview(job) {
  const review = job.redline_review;
  const provided = Array.isArray(review?.items) && review.items.length === 7 ? review.items : Array.from({length:7},(_,i)=>({code:'D'+(i+1),title:'红线 D'+(i+1),status:'pending',reason:'服务未提供本项展示数据，当前保持待核实。'}));
  const items = provided.map(item=>({...item,status:job.mode === 'offline' || !['triggered','pending','clear'].includes(item.status) ? 'pending' : item.status}));
  const counts = {triggered:0,pending:0,clear:0};for (const item of items) counts[item.status]++;
  $('redline-counts').textContent = `报告提示触发 ${counts.triggered} 项 · 待核实 ${counts.pending} 项 · 报告列示未触发 ${counts.clear} 项`;
  $('redline-notice').textContent = review?.notice || '仅展示已有调查结果；缺少明确结果的项目保持待核实，不代表人工审批。';
  $('redline-alert').hidden = counts.triggered === 0;
  $('redline-alert').textContent = counts.triggered ? '已有报告提示红线触发：须在报告摘要中红色警示，并建议暂停授信，待核实后重新评估。' : '';
  $('redline-task-reference').textContent = '调查编号：' + job.id;
  const labels={triggered:'报告提示触发',pending:'待核实',clear:'报告列示未触发'};
  const cards=$('redline-cards');cards.replaceChildren();
  for (const item of items) {
    const card=node('article',undefined,'redline-card');card.dataset.state=item.status;
    const heading=node('div',undefined,'redline-card-heading');heading.append(node('span',item.code,'redline-code'),node('h3',item.title),node('span',labels[item.status],'redline-status'));card.append(heading);
    const reason=item.reason || '本项缺少明确判断，待核实。';
    const brief=node('p',reason,'redline-reason redline-brief');brief.title=reason;card.append(brief);
    const details=node('details',undefined,'redline-details');
    const summary=node('summary','查看依据');summary.setAttribute('aria-label',item.code+' '+item.title+'：展开条件与完整依据');details.append(summary);
    details.append(node('p',reason,'redline-reason'));
    if(item.condition)details.append(node('p','红线条件：'+item.condition,'redline-condition'));
    if(item.basis)details.append(node('p','核查依据：'+item.basis,'redline-basis'));
    for(const evidence of item.evidence || [])details.append(node('blockquote',(evidence.source || '报告原文')+'：'+evidence.excerpt,'redline-evidence'));
    card.append(details);
    cards.append(card);
  }
}
// 项目资料库：按“客户名称 + 产品”聚合本机已归档报告，只读展示，不改动调查产物。
function libraryTime(value) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '—';
  const pad = n => String(n).padStart(2,'0');
  return `${pad(date.getMonth()+1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}
function renderLibrary() {
  const projects = Object.values(readLibraryMap(LIBRARY_KEY))
    .filter(item => item && typeof item === 'object' && Array.isArray(item.runs))
    .sort((a,b) => String(b.updatedAt || '').localeCompare(String(a.updatedAt || '')));
  const select = $('library-product-filter');
  const products = [...new Set(projects.map(item => item.product).filter(Boolean))].sort((a,b) => a.localeCompare(b, 'zh-CN'));
  const selected = products.includes(select.value) ? select.value : '';
  const allOption = node('option','全部产品'); allOption.value = '';
  select.replaceChildren(allOption);
  for (const product of products) { const option = node('option',product); option.value = product; select.append(option); }
  select.value = selected;
  const keyword = String($('library-search').value || '').trim().toLowerCase();
  const visible = projects.filter(item =>
    (!selected || item.product === selected) &&
    (!keyword || String(item.companyName || '').toLowerCase().includes(keyword)));
  const runs = visible.reduce((sum,item) => sum + item.runs.length, 0);
  const reports = visible.reduce((sum,item) => sum + item.runs.reduce((count,run) => count + (Number(reportCount(run)) || 0), 0), 0);
  $('library-count').textContent = `共 ${visible.length} 个项目 · 进行中 ${runs} 次运行 · 已归档 ${reports} 份报告`;
  const rows = $('library-rows'); rows.replaceChildren();
  for (const item of visible) {
    const row = node('tr');
    const cells = [item.companyName || '—', item.product || '—', item.amount || '—', item.term || '—',
      item.purpose || '—', libraryTime(item.updatedAt), `${item.runs.length}次`, `${item.runs.reduce((count,run)=>count+(Number(reportCount(run))||0),0)}份`,
      item.dataScope || '—'];
    for (const text of cells) row.append(node('td', text));
    const statusCell = node('td'); const pill = node('span','进行中','library-status'); statusCell.append(pill); row.append(statusCell);
    rows.append(row);
  }
  $('library-empty').hidden = visible.length > 0;
}
function reportCount(run) { return run && run.reports !== undefined ? run.reports : (run && run.report_count) || 0; }
function navigateCompleted(phase) {
  showCompletedPhase(phase);
  globalThis.scrollTo?.({top:0,behavior:'auto'});
}
$('to-redline-review').addEventListener('click',()=>navigateCompleted('review'));
$('review-back').addEventListener('click',()=>navigateCompleted('execution'));
$('review-to-report').addEventListener('click',()=>navigateCompleted('report'));
$('report-back-to-review').addEventListener('click',()=>navigateCompleted('review'));
$('report-to-library-button').addEventListener('click',()=>navigateCompleted('library'));
$('library-to-report').addEventListener('click',()=>navigateCompleted('report'));
$('library-back').addEventListener('click',()=>navigateCompleted('report'));
$('library-search').addEventListener('input',renderLibrary);
$('library-product-filter').addEventListener('change',renderLibrary);

// 完成提示框的交互：下一步沿用既有只读导航，不留在本页则仅关闭。
$('completion-to-review').addEventListener('click', () => { closeCompletionDialog(); navigateCompleted('review'); });
$('completion-to-report').addEventListener('click', () => { closeCompletionDialog(); navigateCompleted('report'); });
$('completion-to-library').addEventListener('click', () => { closeCompletionDialog(); navigateCompleted('library'); });
$('completion-dismiss').addEventListener('click', closeCompletionDialog);
$('completion-close').addEventListener('click', closeCompletionDialog);
$('completion-dialog').querySelector?.('[data-close-completion]')?.addEventListener('click', closeCompletionDialog);
globalThis.addEventListener?.('keydown', event => { if (event.key === 'Escape' && !$('completion-dialog').hidden) closeCompletionDialog(); });

// Read-only accessor used by the isolated global Q&A widget.
globalThis.getCurrentInvestigationId = () => activeJob;
