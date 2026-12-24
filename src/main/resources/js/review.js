// 阶段三：复核与报告。导航只切换只读结果展示，不触发审批或重跑。
import { $, store, node, showState, setPhase, deliveredJob } from './state.js';

const REPORT_IDS = ['report-stage-back','report-actions','all-downloads','report-preview','report-tabs','report-empty'];

function reportViewUrl(url) {
  return url && !url.endsWith('/view') ? url + '/view' : url;
}

export function resetCompletedViews() {
  delete $('live-workspace').dataset.overview;
  store.completedJob = null;
  store.reportJob = null;
  store.selectedReport = '';
  closeCompletionDialog();
  for (const id of ['execution-complete-actions', ...REPORT_IDS]) $(id).hidden = true;
  $('report-preview').removeAttribute('src');
}

export function renderDownloads(job) {
  const container = $('all-downloads'); container.replaceChildren(); container.hidden = false;
  for (const [key, url] of Object.entries(job.reports || {})) {
    if (['html','financial','related_party'].includes(key)) continue;
    const link = node('a', '下载' + (store.agentNames[key] || key) + ' PDF'); link.href = job.pdf_reports?.[key] || `/api/jobs/${job.id}/pdf/${key}`; link.download = key + '.pdf'; container.append(link);
  }
}

function reportSources(job) {
  const sources = new Map();
  if (job.reports?.html) sources.set('merged', {label:'合并报告', url:job.reports.html, html:true});
  for (const meta of job.nodes || []) {
    // 已交付时优先最终报告，运行中才用即时报告；两者不会同时作为同一技能的入口竞争。
    const url = job.reports?.[meta.key] || job.live_reports?.[meta.key] || job.drafts?.[meta.key];
    if (!url) continue;
    sources.set(meta.key, {label:meta.label || store.agentNames?.[meta.key] || meta.key, url, html:false});
  }
  return sources;
}

function renderReportPicker(job) {
  const tabs = $('report-tabs');
  tabs.replaceChildren();
  const sources = reportSources(job);
  const selected = sources.has(store.selectedReport) ? store.selectedReport
    : sources.has('merged') ? 'merged' : sources.keys().next().value || '';
  store.selectedReport = selected;
  for (const [key, meta] of sources) {
    const tab = node('button', meta.label, 'report-tab' + (key === selected ? ' active' : ''));
    tab.type = 'button';
    tab.dataset.reportKey = key;
    tab.addEventListener('click', () => { store.selectedReport = key; renderReportPicker(job); });
    tabs.append(tab);
  }
  for (const meta of job.nodes || []) {
    if (sources.has(meta.key)) continue;
    const label = meta.label || store.agentNames?.[meta.key] || meta.key;
    tabs.append(node('span', label + ' · 还未生成', 'report-tab pending'));
  }
  const preview = $('report-preview'), empty = $('report-empty');
  if (!selected) {
    preview.hidden = true;
    preview.removeAttribute('src');
    empty.hidden = false;
    return;
  }
  empty.hidden = true;
  const source = sources.get(selected);
  const target = source.html ? source.url : reportViewUrl(source.url);
  preview.hidden = false;
  if (preview.getAttribute('src') !== target) preview.src = target;
}

/** 运行中或已完成都可进入报告阶段；未完成的技能只显示“还未生成”。 */
export function showReportStage(job) {
  if (!job) return;
  if (store.activeJob && job.id !== store.activeJob && job.id !== store.completedJob?.id) return;
  const delivered = deliveredJob(job);
  store.reportJob = job;
  setPhase('report');
  $('empty-state').hidden = true;
  $('job-state').hidden = true;
  $('live-workspace').hidden = true;
  $('execution-complete-actions').hidden = true;
  $('redline-review').hidden = true;
  $('report-stage-back').hidden = false;
  $('report-tabs').hidden = false;
  $('report-actions').hidden = !delivered;
  $('all-downloads').hidden = !delivered;
  $('report-back-to-review').textContent = delivered ? '← 返回红线复核' : '← 返回执行中';
  $('status-badge').textContent = delivered
    ? (job.mode === 'offline' ? '预览完成' : '执行完成') : '进行中';
  if (delivered) {
    renderDownloads(job);
    $('open-report').href = job.reports.html;
    $('merged-download').href = job.pdf_reports?.all || `/api/jobs/${job.id}/pdf/all`;
    $('financial-download').href = job.pdf_reports?.financial || `/api/jobs/${job.id}/pdf/financial`;
    $('related-download').href = job.pdf_reports?.related_party || `/api/jobs/${job.id}/pdf/related_party`;
  }
  renderReportPicker(job);
}

/** 从报告阶段回到流水线；已完成任务的红线复核入口保持原样。 */
export function leaveReportPhase() {
  const job = store.reportJob || store.completedJob;
  store.selectedReport = '';
  setPhase('execution');
  for (const id of REPORT_IDS) $(id).hidden = true;
  $('report-preview').removeAttribute('src');
  $('live-workspace').hidden = false;
  if (job && deliveredJob(job)) showCompletedPhase('execution');
}

