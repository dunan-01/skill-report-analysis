const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const source = require('./load-modules').load();
const JOB = 'c'.repeat(32), OTHER = 'd'.repeat(32);

class ClassList {
  constructor() { this.set = new Set(); }
  add(...names) { names.forEach(name => this.set.add(name)); }
  remove(...names) { names.forEach(name => this.set.delete(name)); }
  toggle(name) { this.set.has(name) ? this.set.delete(name) : this.set.add(name); }
  contains(name) { return this.set.has(name); }
}
class Element {
  constructor(id) {
    this.id = id; this.children = []; this.dataset = {}; this.textContent = ''; this.value = 'selected';
    this.hidden = true; this.listeners = new Map(); this.attributes = new Map(); this.className = '';
    this.scrollHeight = 0; this.scrollTop = 0; this.clientHeight = 0; this.classList = new ClassList();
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
  focus() { this.focused = true; }
}
const json = value => ({ok: true, status: 200, json: async () => value});
const tick = async () => { for (let i = 0; i < 12; i++) await new Promise(resolve => setImmediate(resolve)); };
function snapshot(id, status, mode = 'agentscope') {
  const done = status === 'succeeded';
  return {id, status, mode, started_at: '2026-12-16T10:00:00+08:00',
    ...(done ? {finished_at: '2026-12-16T10:01:00+08:00', reports: {html: '/r/html', industry: '/r/industry'}, pdf_reports: {}} : {}),
    summary: {limited_agents:['financial'],agents:{industry:{review_steps:['skill_step:3']}},company_name: '完成提示企业', report_period: '2025', scenario: '贷前尽调'},
    nodes: [{key: 'industry', label: '行业分析', upstream: [], focus: [], step_details: {}}],
    workflow: {industry: [['skill_step:0', '步骤0']]}};
}

function harness({status, history}) {
  const elements = new Map(), streams = [], requests = [], timers = new Map(), globalListeners = new Map();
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
    EventSource: class { constructor(url) { this.url = url; this.closed = false; streams.push(this); } close() { this.closed = true; } },
    FormData: class { constructor() { this.rows = [['company_id', 'DEMO001']]; } [Symbol.iterator]() { return this.rows[Symbol.iterator](); } },
    fetch: async (url, options) => {
      requests.push([url, options]);
      if (url.endsWith('?history=1')) return await history(url);
      if (/^\/api\/jobs\/[0-9a-f]{32}$/.test(url)) return await status(url);
      throw new Error('unexpected request: ' + url);
    },
    addEventListener(type, handler) {
      if (!globalListeners.has(type)) globalListeners.set(type, []);
      globalListeners.get(type).push(handler);
    },
    Date, console
  };
  vm.createContext(context);
  vm.runInContext(source, context);
  return {
    context, document, streams, requests, timers,
    el: id => document.getElementById(id),
    run: code => vm.runInContext(code, context),
    key(name, event = {}) { for (const h of globalListeners.get(name) || []) h(event); },
    flush: tick
  };
}

