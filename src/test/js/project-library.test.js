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

function harness({fields = [], statuses = new Map(), storage = new Map()} = {}) {
  const elements = new Map(), requests = [], timers = new Map(), globalListeners = new Map();
  let timerSeq = 0;
  const document = {
    body: new Element('body'),
    createElement: () => new Element('created'),
    getElementById(id) { if (!elements.has(id)) elements.set(id, new Element(id)); return elements.get(id); }
  };
  const localStorage = {
    getItem: key => storage.has(key) ? storage.get(key) : null,
    setItem: (key, value) => storage.set(key, String(value)),
    removeItem: key => storage.delete(key)
  };
  const context = {
    document, localStorage,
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
    context, document, requests, timers, storage,
    el: id => document.getElementById(id),
    run: code => vm.runInContext(code, context),
    key(name, event = {}) { for (const h of globalListeners.get(name) || []) h(event); }
  };
}

async function submitArchivesAndRenders() {
  const succeeded = snapshot(JOB, '广州某莱汽车销售服务有限公司');
  const h = harness({
    fields: [
      ['company_id', 'DEMO001'], ['company_name', '广州某莱汽车销售服务有限公司'],
      ['report_period', '2025'], ['scenario', '贷前尽调'], ['operator', 'tester'], ['mode', 'offline'],
      ['project_product', '车翼通'], ['project_amount', '4,000万元'], ['project_term', '12个月'],
      ['project_purpose', '整车采购'], ['project_data_scope', '已授权']
    ],
    statuses: new Map([[JOB, succeeded]])
  });
  // 提交时，展示字段被剥离，只写入本机存储；报告成功后自动归档。
  h.el('investigation-form').dispatch('submit', {preventDefault() {}});
  await tick();
  const post = h.requests.find(([url, options]) => url === '/api/jobs' && options?.method === 'POST');
  assert.ok(post, 'form submits a job');
  const body = JSON.parse(post[1].body);
  assert.equal(body.project_product, undefined, 'display-only fields are not sent to the server');
  assert.equal(body.project_amount, undefined, 'amount field is not sent to the server');
  assert.equal(body.company_id, 'DEMO001');
  const projects = JSON.parse(h.storage.get('credit-workbench-library-v1'));
  assert.equal(Object.keys(projects).length, 1, 'one project archived');
  const key = JSON.stringify(['广州某莱汽车销售服务有限公司', '车翼通']);
  assert.ok(projects[key], 'project keyed by company + product');
  assert.equal(projects[key].amount, '4,000万元');
  assert.equal(projects[key].dataScope, '已授权');
  assert.equal(projects[key].runs.length, 1);
  assert.equal(projects[key].runs[0].reports, 2, 'report count excludes merged HTML');
  assert.equal(h.storage.has('credit-workbench-library-fields-v1'), false, 'pending display fields consumed');

  // 同一调查重复轮询不会重复计入运行。
  await h.run(`archiveLibraryJob(${JSON.stringify(snapshot(JOB, '广州某莱汽车销售服务有限公司'))})`);
  const deduped = JSON.parse(h.storage.get('credit-workbench-library-v1'));
  assert.equal(deduped[key].runs.length, 1, 'same job id is idempotent');

  // 另一次调查同客户同产品：归入同一项目并增加运行次数。
  await h.run(`rememberLibraryFields('${JOB2}',{project_product:'车翼通'});archiveLibraryJob(${JSON.stringify(snapshot(JOB2, '广州某莱汽车销售服务有限公司'))})`);
  const merged = JSON.parse(h.storage.get('credit-workbench-library-v1'));
  assert.equal(Object.keys(merged).length, 1, 'same customer and product reuse the project');
  assert.equal(merged[key].runs.length, 2, 'a new job increments run count');

  // 不同产品：独立项目。
  await h.run(`rememberLibraryFields('${JOB3}',{project_product:'其他产品'});archiveLibraryJob(${JSON.stringify(snapshot(JOB3, '广州某莱汽车销售服务有限公司'))})`);
  const other = JSON.parse(h.storage.get('credit-workbench-library-v1'));
  assert.equal(Object.keys(other).length, 2, 'different product creates a separate project');

  // 进入资料库阶段时渲染表格。
  h.el('library-search').value = '';
  await h.run(`completedJob=${JSON.stringify(snapshot(JOB, '广州某莱汽车销售服务有限公司'))};navigateCompleted('library')`);
  assert.equal(h.el('project-library').hidden, false, 'library stage visible');
  assert.equal(h.el('report-to-library').hidden, true, 'report navigation hidden on library stage');
  assert.equal(h.el('phase-library').classList.contains('active'), true, 'fifth phase indicator active');
  assert.equal(h.run('displayedStage'), 'library');
  assert.equal(h.el('library-rows').children.length, 2, 'two projects rendered');
  assert.ok(h.el('library-count').textContent.includes('3 次运行'), 'run count aggregated');
  assert.ok(h.el('library-count').textContent.includes('6 份报告'), 'report count summed from runs');
  const firstRowCells = h.el('library-rows').children[0].children.map(cell => cell.children[0]?.textContent || cell.textContent);
  assert.ok(firstRowCells.includes('车翼通') || firstRowCells.includes('其他产品'), 'product cell rendered');
  assert.ok(firstRowCells.some(text => text.includes('进行中')), 'status rendered');
  assert.equal(h.el('library-empty').hidden, true, 'empty hint hidden when projects exist');

  // 搜索与产品筛选。
  h.el('library-search').value = '不存在';
  h.el('library-search').dispatch('input');
  assert.equal(h.el('library-rows').children.length, 0, 'search narrows rows');
  assert.equal(h.el('library-empty').hidden, false, 'empty hint shown for no matches');
  h.el('library-search').value = '';
  h.el('library-search').dispatch('input');
  assert.equal(h.el('library-rows').children.length, 2, 'clearing search restores rows');
  const filter = h.el('library-product-filter');
  filter.value = '车翼通';
  filter.dispatch('change');
  assert.equal(h.el('library-rows').children.length, 1, 'product filter narrows rows');

  // 从资料库返回报告阶段。
  h.el('library-to-report').dispatch('click');
  assert.equal(h.run('displayedStage'), 'report');
  assert.equal(h.el('project-library').hidden, true);
  assert.equal(h.el('report-to-library').hidden, false);
  console.log('PASS library archive, dedupe, grouping, table render, filters and navigation');
}

async function reportStageEntryAndCompletionButton() {
  const h = harness();
  await h.run(`activeJob='${JOB}';completedJob=${JSON.stringify(snapshot(JOB, '乙企业'))};navigateCompleted('report')`);
  assert.equal(h.el('report-to-library').hidden, false, 'report stage offers library entry');
  h.el('report-to-library-button').dispatch('click');
  assert.equal(h.run('displayedStage'), 'library');
  assert.equal(h.el('report-to-library').hidden, true);
  h.el('completion-to-library').dispatch('click');
  assert.equal(h.run('displayedStage'), 'library', 'completion dialog library button works');
  console.log('PASS report-to-library entry and completion dialog shortcut');
}

async function main() {
  await submitArchivesAndRenders();
  await reportStageEntryAndCompletionButton();
}
main().catch(error => { console.error(error); process.exitCode = 1; });
