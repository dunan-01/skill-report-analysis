const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const source = require('./load-modules').load();
// The fake DOM creates missing elements on demand, so verify the shipped markup too.
const root = '../../main/resources';
assert.equal(fs.existsSync(path.join(__dirname, root, 'web')), false, 'duplicate web/ resource copy must stay removed');
const html = fs.readFileSync(path.join(__dirname, root, 'index.html'), 'utf8');
for (const phase of ['input', 'execution', 'review', 'report']) {
  assert.equal(html.split(`id="phase-${phase}"`).length - 1, 1, `${root}: expected one phase-${phase}`);
}
assert.equal(html.split('id="library-page"').length - 1, 1, `${root}: expected one library-page`);
assert.equal(html.split('id="library-open"').length - 1, 1, `${root}: expected one library-open entry`);
assert.equal(fs.readFileSync(path.join(__dirname, root, 'app.js'), 'utf8').includes("from './js/state.js'"), true, 'entry imports shared state module');
const JOB_A = 'a'.repeat(32), JOB_B = 'b'.repeat(32);

class Element {
  constructor(id) {
    this.id = id; this.children = []; this.dataset = {}; this.textContent = ''; this.value = 'selected';
    this.hidden = true; this.listeners = new Map(); this.attributes = new Map(); this.className = '';
    this.scrollHeight = 0; this.scrollTop = 0; this.clientHeight = 0;
    this.classList = {add(){}, remove(){}, toggle(){}};
  }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children = children; }
  setAttribute(name, value) { this.attributes.set(name, value); this[name] = value; }
  getAttribute(name) { return this.attributes.has(name) ? this.attributes.get(name) : null; }
  removeAttribute(name) { this.attributes.delete(name); delete this[name]; }
  addEventListener(type, handler) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(handler);
  }
  dispatch(type, event = {}) { for (const handler of this.listeners.get(type) || []) handler(event); }
  reportValidity() { return true; }
  querySelectorAll() { return []; }
  querySelector() { return null; }
}
const json = value => ({ok: true, status: 200, json: async () => value});
const deferred = () => { let resolve, reject; const promise = new Promise((ok, fail) => { resolve = ok; reject = fail; }); return {promise, resolve, reject}; };
const tick = async () => { for (let i = 0; i < 12; i++) await new Promise(resolve => setImmediate(resolve)); };
const event = (id, step = 'skill_step:0', status = 'running', agent = 'industry') =>
  ({id, agent, step, status, message: '步骤更新', time: '2026-12-16T10:00:00+08:00'});
function snapshot(id, status) {
  const done = status === 'succeeded';
  return {id, status, mode: 'agentscope', started_at: '2026-12-16T10:00:00+08:00',
    ...(done ? {finished_at: '2026-12-16T10:01:00+08:00', reports: {html: '/reports/html'}, pdf_reports: {}} : {}),
    summary: {company_name: '异步验证企业', report_period: '2025', scenario: '贷前尽调'},
    nodes: [{key: 'industry', label: '行业分析', upstream: [], focus: [], step_details: {}}],
    workflow: {industry: [['skill_step:0', '步骤0：数据确认']]}};
}

function harness({post, status, history, resume}) {
  const elements = new Map(), streams = [], requests = [], timers = new Map();
  let timerSeq = 0;
  const document = {
    body: new Element('body'),
    createElement: () => new Element('created'),
    getElementById(id) { if (!elements.has(id)) elements.set(id, new Element(id)); return elements.get(id); }
  };
  const context = {
    document,
    sessionStorage: {getItem: () => null, setItem(){}, removeItem(){}},
    setInterval: () => 0,
    setTimeout(fn, ms) { const id = ++timerSeq; timers.set(id, {fn, ms}); return id; },
    clearTimeout(id) { timers.delete(id); },
    AbortSignal: {timeout: () => undefined},
    EventSource: class {
      constructor(url) { this.url = url; this.closed = false; streams.push(this); }
      close() { this.closed = true; }
    },
    FormData: class {
      constructor() { this.rows = [['company_id', 'DEMO001']]; }
      [Symbol.iterator]() { return this.rows[Symbol.iterator](); }
    },
    fetch: async (url, options) => {
      requests.push([url, options]);
      if (url === '/api/jobs' && options?.method === 'POST') return await post(url, options);
      if (url.endsWith('?history=1')) return await history(url);
      if (/^\/api\/jobs\/[0-9a-f]{32}$/.test(url)) return await status(url);
      if (resume && /^\/api\/jobs\/[0-9a-f]{32}\/resume$/.test(url) && options?.method === 'POST') return await resume(url, options);
      throw new Error('unexpected request: ' + url);
    },
    window: {confirm: () => true, location: {href: '', assign(url) { this.href = url; }}},
    Date, console
  };
  vm.createContext(context);
  vm.runInContext(source, context);
  return {
    context, document, streams, requests, timers,
    el: id => document.getElementById(id),
    run: code => vm.runInContext(code, context),
    fireTimer(ms) {
      const entry = [...timers.entries()].find(([, timer]) => timer.ms === ms);
      assert.ok(entry, 'expected a ' + ms + 'ms recovery timer');
      timers.delete(entry[0]);
      return entry[1].fn();
    },
    flush: tick
  };
}

