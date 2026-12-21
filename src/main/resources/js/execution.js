// 阶段二：提交、状态轮询、SSE 订阅与断点续跑。所有状态变更经 store 汇聚，再统一触发渲染。
import { $, store, node, remember, busy, showState, setPhase, setConnection, stopLiveStream, deliveredJob } from './state.js';
import { request } from './api.js';
import { configureWorkflow, applyEvent } from './progress.js';
import { showCompletedPhase, showReportStage, maybePromptCompletion, resetCompletedViews } from './review.js';

store.poll = () => poll();
store.controlJob = (...args) => controlJob(...args);

export async function poll() {
  clearTimeout(store.pollTimer);
  if (!store.activeJob) return;
  $('retry-status').hidden = true;
  const requestedJob = store.activeJob;
  try {
    const job = await request(`/api/jobs/${requestedJob}`);
    if (store.activeJob !== requestedJob) return;
    if (job.started_at && !store.jobStarted) store.jobStarted = Date.parse(job.started_at);
    if (job.finished_at) store.jobEnded = Date.parse(job.finished_at);
    if (job.single_agent && store.reportJob?.id !== job.id) store.selectedAgent = job.single_agent;
    configureWorkflow(job);
    store.reportJob = job;
    if (store.displayedStage === 'report' && !deliveredJob(job)) showReportStage(job);
    renderRecovery(job);
    if (job.audit_url) { $('audit-download').href = job.audit_url; $('audit-download').hidden = false; }
    document.title = (job.summary?.company_name || '企业调查') + ' · 尽调工作台';
    $('job-reference').textContent = job.single_agent
      ? `仅重跑「${store.agentNames[job.single_agent]}」 · 其余报告沿用原稿 · 调查编号：${job.id}`
      : `调查编号：${job.id}`;
    // 状态轮询与事件流是两条独立通道；任一通道先发现终态，都要收敛连接并停止重试。
    if (['succeeded','failed','limited','partial','cancelled'].includes(job.status)) {
      stopLiveStream();
      setConnection('finished');
    }
    if (deliveredJob(job)) {
      // 用户正在逐份看报告时，任务恰好完成不应把页面踢回执行页。
      if ((!store.completedJob || store.completedJob.id !== job.id) && store.displayedStage !== 'report')
        store.displayedStage = 'execution';
      store.completedJob = job;
      busy(false);
      showCompletedPhase(['review','report'].includes(store.displayedStage) ? store.displayedStage : 'execution');
      maybePromptCompletion(job);
    } else if (['failed','limited','partial','cancelled'].includes(job.status)) {
      const title = {failed:'调查未完成',partial:'部分完成',limited:'调查未完成',cancelled:'已停止'}[job.status];
      showState(title, job.error, 'failed');
      $('status-badge').textContent = title;
      busy(false);
    } else {
      if (job.status === 'queued' || job.status === 'running') store.observedRunningJobs.add(requestedJob);
      $('job-state').hidden = true;
      $('status-badge').textContent = '进行中';
      busy(true);
      if (store.loadingJob !== requestedJob) store.pollTimer = setTimeout(poll, 1800);
    }
    return job;
  } catch (error) {
    if (store.activeJob !== requestedJob) return null;
    showState('暂时无法获取进度', `${error.message} 如果任务已提交，请先重新检查进度，避免重复调查。`, 'failed');
    $('status-badge').textContent = '连接中断';
    $('retry-status').hidden = false;
    busy(false);
    if (error.status === 404) store.eventSource?.close();
    return null;
  }
}

