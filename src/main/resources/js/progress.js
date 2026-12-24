// 阶段一：执行进度的纯模型与渲染。轮询/SSE 只调用 applyEvent，不直接改 DOM。
import { $, store, stateNames, agentNames, node, ensureAgent, setConnection, stopLiveStream } from './state.js';

// BEGIN_PROGRESS_MODEL
// Keep first observation order across updates; completion/retry never moves a lookup to the end.
const LiveProgress = {
  merge(agent, event) {
    const previous = agent.steps.get(event.step);
    let parent = event.parent_step;
    if (!parent && event.step.startsWith('tool:')) {
      const active = [...agent.steps].filter(([key, value]) => key.startsWith('skill_step:') && ['running','retrying'].includes(value.status));
      parent = active[active.length - 1]?.[0] || (agent.steps.get('report')?.status === 'running' ? 'report' : undefined);
    }
    const failed = event.step.startsWith('tool:') && event.status === 'failed';
    const rejected = failed && event.failure_category === 'parameter_validation';
    return {...event, parent_step:parent || previous?.parent_step,
      first_parent_step:previous?.first_parent_step || previous?.parent_step || parent,
      first_success_id:previous?.first_success_id || (previous?.status === 'succeeded' ? previous.id : undefined) || (event.status === 'succeeded' ? event.id : undefined),
      first_id:previous?.first_id || previous?.id || event.id,
      first_time:previous?.first_time || previous?.time || event.time,
      // 工具可能先失败再由模型改正参数重试；审计日志逐次记录，步骤上保留失败次数以便解释。
      parameter_rejections:(previous?.parameter_rejections || 0) + (rejected ? 1 : 0),
      failed_attempts:(previous?.failed_attempts || 0) + (failed && !rejected ? 1 : 0)};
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
    if (agent.reused || agent.mode === 'offline' || !(agent.plan || []).some(([key]) => key.startsWith('tool:'))) return '';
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
    if (agent.reused && ['succeeded','limited'].includes(agent.status)) return '已沿用原调查报告';
    if (agent.status === 'limited') return '智能体分析及报告生成完成';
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
    if (/受限稿|受限交付|报告受限/.test(agent.message || '')) return '正在整理调查结果';
    return agent.status === 'waiting' ? '等待管道派发任务' : (agent.message || '等待下一执行事件');
  }
};
// END_PROGRESS_MODEL

export function formatDuration(seconds) {
  const total = Math.max(0, Math.floor(seconds));
  if (total < 60) return total + '秒';
  if (total < 3600) return Math.floor(total / 60) + '分' + total % 60 + '秒';
  return Math.floor(total / 3600) + '小时' + Math.floor(total % 3600 / 60) + '分';
}

export function agentStatus(agent) {
  if (agent.reused && !['failed','cancelled'].includes(agent.status)) return '已沿用';
  const status = ({limited:'已完成', skipped:'已跳过'})[agent.status] || stateNames[agent.status] || agent.status;
  const seconds = agent.duration ?? ((agent.endedAt ?? store.jobEnded ?? Date.now()) - agent.startedAt) / 1000;
  return Number.isFinite(seconds) ? status + ' · ' + formatDuration(seconds) : status;
}

// Keep the original event intact for resume, review and audit downloads.
function systemStep(event) {
  return event.summary_origin === 'system_limited' || ['report_limited','step_limited'].includes(event.validation_level);
}

function progressMessage(step, event) {
  if (['failed','cancelled'].includes(event.status)) return event.message;
  if (step === 'agent' && event.status === 'limited') return event.reused ? '已沿用原调查报告' : '智能体分析及报告生成完成';
  if (step === 'job' && event.status === 'limited') return '调查执行结束';
  if (/受限稿|受限交付|报告受限|受限结论|本步降级|冲突段落/.test(event.message || ''))
    return step === 'validation' ? '报告整理完成' : '调查结果已整理';
  return event.message;
}