async function submitEntersExecutionImmediately() {
  const gate = deferred();
  let statusCalls = 0;
  const h = harness({
    post: async () => json({id: JOB_A, status: 'queued', reused: false}),
    status: async () => { statusCalls++; return statusCalls === 1 ? gate.promise : json(snapshot(JOB_A, 'running')); },
    history: async () => json({events: [], cursor: 0})
  });
  h.el('investigation-form').dispatch('submit', {preventDefault(){}});
  assert.equal(h.el('start-button').textContent, '调查进行中…');
  await tick();
  assert.equal(h.el('form-error').hidden, true);
  assert.equal(h.run('activeJob'), JOB_A);
  assert.equal(h.run('displayedStage'), 'execution', '202 response switches to execution without awaiting metadata');
  assert.equal(h.el('investigation-loading').hidden, false, 'skeleton stays while metadata is still loading');
  gate.resolve(json(snapshot(JOB_A, 'running')));
  await h.flush();
  assert.equal(h.el('investigation-loading').hidden, true);
  assert.equal(h.el('live-workspace').hidden, false);
  assert.equal(h.streams.length, 1, 'live subscription starts after the async load');

  // A later load failure belongs to the execution page, not the submission form.
  const failing = harness({
    post: async () => json({id: JOB_A, status: 'queued', reused: false}),
    status: async () => json(snapshot(JOB_A, 'running')),
    history: async () => { throw new Error('network down'); }
  });
  failing.el('investigation-form').dispatch('submit', {preventDefault(){}});
  await failing.flush();
  assert.equal(failing.el('job-title').textContent, '调查记录加载失败');
  assert.equal(failing.el('form-error').hidden, true, 'form error is reserved for submission failures');
  console.log('PASS 202 submission switches to execution immediately; load failures stay on execution page');
}

async function reconnectFillsGapThenResubscribes() {
  let historyCalls = 0;
  const h = harness({
    post: async () => json({}),
    status: async () => json(snapshot(JOB_A, 'running')),
    history: async () => { historyCalls++; return historyCalls === 1
      ? json({events: [event(1), event(2)], cursor: 2})
      : json({events: [event(3)], cursor: 3}); }
  });
  await h.run(`activeJob='${JOB_A}';loadInvestigation(activeJob)`);
  assert.equal(h.streams.length, 1);
  assert.equal(h.streams[0].url, `/api/jobs/${JOB_A}/events?after=2`);
  h.streams[0].onopen();
  assert.equal(h.el('event-connection').dataset.state, 'connected');

  h.streams[0].onerror();
  assert.equal(h.el('event-connection').dataset.state, 'retrying');
  assert.ok(h.el('job-message').textContent.includes('补齐进度'));
  assert.equal(h.streams[0].closed, true, 'manual recovery takes over from native retry');
  await h.fireTimer(1000);
  await h.flush();
  assert.equal(historyCalls, 2, 'recovery replays missed events before resubscribing');
  assert.equal(h.run('eventCursor'), 3);
  assert.equal(h.streams.length, 2);
  assert.equal(h.streams[1].url, `/api/jobs/${JOB_A}/events?after=3`, 'new stream starts from the refreshed cursor');
  h.streams[1].onopen();
  assert.equal(h.el('event-connection').dataset.state, 'connected');
  assert.equal(h.el('agent-steps').children.some(child => child.dataset.step === 'skill_step:0'), true);
  h.streams[1].onerror();
  await h.fireTimer(1000);
  await h.flush();
  assert.equal(historyCalls, 3, 'a second disconnect still replays history');
  assert.equal(h.streams.length, 3);
  console.log('PASS SSE failure replays history, advances cursor, then resubscribes with backoff');
}

