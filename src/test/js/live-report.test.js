const assert = require('node:assert/strict');
const vm = require('node:vm');
const source = require('./load-modules').load();

const JOB = 'd'.repeat(32);
const REPORT = '/api/jobs/' + JOB + '/reports/';

class Element {
  constructor() {
    this.children = []; this.dataset = {}; this.textContent = ''; this.value = 'selected';
    this.hidden = true; this.listeners = new Map(); this.attributes = new Map(); this.className = '';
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
const tick = async () => { for (let i = 0; i < 12; i++) await new Promise(resolve => setImmediate(resolve)); };
const nodes = [
  {key: 'industry', label: '行业分析', upstream: [], focus: [], step_details: {}},
  {key: 'financial', label: '财报分析', upstream: [], focus: [], step_details: {}}
];

function harness(snapshot) {
  const elements = new Map();
  const document = {
    body: new Element(),
    createElement: () => new Element(),
    getElementById(id) { if (!elements.has(id)) elements.set(id, new Element()); return elements.get(id); }
  };
  const context = {
    document,
    sessionStorage: {getItem: () => null, setItem(){}, removeItem(){}},
    setInterval: () => 0, setTimeout: () => 0, clearTimeout(){},
    AbortSignal: {timeout: () => undefined},
    EventSource: class { constructor() {} close() {} },
    FormData: class { constructor() { this.rows = []; } [Symbol.iterator]() { return this.rows[Symbol.iterator](); } },
    fetch: async url => {
      if (url.endsWith('?history=1')) return json({events: [], cursor: 0});
      if (url === '/api/jobs/' + JOB) return json(snapshot());
      throw new Error('unexpected request: ' + url);
    },
    window: {confirm: () => true, location: {assign(){}}},
    Date, console
  };
  vm.createContext(context);
  vm.runInContext(source, context);
  return {context, document, el: id => document.getElementById(id), run: code => vm.runInContext(code, context)};
}

async function main() {
  let current = {
    id: JOB, status: 'running', mode: 'agentscope', started_at: '2026-12-18T10:00:00+08:00',
    summary: {company_name: '即时报告企业'}, nodes, workflow: {},
    live_reports: {industry: REPORT + 'industry'}
  };
  const h = harness(() => current);
  await h.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  await tick();

  h.el('phase-report').dispatch('click');
  assert.equal(h.run('displayedStage'), 'report', 'top phase opens the report stage while running');
  const tabs = h.el('report-tabs').children;
  assert.equal(tabs.length, 2, 'one entry per skill, including unfinished ones');
  assert.equal(tabs[0].textContent, '行业分析');
  assert.equal(tabs[0].className, 'report-tab active');
  assert.equal(tabs[1].textContent, '财报分析 · 还未生成');
  assert.equal(tabs[1].className, 'report-tab pending');
  assert.equal(h.el('report-preview').src, REPORT + 'industry/view', 'finished report opens in HTML view');
  assert.equal(h.el('report-actions').hidden, true, 'no delivery actions while running');
  assert.equal(h.el('report-empty').hidden, true);

  h.el('report-back-to-review').dispatch('click');
  assert.equal(h.run('displayedStage'), 'execution', 'back button returns to the running pipeline');
  assert.equal(h.el('report-preview').getAttribute('src'), null, 'leaving report clears stale preview');

  current = {...current, live_reports: {industry: REPORT + 'industry', financial: REPORT + 'financial'}};
  await h.run('poll()');
  await tick();
  h.el('phase-report').dispatch('click');
  assert.equal(h.el('report-tabs').children.length, 2);
  assert.ok(h.el('report-tabs').children.every(tab => !tab.className.includes('pending')),
      'polling refreshes newly generated reports');
  h.el('report-tabs').children[1].dispatch('click');
  assert.equal(h.el('report-preview').src, REPORT + 'financial/view', 'each tab opens its own report');

  current = {...current, status: 'succeeded', finished_at: '2026-12-18T10:30:00+08:00',
    reports: {html: '/reports/html', industry: REPORT + 'industry', financial: REPORT + 'financial'},
    pdf_reports: {}};
  await h.run("selectedReport='';poll()");
  await tick();
  assert.equal(h.el('report-preview').src, '/reports/html', 'completed job still defaults to the merged report');
  assert.equal(h.el('report-actions').hidden, false, 'delivery actions return after completion');
  assert.ok(h.el('report-tabs').children.some(tab => tab.textContent === '合并报告'), 'merged report is a tab after delivery');

  // 复现用户路径：完成弹窗 → 红线复核 → 报告 → 选单技能 → 回复核 → 再回报告。
  h.el('completion-to-review').dispatch('click');
  assert.equal(h.run('displayedStage'), 'review');
  h.el('review-to-report').dispatch('click');
  assert.equal(h.el('report-tabs').children.length, 3, 'only one outer tab row exists');
  assert.equal(h.run('selectedReport'), 'merged');
  h.el('report-tabs').children[1].dispatch('click');
  assert.equal(h.run('selectedReport'), 'industry');
  assert.equal(h.el('report-preview').src, REPORT + 'industry/view');
  h.el('report-back-to-review').dispatch('click');
  assert.equal(h.run('displayedStage'), 'review', 'report back returns to review after delivery');
  h.el('review-to-report').dispatch('click');
  assert.equal(h.el('report-tabs').children.length, 3, 'tab row stays after round trip');
  assert.equal(h.run('selectedReport'), 'industry', 'selected report survives the round trip');
  assert.equal(h.el('report-preview').src, REPORT + 'industry/view', 'iframe keeps the selected report');

  const none = harness(() => ({...current, status: 'running', reports: {}, live_reports: {}}));
  await none.run(`activeJob='${JOB}';loadInvestigation(activeJob)`);
  await tick();
  none.el('phase-report').dispatch('click');
  assert.equal(none.el('report-empty').hidden, false, 'no generated report shows an explicit placeholder');
  assert.equal(none.el('report-preview').hidden, true);
  assert.ok(none.el('report-tabs').children.every(tab => tab.textContent.includes('还未生成')));

  console.log('PASS live report tabs, per-agent HTML preview, refresh and not-generated placeholder');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