export function showCompletedPhase(phase) {
  if (!store.completedJob || !deliveredJob(store.completedJob)) return;
  const job = store.completedJob;
  if (phase === 'report') { showReportStage(job); return; }
  setPhase(phase);
  const workspace = $('live-workspace');
  workspace.hidden = phase !== 'execution';
  workspace.dataset.overview = phase === 'execution' && job.mode !== 'offline' &&
    job.reports?.html && job.reports?.due_diligence ? 'true' : 'false';
  $('execution-complete-actions').hidden = phase !== 'execution';
  $('redline-review').hidden = phase !== 'review';
  for (const id of REPORT_IDS) $(id).hidden = true;
  $('status-badge').textContent = job.mode === 'offline' ? '预览完成' : '执行完成';
  if (phase === 'review') {
    renderRedlineReview(job);
    showState('红线复核 · 结果展示', '请查看各项判断、资料缺口和原文依据；下一步仅切换到报告展示，不代表审批通过。', 'succeeded');
  } else {
    $('job-state').hidden = true;
  }
}

export function navigateCompleted(phase) {
  showCompletedPhase(phase);
  globalThis.scrollTo?.({top:0,behavior:'auto'});
}

// 完成提示只对本次会话亲眼看到运行、随后成功且尚未提示过的任务弹出一次。
export function maybePromptCompletion(job) {
  if (!job || job.status !== 'succeeded' || job.mode === 'offline') return;
  if (!store.observedRunningJobs.has(job.id) || store.completionPrompted.has(job.id)) return;
  if (document.body.classList.contains?.('is-completion-prompted')) return;
  store.completionPrompted.add(job.id);
  openCompletionDialog(job);
}

export function openCompletionDialog(job) {
  const reports = Object.keys(job.reports || {}).filter(key => key !== 'html').length;
  const start = job.started_at ? Date.parse(job.started_at) : NaN;
  const end = job.finished_at ? Date.parse(job.finished_at) : NaN;
  const elapsed = Number.isFinite(start) && Number.isFinite(end) && end >= start
    ? `${((end - start) / 1000).toFixed(1)}秒` : '—';
  $('completion-title').textContent = '报告已生成';
  $('completion-message').textContent = job.single_agent
    ? `仅重新调查了「${store.agentNames[job.single_agent]}」。其他报告沿用原稿，下游结论未自动更新，请结合新报告复核。`
    : '本次智能体调查已完成，报告与审计留痕已归档。下一步仅切换展示页面，不代表授信审批。';
  const meta = $('completion-meta'); meta.replaceChildren();
  for (const [label, value] of [['调查企业', job.summary?.company_name || job.summary?.company_id || '企业调查'], ['技能报告', `${reports} 份`], ['调查用时', elapsed], ['调查编号', job.id]]) {
    const cell = node('div'); cell.append(node('dt', label), node('dd', value)); meta.append(cell);
  }
  document.body.classList.add('is-completion-prompted');
  $('completion-dialog').hidden = false;
  $('completion-to-review').focus?.();
}

export function closeCompletionDialog() {
  $('completion-dialog').hidden = true;
  document.body.classList.remove('is-completion-prompted');
}

export function renderRedlineReview(job) {
  const review = job.redline_review;
  const provided = Array.isArray(review?.items) && review.items.length > 0 ? review.items : Array.from({length:7},(_,i)=>({code:'D'+(i+1),title:'红线 D'+(i+1),status:'pending',reason:'服务未提供本项展示数据，当前保持待核实。'}));
  const items = provided.map(item=>({...item,status:job.mode === 'offline' || !['triggered','pending','clear'].includes(item.status) ? 'pending' : item.status}));
  const counts = {triggered:0,pending:0,clear:0};for (const item of items) counts[item.status]++;
  $('redline-counts').textContent = `提示触发 ${counts.triggered} 项 · 待核实 ${counts.pending} 项 · 未触发 ${counts.clear} 项`;
  $('redline-notice').textContent = review?.notice || '仅展示已有调查结果；缺少明确结果的项目保持待核实，不代表人工审批。';
  $('redline-alert').hidden = counts.triggered === 0;
  $('redline-alert').textContent = counts.triggered ? '复核结果提示红线触发：须在报告摘要中红色警示，并建议暂停授信，待核实后重新评估。' : '';
  $('redline-task-reference').textContent = '调查编号：' + job.id;
  const labels={triggered:'提示触发',pending:'待核实',clear:'未触发'};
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
    if(item.missing_evidence?.length)details.append(node('p','待核实依据：'+item.missing_evidence.join('、'),'redline-basis'));
    for(const evidence of item.evidence || [])details.append(node('blockquote',(evidence.source || '报告原文')+'：'+evidence.excerpt,'redline-evidence'));
    card.append(details);
    cards.append(card);
  }
}