async function terminalStateConvergesBothChannels() {
  let state = 'running';
  const h = harness({
    post: async () => json({}),
    status: async () => json(snapshot(JOB_A, state)),
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB_A}';loadInvestigation(activeJob)`);
  assert.equal(h.streams.length, 1);
  state = 'succeeded';
  await h.run('poll()');
  assert.equal(h.streams[0].closed, true, 'status poll closes a finished stream');
  assert.equal(h.el('event-connection').dataset.state, 'finished');
  assert.equal(h.el('execution-complete-actions').hidden, false);

  const byEvent = harness({
    post: async () => json({}),
    status: async () => json(snapshot(JOB_B, 'running')),
    history: async () => json({events: [], cursor: 0})
  });
  await byEvent.run(`activeJob='${JOB_B}';loadInvestigation(activeJob)`);
  byEvent.streams[0].onmessage({data: JSON.stringify(event(9, 'job', 'succeeded', 'system'))});
  assert.equal(byEvent.streams[0].closed, true, 'terminal SSE event closes the stream without waiting for poll');
  assert.equal(byEvent.el('event-connection').dataset.state, 'finished');
  console.log('PASS terminal status from poll or SSE closes stream and converges connection state');
}

async function switchingJobsInvalidatesStaleRecovery() {
  const h = harness({
    post: async () => json({}),
    status: async () => json(snapshot(JOB_A, 'running')),
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB_A}';loadInvestigation(activeJob)`);
  h.streams[0].onerror();
  const stale = [...h.timers.entries()].find(([, timer]) => timer.ms === 1000);
  assert.ok(stale, 'a recovery timer was scheduled for the old task');
  await h.run(`activeJob='${JOB_B}';loadInvestigation(activeJob)`);
  assert.equal(h.timers.has(stale[0]), false, 'opening another task cancels old recovery');
  for (const [id, timer] of [...h.timers]) { h.timers.delete(id); await timer.fn(); }
  await h.flush();
  assert.equal(h.streams.length, 2, 'only one stream per opened task; no stale reconnect');
  assert.equal(h.streams[0].closed, true);
  assert.equal(h.streams[1].closed, false);
  console.log('PASS task switch invalidates stale reconnect callbacks and timers');
}

async function unfinishedJobsStayReviewOnly() {
  for (const state of ['limited','partial','cancelled','failed']) {
    const job = {...snapshot(JOB_A,state),can_resume:true,error:'需要复核',
      drafts:state==='partial'?{industry:'/draft'}:{}};
    const h = harness({status:async()=>json(job),history:async()=>json({events:[],cursor:0})});
    await h.run(`activeJob='${JOB_A}';loadInvestigation(activeJob)`);
    assert.equal(h.streams.length,0);
    assert.equal(h.el('job-recovery').hidden,false);
    assert.equal(h.el('job-recovery').children.length,state==='partial'?3:2);
    assert.equal(h.run('completedJob'),null);
    assert.equal(h.el('completion-dialog').hidden,true);
  }
  console.log('PASS restricted and stopped tasks offer recovery without final delivery');
}


async function limitedAgentsStillDeliverReports() {
  const job = {...snapshot(JOB_A, 'succeeded'), status: 'limited', can_resume: true, drafts: {industry: '/draft'}};
  const limitedEvent = {id: 1, agent: 'industry', step: 'agent', status: 'limited', message: '受限稿已交接，须人工复核', duration: 125, time: '2026-12-16T10:00:10+08:00'};
  let resumed = null;
  const h = harness({
    status: async () => json(job),
    history: async () => json({events: [limitedEvent], cursor: 1}),
    resume: async (url, options) => { resumed = [url, JSON.parse(options.body)]; return json({id: JOB_B}); }
  });
  await h.run(`activeJob='${JOB_A}';loadInvestigation(activeJob)`);
  await h.flush();
  assert.equal(h.el('job-recovery').hidden, true, 'limited job with reports is delivered as completed');
  assert.ok(h.run('completedJob'), 'completed state keeps the report phase reachable');
  assert.equal(h.el('status-badge').textContent, '执行完成');
  assert.equal(h.el('execution-complete-actions').hidden, false);
  const rows = h.el('agent-list').children;
  assert.equal(rows.length, 1);
  assert.equal(rows[0].className, 'agent-row');
  const [card, rerun] = rows[0].children;
  assert.equal(rerun.textContent, '重新调查');
  assert.equal(card.dataset.state, 'succeeded', 'delivered reports use the completed style');
  assert.equal(card.children[1].textContent, '已完成 · 2分5秒');
  rerun.dispatch('click', {stopPropagation(){}});
  await h.flush();
  assert.equal(resumed[0], `/api/jobs/${JOB_A}/resume`);
  assert.deepEqual(resumed[1], {agent: 'industry'});
  assert.equal(h.context.window.location.href, '/workbench/' + JOB_B);
  console.log('PASS completed delivery label, reports stay reachable, per-agent rerun creates resume job');
}

async function singleAgentSelection() {
  const job = {...snapshot(JOB_B,'running'),single_agent:'related_party'};
  job.nodes.push({key:'related_party',label:'关联交易识别',upstream:['financial']});
  const events = [{...event(1,'agent','succeeded'),reused:true}, event(2,'agent','running','related_party')];
  const h = harness({status:async()=>json(job),history:async()=>json({events,cursor:2})});
  await h.run(`activeJob='${JOB_B}';loadInvestigation(activeJob)`);
  assert.equal(h.el('agent-detail-title').textContent,'关联交易识别');
  assert.equal(h.el('agent-list').children[0].children[1].textContent,'已沿用');
  h.el('agent-list').children[0].onclick();
  await h.run('poll()');
  assert.equal(h.el('agent-detail-title').textContent,'行业分析');
  console.log('PASS single rerun focuses target once and labels inherited reports');
}

async function main() {
  await singleAgentSelection();
  await unfinishedJobsStayReviewOnly();
  await limitedAgentsStillDeliverReports();
  await submitEntersExecutionImmediately();
  await reconnectFillsGapThenResubscribes();
  await terminalStateConvergesBothChannels();
  await switchingJobsInvalidatesStaleRecovery();
}
main().catch(error => { console.error(error); process.exitCode = 1; });