export function renderRecovery(job) {
  const area = $('job-recovery');
  area.hidden = deliveredJob(job) || (!job.can_resume && !Object.keys(job.drafts || {}).length);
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

export async function controlJob(id,action,body,button) {
  if (!id || store.activeJob!==id || button.disabled) return;
  button.disabled=true;
  try {
    const result=await request('/api/jobs/'+id+'/'+action,{
      method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
    });
    if (id!==store.activeJob) return;
    if (action==='cancel') { await poll(); return; }
    remember(result.id);
    window.location.assign('/workbench/'+result.id);
  } catch (error) {
    if (store.activeJob===id) showState('操作未完成',error.message,'failed');
  } finally { button.disabled=false; }
}

export async function loadInvestigation(id) {
  if (!id) return;
  store.loadingJob = id; store.readyJob = null;
  clearTimeout(store.pollTimer); stopLiveStream();
  resetCompletedViews();
  $('job-recovery').hidden = true; $('stop-job').hidden = true;
  // 进入调查执行即隐藏录入引导：首页提交路径没有服务端注入的 task-workbench 类，
  // 轮询运行中分支也不会调用 showState()，这里显式处理避免空状态与实时工作区叠加。
  $('empty-state').hidden = true;
  store.selectedAgent = 'industry'; store.eventCursor = 0; store.agents.clear(); store.auditEvents.length = 0;
  $('agent-list').replaceChildren(); $('agent-steps').replaceChildren(); $('execution-log').replaceChildren();
  store.jobStarted = null; store.jobEnded = null;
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
    if (store.activeJob !== id) return;
    if (!initial) throw new Error('任务信息暂时无法读取，请重新检查进度。');
    $('investigation-loading-message').textContent = ['succeeded','failed','limited','partial','cancelled'].includes(initial.status)
      ? '正在恢复已有调查记录，不会重新启动调查。' : '正在加载本次调查的执行记录。';
    const history = await request(`/api/jobs/${id}/events?history=1`);
    if (store.activeJob !== id) return;
    for (const event of history.events || []) applyEvent(event, true);
    store.eventCursor = Math.max(store.eventCursor, history.cursor || 0);
    // 取数期间任务可能刚好结束，回放后重新核对状态再展示。
    const current = await poll();
    if (store.activeJob !== id) return;
    if (!current) throw new Error('任务状态暂时无法核对，请重新检查进度。');
    store.readyJob = id;
    $('live-workspace').hidden = false;
    if (['succeeded','failed','limited','partial','cancelled'].includes(current.status)) {
      setConnection('finished');
    } else {
      connectEvents(id);
      store.pollTimer = setTimeout(poll, 1800);
    }
  } catch (error) {
    if (store.activeJob !== id) return;
    store.eventSource?.close();
    $('live-workspace').hidden = true;
    $('execution-complete-actions').hidden = true;
    showState('调查记录加载失败', error.message, 'failed');
    $('status-badge').textContent = '加载失败';
    $('retry-status').hidden = false;
    busy(false);
  } finally {
    if (store.activeJob === id && store.loadingJob === id) {
      store.loadingJob = null;
      delete document.body.dataset.loadingInvestigation;
      $('investigation-loading').hidden = true;
    }
  }
}

export function connectEvents(id) {
  stopLiveStream();
  const generation = store.streamGeneration;
  store.reconnectAttempt = 0;
  setPhase('execution');
  setConnection('connecting');
  document.body.classList.add('is-investigating'); $('live-workspace').hidden = false;
  const source = new EventSource(`/api/jobs/${id}/events?after=${store.eventCursor}`);
  store.eventSource = source;
  source.onopen = () => {
    if (id !== store.activeJob || generation !== store.streamGeneration) return;
    store.reconnectAttempt = 0;
    clearTimeout(store.recoveryTimer);
    setConnection('connected');
  };
  source.onmessage = message => {
    if (id !== store.activeJob || generation !== store.streamGeneration) return;
    let event; try { event = JSON.parse(message.data); } catch (_) { return; }
    applyEvent(event);
  };
  source.onerror = () => {
    if (id !== store.activeJob || generation !== store.streamGeneration) return;
    source.close();
    setConnection('retrying');
    $('job-message').textContent = '实时连接暂时中断，正在补齐进度；后台调查继续执行，无需重复提交。';
    scheduleRecovery(id, generation);
  };
}

export function scheduleRecovery(id, generation, immediate = false) {
  clearTimeout(store.recoveryTimer);
  if (id !== store.activeJob || generation !== store.streamGeneration) return;
  const wait = immediate ? 0 : Math.min(15000, 1000 * Math.pow(2, store.reconnectAttempt++));
  store.recoveryTimer = setTimeout(() => {
    if (id !== store.activeJob || generation !== store.streamGeneration) return;
    (async () => {
      try {
        // 先回放断线期间的审计事件，再按最新游标重建订阅，避免重复或遗漏。
        const history = await request(`/api/jobs/${id}/events?history=1`);
        if (id !== store.activeJob || generation !== store.streamGeneration) return;
        for (const event of history.events || []) applyEvent(event, true);
        store.eventCursor = Math.max(store.eventCursor, history.cursor || 0);
        const current = await poll();
        if (id !== store.activeJob || generation !== store.streamGeneration) return;
        if (current && ['succeeded','failed','limited','partial','cancelled'].includes(current.status)) return;
        store.reconnectAttempt = 0;
        connectEvents(id);
      } catch (_) {
        if (id === store.activeJob && generation === store.streamGeneration) {
          setConnection('retrying');
          scheduleRecovery(id, generation);
        }
      }
    })();
  }, wait);
}
