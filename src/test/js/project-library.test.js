const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/app.js'), 'utf8');
const JOB = 'a'.repeat(32), JOB2 = 'b'.repeat(32), JOB3 = 'c'.repeat(32);

class ClassList {
  constructor() { this.set = new Set(); }
  add(...names) { names.forEach(name => this.set.add(name)); }
  remove(...names) { names.forEach(name => this.set.delete(name)); }
  toggle(name, force) {
    const active = force === undefined ? !this.set.has(name) : Boolean(force);
    active ? this.set.add(name) : this.set.delete(name);
  }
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
function snapshot(id, companyName) {
  return {id, status: 'succeeded', mode: 'agentscope', started_at: '2026-12-17T10:00:00+08:00',
    finished_at: '2026-12-17T10:01:00+08:00',
    reports: {html: '/r/html', industry: '/r/industry', financial: '/r/financial'},
    pdf_reports: {},
    summary: {company_name: companyName, company_id: 'DEMO001', report_period: '2025', scenario: '贷前尽调'},
    nodes: [{key: 'industry', label: '行业分析', upstream: [], focus: [], step_details: {}}],
    workflow: {industry: [['skill_step:0', '步骤0']]}};
}
function project(company, product, jobId, extra = {}) {
  return {companyName: company, product, amount: '4,000万元', term: '12个月', purpose: '整车采购',
    dataScope: '已授权', period: '2025', scenario: '贷前尽调',
    updatedAt: '2026-12-17T10:01:00+08:00',
    runs: [{jobId, at: '2026-12-17T10:01:00+08:00', reports: 2, mode: 'agentscope',
      reportUrl: `/api/jobs/${jobId}/reports/html`, workbenchUrl: `/workbench/${jobId}`}], ...extra};
}

function harness({fields = [], statuses = new Map(), library = {projects: []}} = {}) {
  const elements = new Map(), requests = [], timers = new Map(), globalListeners = new Map();
  let timerSeq = 0;
  const document = {
    body: new Element('body'),
    createElement: () => new Element('created'),
    getElementById(id) { if (!elements.has(id)) elements.set(id, new Element(id)); return elements.get(id); }
  };
  const context = {
    document,
    sessionStorage: {getItem: () => null, setItem() {}, removeItem() {}},
    setInterval: () => 0,
    setTimeout(fn, ms) { const id = ++timerSeq; timers.set(id, {fn, ms}); return id; },
    clearTimeout(id) { timers.delete(id); },
    AbortSignal: {timeout: () => undefined},
    EventSource: class { constructor(url) { this.url = url; this.closed = false; } close() { this.closed = true; } },
    FormData: class { constructor() { this.rows = fields; } [Symbol.iterator]() { return this.rows[Symbol.iterator](); } },
    fetch: async (url, options) => {
      requests.push([url, options]);
      if (url === '/api/jobs' && options?.method === 'POST') {
        return {ok: true, status: 202, json: async () => ({id: JOB, job_id: JOB, status: 'queued'})};
      }
      if (url === '/api/library/fields' && options?.method === 'POST') {
        return json({ok: true, job_id: JSON.parse(options.body).job_id});
      }
      if (url === '/api/library') return json(library);
      if (url.endsWith('?history=1')) return json({events: [], cursor: 0});
      if (/^\/api\/jobs\/[0-9a-f]{32}$/.test(url)) {
        const id = url.slice(-32);
        return json(statuses.get(id) || snapshot(id, '默认企业'));
      }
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
    context, document, requests, timers,
    el: id => document.getElementById(id),
    run: code => vm.runInContext(code, context),
    key(name, event = {}) { for (const h of globalListeners.get(name) || []) h(event); }
  };
}

async function submitRegistersFieldsOnServer() {
  const h = harness({
    fields: [
      ['company_id', 'DEMO001'], ['company_name', '广州某莱汽车销售服务有限公司'],
      ['report_period', '2025'], ['scenario', '贷前尽调'], ['operator', 'tester'], ['mode', 'offline'],
      ['project_product', '车翼通'], ['project_amount', '4,000万元'], ['project_term', '12个月'],
      ['project_purpose', '整车采购'], ['project_data_scope', '已授权']
    ]
  });
  h.el('investigation-form').dispatch('submit', {preventDefault() {}});
  await tick();
  const post = h.requests.find(([url, options]) => url === '/api/jobs' && options?.method === 'POST');
  assert.ok(post, 'form submits a job');
  const body = JSON.parse(post[1].body);
  assert.equal(body.project_product, undefined, 'display fields are not sent to the investigation API');
  assert.equal(body.project_amount, undefined, 'unknown fields are not sent to the investigation API');
  assert.equal(body.company_id, 'DEMO001');
  const fieldsPost = h.requests.find(([url, options]) => url === '/api/library/fields' && options?.method === 'POST');
  assert.ok(fieldsPost, 'display fields are registered with the library API');
  const fields = JSON.parse(fieldsPost[1].body);
  assert.equal(fields.job_id, JOB);
  assert.equal(fields.fields.product, '车翼通');
  assert.equal(fields.fields.amount, '4,000万元');
  assert.equal(fields.fields.term, '12个月');
  assert.equal(fields.fields.purpose, '整车采购');
  assert.equal(fields.fields.data_scope, '已授权');
  console.log('PASS submit strips analysis fields and registers library fields on server');
}

async function pageOpensAnyTimeAndRendersServerData() {
  const library = {projects: [project('广州某莱汽车销售服务有限公司', '车翼通', JOB),
    project('广州某莱汽车销售服务有限公司', '其他产品', JOB2),
    project('乙企业', '车翼通', JOB3)], total_projects: 3, total_runs: 3, total_reports: 6};
  const h = harness({library});
  h.el('library-search').value = '';
  // 任意阶段、无任务时可从导航条切入整页。
  h.el('library-open').dispatch('click');
  await tick();
  assert.equal(h.el('library-page').hidden, false, 'library page shown from permanent nav button');
  assert.ok(h.document.body.classList.contains('is-library-view'), 'body switched to library view');
  assert.equal(h.run('displayedStage'), 'input', 'library does not change the investigation phase');
  assert.ok(h.requests.some(([url]) => url === '/api/library'), 'projects loaded from server');
  assert.equal(h.el('library-rows').children.length, 3, 'all projects rendered');
  assert.ok(h.el('library-count').textContent.includes('3 次运行'), 'run count from server');
  assert.ok(h.el('library-count').textContent.includes('6 份报告'), 'report count from server');

  // 报告与客户名称链接指向原报告和工作台。
  const firstRow = h.el('library-rows').children[0];
  const companyLink = firstRow.children[0].children[0];
  const reportLink = firstRow.children[7].children[0];
  assert.match(companyLink.href, /^\/workbench\/[0-9a-f]{32}$/, 'company links to workbench');
  assert.match(reportLink.href, /\/reports\/html$/, 'report count links to original report');
  assert.equal(reportLink.textContent, '2份');
  assert.equal(h.el('library-rows').children[0].children[9].children[0].textContent, '已归档');

  // 搜索与产品筛选（纯前端过滤，不再写本机存储）。
  h.el('library-search').value = '不存在';
  h.el('library-search').dispatch('input');
  assert.equal(h.el('library-rows').children.length, 0, 'search narrows rows');
  assert.equal(h.el('library-empty').hidden, false, 'empty hint shown');
  h.el('library-search').value = '';
  h.el('library-search').dispatch('input');
  assert.equal(h.el('library-rows').children.length, 3, 'clearing search restores rows');
  const filter = h.el('library-product-filter');
  filter.value = '车翼通';
  filter.dispatch('change');
  assert.equal(h.el('library-rows').children.length, 2, 'product filter narrows rows');

  // 缓存：再次打开不重复请求；返回按钮与 Esc 可切回工作台。
  const requestsBefore = h.requests.length;
  h.el('library-close').dispatch('click');
  assert.equal(h.el('library-page').hidden, true, 'back button hides library page');
  assert.ok(!h.document.body.classList.contains('is-library-view'), 'body leaves library view');
  h.el('library-open').dispatch('click');
  await tick();
  assert.equal(h.requests.length, requestsBefore, 'open event itself sends no request when cached');
  assert.ok(!h.requests.slice(requestsBefore).some(([url]) => url === '/api/library'), 'cached data avoids refetch');
  h.key('keydown', {key: 'Escape'});
  assert.equal(h.el('library-page').hidden, true, 'Escape closes library page');
  console.log('PASS library page opens at any phase, renders server data with links, filters and caching');
}

async function reopeningAfterNewJobRefetches() {
  const h = harness({library: {projects: []}});
  h.el('library-search').value = '';
  h.el('library-open').dispatch('click');
  await tick();
  const firstFetch = h.requests.filter(([url]) => url === '/api/library').length;
  assert.equal(firstFetch, 1);
  h.el('library-close').dispatch('click');
  // 新任务提交会使缓存失效。
  h.el('investigation-form').dispatch('submit', {preventDefault() {}});
  await tick();
  h.el('library-open').dispatch('click');
  await tick();
  const secondFetch = h.requests.filter(([url]) => url === '/api/library').length;
  assert.equal(secondFetch, 2, 'new investigation invalidates library cache');
  console.log('PASS new investigation invalidates cached library');
}

async function main() {
  await submitRegistersFieldsOnServer();
  await pageOpensAnyTimeAndRendersServerData();
  await reopeningAfterNewJobRefetches();
}
main().catch(error => { console.error(error); process.exitCode = 1; });