export function renderAgents() {
  const list = $('agent-list'); list.replaceChildren();
  let completed = 0;
  // 后续节点可能先满足依赖。仅将仍在等待的卡片排在后面，完成时不再挪动。
  const cards = [...store.agents].sort(([,a], [,b]) =>
    Number(a.status === 'waiting') - Number(b.status === 'waiting'));
  for (const [name, agent] of cards) {
    if (name === 'system') continue;
    if (['succeeded','limited'].includes(agent.status)) completed++;
    const button = node('button', undefined, 'agent-card' + (name === store.selectedAgent ? ' selected' : ''));
    button.type = 'button';
    button.dataset.state = agent.status === 'limited' ? 'succeeded' : agent.status;
    button.setAttribute('aria-pressed', name === store.selectedAgent ? 'true' : 'false');
    const label = store.agentNames[name] || name;
    button.title = label;
    agent.clock = node('span', agentStatus(agent));
    button.append(node('strong', label), agent.clock);
    button.onclick = () => { store.selectedAgent = name; renderAgents(); };
    if (!store.rerunAvailable) { list.append(button); continue; }
    const row = node('div', undefined, 'agent-row');
    const rerun = node('button', '重新调查', 'rerun-agent');
    rerun.type = 'button';
    rerun.title = '仅重新调查「' + label + '」，其他智能体（含下游）沿用原报告。';
    rerun.setAttribute('aria-label', '重新调查' + label);
    rerun.addEventListener('click', event => {
      event?.stopPropagation?.();
      if (globalThis.confirm && !globalThis.confirm(`仅重新调查「${label}」？将生成新任务，原调查保留。其他智能体沿用原报告，下游结论不会自动更新。`)) return;
      store.controlJob(store.activeJob, 'resume', {agent: name}, rerun);
    });
    row.append(button, rerun);
    list.append(row);
  }
  $('agent-count').textContent = completed + ' / ' + list.children.length + ' · 已完成';
  const agent = ensureAgent(store.selectedAgent);
  $('agent-detail-title').textContent = store.agentNames[store.selectedAgent] || store.selectedAgent;
  $('agent-summary').textContent = LiveProgress.current(agent);
  $('agent-steps').replaceChildren();
  const warning = LiveProgress.dataWarning(agent);
  if (warning) { const note = node('li', warning, 'data-prerequisite-warning'); note.dataset.state = 'failed'; $('agent-steps').append(note); }
  const orderedSteps = LiveProgress.ordered(agent);
  const labels = new Map(agent.plan || []);
  for (const [step, event] of orderedSteps) {
    if (agent.reused && !event.reused) continue;
    const internal = systemStep(event);
    const gap = event.status === 'limited' && !internal && step.startsWith('skill_step:');
    const state = event.status === 'limited' && !gap ? 'succeeded' : event.status;
    const item = node('li', progressMessage(step,event) || labels.get(step));
    item.dataset.state = state;
    item.dataset.step = step;
    item.dataset.started = event.status === 'running' ? event.time || '' : '';
    const duration = formatDuration(event.duration);
    const stepState = gap ? '资料不足' : (stateNames[state] || state);
    item.append(node('small', (step.startsWith('tool:') && event.status === 'waiting' ? '等待前置数据准备（完成后启动业务步骤）' : stepState) + (event.duration > 0 && duration ? ` · ${duration}` : '') + (event.attempt ? ` · 第${event.attempt}轮` : '')));
    if (step.startsWith('skill_step:') && ['running','retrying'].includes(event.status)) {
      const checks = LiveProgress.checks(agent, step, event);
      if (checks.length) item.append(node('p', '本步检查项：' + checks.join('；'), 'step-summary'));
    }
    if (step.startsWith('tool:') && event.parent_step) {
      item.classList.add('step-tool-call');
      const parentLabel = key => labels.get(key) || (key === 'report' ? '报告撰写' : key);
      item.append(node('small', '首次调用所属步骤：' + parentLabel(event.first_parent_step || event.parent_step)));
      if (event.first_parent_step && event.first_parent_step !== event.parent_step) item.append(node('small', '最近调用所属步骤：' + parentLabel(event.parent_step)));
      if (event.parameter_rejections) item.append(node('small',
          '参数校验拦截 ' + event.parameter_rejections + ' 次，未请求接口' + (event.status === 'succeeded' ? '，后续查询成功' : ''),
          'step-retry-note'));
      if (event.failed_attempts) item.append(node('small',
          '曾调用失败 ' + event.failed_attempts + ' 次' + (event.status === 'succeeded' ? '，后续查询成功' : ''),
          'step-retry-note'));
    }
    const focus = event.focus || agent.focus;
    if (step === 'analysis' && focus?.length) item.append(node('p', '本轮调查范围：' + focus.join('；'), 'step-summary'));
    if (agent.reused) item.append(node('small', '沿用原调查记录'));
    else if (event.time) item.append(node('small', '最近更新：' + new Date(event.time).toLocaleTimeString('zh-CN', {timeZone:'Asia/Shanghai',hour12:false})));
    if (!internal && event.summary) item.append(node('p', event.summary, 'step-summary'));
    if (event.evidence_refs?.length) {
      const refs = node('small', '证据引用：' + event.evidence_refs.join('、'));
      if (agent.phaseChecks?.[step]) {
        const detail = node('details', '');
        detail.append(node('summary', '查看阶段证据（' + event.evidence_refs.length + '）'));
        detail.append(refs);
        item.append(detail);
      } else item.append(refs);
    }
    const gaps = [...(event.missing_sources || []), ...(event.unavailable_refs || []).map(ref => ref.reference)].filter(Boolean);
    if (!internal && gaps.length) item.append(node('small', '缺失或未取得的来源：' + [...new Set(gaps)].join('、')));
    if (event.summary_origin === 'model_reported') item.append(node('small', '模型步骤结果摘要，需结合证据复核'));
    $('agent-steps').append(item);
  }
  if (!agent.steps.size) $('agent-steps').append(node('li', '收到执行事件后展示实际步骤'));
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

export function gatesReady() {
  if (store.pipelineStatus === 'succeeded') return true;
  const skills = [...store.agents].filter(([name]) => name !== 'system');
  return !['partial','cancelled','failed'].includes(store.pipelineStatus) && skills.length > 0 && skills.every(([,agent]) => ['succeeded','limited'].includes(agent.status));
}

export function renderGates() {
  const ready = gatesReady();
  const main = store.agents.get('due_diligence');
  const list = $('workflow-gates');
  const labels = {waiting:'待执行', running:'执行中', retrying:'修正中', succeeded:'已完成', limited:'资料不足', skipped:'已跳过', failed:'失败', cancelled:'已取消'};
  let finished = 0;
  // 以本次主引擎事件的覆盖关系为准，续跑缺少覆盖信息时使用后端计划。
  const byCheck = new Map();
  if (ready && main) {
    for (const [key, event] of main.steps) {
      if (!key.startsWith('skill_step:')) continue;
      const checks = event.covered_checks || event.audit?.covered_checks || main.phaseChecks?.[key] || [];
      for (const id of checks) byCheck.set(id, event);
    }
  }
  const items = gates.map(([title, description], index) => {
    const key = 'skill_step:' + index;
    const direct = main?.steps.get(key);
    const event = ready ? direct || byCheck.get(key) : null;
    const internal = event?.status === 'limited' && systemStep(event);
    const status = internal ? 'succeeded' : event?.status || 'waiting';
    if (['succeeded','limited','skipped','failed','cancelled'].includes(status)) finished++;
    const item = node('li');
    item.dataset.state = status;
    const summary = internal || !direct ? description : event?.summary || event?.audit?.summary || description;
    const detail = node('p', summary);
    detail.title = summary;
    item.append(node('span', index, 'gate-index'), node('strong', title), node('span', ready ? labels[status] || status : '待汇总', 'gate-status'), detail);
    return item;
  });
  list.replaceChildren(...items);
  $('gate-count').textContent = ready
    ? (main?.mode === 'offline' ? '模拟 · ' : '') + finished + ' / ' + gates.length
    : ['failed','partial','cancelled'].includes(store.pipelineStatus) ? '流水线未完成' : '等待全部智能体完成';
}

// 日志是完整审计事件的展示投影：开始/结束更新同一行，保留首次出现顺序。
export function auditLogRows(events) {
  const rows = [], current = new Map();
  const terminal = new Set(['succeeded','failed','cancelled','skipped','limited']);
  for (const event of events) {
    const audit = event.audit;
    if (!audit) continue;
    const step = audit.step || event.step;
    if (!step) { rows.push(event); continue; }
    const key = JSON.stringify([event.agent || audit.agent, step, audit.parent_step || event.parent_step || '', audit.attempt || event.attempt || '']);
    const index = current.get(key), previous = index === undefined ? null : rows[index];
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

export function renderExecutionLog() {
  const log = $('execution-log');
  const ready = gatesReady();
  const rows = auditLogRows(store.auditEvents).filter(({agent, step, audit}) => {
    const key = audit.step || step || '';
    return audit.persistence === 'failed' || ['failed','cancelled'].includes(audit.status)
      || audit.summary_origin === 'system_limited' || (audit.status === 'succeeded' && audit.normalized_fields?.length)
      || ['agent','job'].includes(key) || audit.category === '智能体生命周期'
      || (key === 'report' && audit.status === 'succeeded')
      || (ready && agent === 'due_diligence' && key.startsWith('skill_step:') && ['succeeded','limited'].includes(audit.status));
  }).sort((a,b) => b.id - a.id).slice(0, 20);
  const entries = rows.map(({agent, step, audit, time, reused}) => {
    const entry = node('div', undefined, 'log-entry');
    const lost = audit.persistence === 'failed';
    entry.dataset.state = lost ? 'failed' : audit.failure_category === 'parameter_validation' ? 'limited' : audit.status === 'limited' ? 'succeeded' : audit.status;
    const action = progressMessage(audit.step || step, {...audit, reused:reused || audit.reused, message:audit.action});
    const text = lost ? '审计文件写入失败，请及时导出' : action || stateNames[entry.dataset.state];
    entry.append(node('time', new Date(audit.time || time).toLocaleTimeString('zh-CN', {timeZone:'Asia/Shanghai',hour12:false})),
      node('span', (store.agentNames[agent] || agent) + ' · ' + text));
    return entry;
  });
  log.replaceChildren(...(entries.length ? entries : [node('p', '等待关键执行事件', 'live-note')]));
}

export function applyEvent(event, replay = false) {
  if (event.id <= store.eventCursor) return;
  store.eventCursor = event.id;
  if (event.audit) store.auditEvents.push(event);
  // 模型请求审计只进入完整审计日志，不当作业务步骤渲染到智能体步骤列表。
  if (typeof event.step === 'string' && event.step.startsWith('model:')) {
    if (!replay) renderExecutionLog();
    return;
  }
  const agent = ensureAgent(event.agent);
  if (event.step === 'agent' || !['succeeded','limited','failed','cancelled'].includes(agent.status)) agent.message = event.message;
  if (event.step === 'agent') {
    if (event.status === 'running') agent.startedAt = Date.parse(event.time);
    agent.reused = !!event.reused;
    agent.status = event.status; agent.duration = event.duration;
    agent.endedAt = ['succeeded','limited','failed','cancelled'].includes(event.status) ? Date.parse(event.time) : null;
    if (['succeeded','limited','failed','cancelled'].includes(event.status)) {
      for (const [key, value] of agent.steps) {
        if (['waiting','running','retrying'].includes(value.status)) agent.steps.set(key, {...value, status: value.status === 'waiting' ? 'skipped' : 'cancelled'});
      }
    }
  } else agent.steps.set(event.step, LiveProgress.merge(agent, event));
  if (event.step === 'job') store.pipelineStatus = event.status;
  if (!replay) {
    renderExecutionLog();
    renderAgents();
    if (event.step === 'agent' || event.step === 'job' || event.agent === 'due_diligence') renderGates();
  }
  if (event.step === 'job' && ['succeeded','failed','limited','partial','cancelled'].includes(event.status)) {
    stopLiveStream(); setConnection('finished'); store.jobEnded = Date.parse(event.time);
    if (!replay) store.poll();
  }
}

// 每轮取出所有上游已排好的节点。同层沿用后端注册顺序，不改变报告标签或调度。
function pipelineOrder(nodes) {
  const ordered = [], placed = new Set();
  let remaining = nodes;
  while (remaining.length) {
    const ready = remaining.filter(n => (n.upstream || []).every(key => placed.has(key)));
    if (!ready.length) return ordered.concat(remaining); // 历史任务可能缺少上游元数据
    ordered.push(...ready);
    for (const n of ready) placed.add(n.key);
    remaining = remaining.filter(n => !placed.has(n.key));
  }
  return ordered;
}

export function configureWorkflow(job) {
  store.pipelineStatus = job.status || 'running';
  store.rerunAvailable = ['succeeded','limited'].includes(job.status) && !!job.can_resume && job.mode === 'agentscope';
  for (const meta of job.nodes || []) {
    store.agentNames[meta.key] = meta.label;
    const agent = ensureAgent(meta.key); agent.mode = job.mode; agent.dependencies = meta.upstream; agent.focus = meta.focus || []; agent.stepDetails = meta.step_details || {}; agent.phaseChecks = meta.phase_checks || {};
  }
  if (job.nodes?.length) {
    const nodes = pipelineOrder(job.nodes);
    if (!nodes.some(item => item.key === store.selectedAgent)) store.selectedAgent = nodes[0].key;
    const ordered = nodes.map(meta => [meta.key, ensureAgent(meta.key)]);
    const system = store.agents.get('system'); store.agents.clear();
    for (const [name, agent] of ordered) store.agents.set(name, agent);
    if (system) store.agents.set('system', system);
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