async function liveCompletionPromptsOnce() {
  let state = 'running';
  const h = harness({
    status: async () => json(snapshot(JOB, state)),
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  assert.equal(h.el('completion-dialog').hidden, true, 'no dialog while running');
  state = 'succeeded';
  await h.run('poll()');
  assert.equal(h.el('completion-dialog').hidden, false, 'dialog appears when a watched job succeeds');
  assert.equal(h.el('completion-title').textContent, '报告已生成');
  assert.ok(h.el('completion-message').textContent.includes('不代表授信审批'));
  assert.doesNotMatch(h.el('completion-message').textContent,/报告受限|步骤待复核/);
  const metaText = h.el('completion-meta').children.map(c => c.children.map(x => x.textContent).join(':')).join(' ');
  assert.ok(metaText.includes('完成提示企业') && metaText.includes('1 份'), 'dialog shows real company and report count');
  assert.equal(h.document.body.classList.contains('is-completion-prompted'), true);
  await h.run('poll()');
  assert.equal(h.el('completion-dialog').hidden, false, 'repeated poll does not re-trigger or close');
  assert.equal(h.run('completionPrompted.size'), 1, 'prompt recorded once per job');
  console.log('PASS watched live completion prompts once with real report metadata');
}

async function historicalCompletionDoesNotPrompt() {
  const h = harness({
    status: async () => json(snapshot(JOB, 'succeeded')),
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  assert.equal(h.el('completion-dialog').hidden, true, 'opening a historical succeeded record never prompts');
  assert.equal(h.run('observedRunningJobs.size'), 0);
  console.log('PASS historical completed workbench does not show completion dialog');
}

async function failedAndOfflineDoNotPrompt() {
  const failed = harness({
    status: async () => json({...snapshot(JOB, 'failed'), error: '调查未完成'}),
    history: async () => json({events: [], cursor: 0})
  });
  await failed.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  assert.equal(failed.el('completion-dialog').hidden, true, 'failed job never prompts');

  let state = 'running';
  const offline = harness({
    status: async () => json(snapshot(JOB, state, 'offline')),
    history: async () => json({events: [], cursor: 0})
  });
  await offline.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  state = 'succeeded';
  await offline.run('poll()');
  assert.equal(offline.el('completion-dialog').hidden, true, 'offline preview completion does not prompt');
  console.log('PASS failed jobs and offline previews do not show completion dialog');
}

async function dialogActions() {
  let state = 'running';
  const h = harness({
    status: async () => {
      const job = snapshot(JOB, state);
      if (job.reports) job.reports.due_diligence = '/r/due_diligence';
      return json(job);
    },
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  assert.notEqual(h.el('live-workspace').dataset.overview, 'true');
  state = 'succeeded';
  await h.run('poll()');
  assert.equal(h.el('live-workspace').dataset.overview, 'true');

  h.el('completion-dismiss').dispatch('click');
  assert.equal(h.el('completion-dialog').hidden, true, 'dismiss closes dialog');
  assert.equal(h.el('execution-complete-actions').hidden, false, 'dismiss stays on execution phase');

  await h.run('poll()');
  assert.equal(h.el('completion-dialog').hidden, true, 'no re-prompt after dismissal');

  h.el('completion-to-review').dispatch('click');
  assert.equal(h.el('redline-review').hidden, false, 'review button navigates to redline review');
  assert.equal(h.run('displayedStage'), 'review');

  h.el('completion-to-report').dispatch('click');
  assert.equal(h.run('displayedStage'), 'report', 'report button navigates to report');
  h.run("showCompletedPhase('execution')");
  assert.equal(h.el('live-workspace').dataset.overview, 'true');
  h.run('resetCompletedViews()');
  assert.notEqual(h.el('live-workspace').dataset.overview, 'true');
  console.log('PASS dialog buttons: dismiss, review and report navigation');

  const esc = harness({
    status: async () => json(snapshot(JOB, state)),
    history: async () => json({events: [], cursor: 0})
  });
  await esc.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  await esc.run('poll()');
  esc.key('keydown', {key: 'Escape'});
  assert.equal(esc.el('completion-dialog').hidden, true, 'Escape closes dialog');
  console.log('PASS Escape closes the completion dialog');
}

async function switchingTaskClosesDialog() {
  let state = 'succeeded';
  const h = harness({
    status: async url => json(snapshot(url.slice(-32), state)),
    history: async () => json({events: [], cursor: 0})
  });
  await h.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  assert.equal(h.el('completion-dialog').hidden, true, 'initial open of succeeded record is quiet');
  await h.run(`observedRunningJobs.add('${JOB}');poll()`);
  assert.equal(h.el('completion-dialog').hidden, false, 'dialog shown');
  await h.run(`activeJob='${OTHER}';loadInvestigation(activeJob)`);
  assert.equal(h.el('completion-dialog').hidden, true, 'switching tasks closes any open completion dialog');
  console.log('PASS switching tasks closes an open completion dialog');
}

async function main() {
  await liveCompletionPromptsOnce();
  await historicalCompletionDoesNotPrompt();
  await failedAndOfflineDoNotPrompt();
  await dialogActions();
  await switchingTaskClosesDialog();
}
main().catch(error => { console.error(error); process.exitCode = 1; });
