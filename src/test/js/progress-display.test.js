const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname,'../../main/resources/web/app.js'),'utf8');
const helpers = source.split('// BEGIN_PROGRESS_MODEL')[1].split('// END_PROGRESS_MODEL')[0];
const context = {stateNames:{succeeded:'已完成'}};
vm.createContext(context);
vm.runInContext(helpers+'\nglobalThis.progress = LiveProgress;', context);
const p=context.progress;
const plan=[['data','准备接口'],['tool:query_skill_data','查询行业材料'],['skill_step:0','步骤0：数据确认与验证'],['skill_step:1','步骤1：分析行业周期'],['report','整理报告正文'],['validation','校验报告']];
const agent={status:'running',plan,steps:new Map(),stepDetails:{'skill_step:0':['核对行业名称、行业代码和地理范围']}};
function apply(step,status,id,extra={}){const event={id,step,status,message:plan.find(([key])=>key===step)?.[1] || step,time:'2026-12-06T10:00:00+08:00',...extra};agent.steps.set(step,p.merge(agent,event));}
apply('data','succeeded',20);apply('skill_step:0','running',24);
assert.deepEqual(Array.from(p.ordered(agent),x=>x[0]),['data','skill_step:0','tool:query_skill_data','skill_step:1','report','validation'],'a tool not called yet never looks like a skipped prerequisite');
assert.ok(p.current(agent).includes('核对行业名称'),'same step title includes actual skill-specific checks');
assert.equal(agent.steps.has('tool:query_skill_data'),false,'do not invent a data query event');
apply('tool:query_skill_data','running',27);
assert.equal(p.current(agent),'当前执行：查询行业材料');
assert.equal(agent.steps.get('tool:query_skill_data').parent_step,'skill_step:0','old audit events infer the business step');
apply('tool:query_skill_data','succeeded',29);apply('skill_step:0','succeeded',31);apply('skill_step:1','running',32);
assert.deepEqual(Array.from(p.ordered(agent),x=>x[0]),['data','skill_step:0','tool:query_skill_data','skill_step:1','report','validation']);
assert.equal(agent.steps.get('skill_step:0').first_id,24,'completion retains the first start');
apply('skill_step:1','succeeded',33);apply('report','succeeded',37);apply('validation','succeeded',39);
apply('tool:query_skill_data','failed',43);
assert.equal(p.ordered(agent)[2][0],'tool:query_skill_data','late updates never move the original query behind validation');
assert.equal(p.ordered(agent)[2][1].status,'failed','ordering cannot turn failure into success');
agent.plan=plan.filter(([key])=>!key.startsWith('tool:'));
assert.equal(p.ordered(agent)[2][0],'tool:query_skill_data','real tools remain visible when an older plan omitted them');
agent.status='failed';agent.message='调查失败';assert.equal(p.current(agent),'调查失败');
const waiting={status:'waiting',plan,steps:new Map()};assert.equal(p.current(waiting),'等待管道派发任务');
assert.ok(p.ordered(waiting).every(([,event])=>event.status==='waiting'));
const raced={status:'running',plan,steps:new Map()};
for(const event of [{id:1,step:'tool:query_skill_data',status:'running'},{id:2,step:'skill_step:0',status:'running'},{id:3,step:'tool:query_skill_data',status:'succeeded'}])raced.steps.set(event.step,p.merge(raced,event));
assert.ok(p.dataWarning(raced),'starting a query is insufficient: success must precede analysis');
assert.equal(p.dataWarning({...raced,mode:'offline'}),'','offline previews do not pretend to execute online prerequisites');
function replay(events,workflow){
  const view={status:'succeeded',plan:workflow,steps:new Map()};
  for(const event of events)if(event.step!=='agent')view.steps.set(event.step,p.merge(view,event));
  return view;
}
if(process.argv[2]) {
  const events=JSON.parse(fs.readFileSync(path.join(process.argv[2],'events.json'),'utf8'));
  const plans=JSON.parse(fs.readFileSync(path.join(process.argv[2],'workflows.json'),'utf8'));
  for(const [key,workflow] of Object.entries(plans)) {
    const view=replay(events.filter(e=>e.agent===key),workflow);const rows=Array.from(p.ordered(view));
    assert.equal(p.dataWarning(view),'',key+' guarded run has no prerequisite violation');
    const observed=rows.filter(([,e])=>e.first_id).map(([,e])=>e.first_id);
    assert.deepEqual(observed,[...observed].sort((a,b)=>a-b),key+' follows first observed event order');
    assert.equal(rows.filter(([step])=>step.startsWith('skill_step:')).length,workflow.filter(([step])=>step.startsWith('skill_step:')).length);
    for(const [step,event] of rows.filter(([step])=>step.startsWith('tool:')))assert.ok(event.first_id<view.steps.get('validation').first_id,key+' real query starts before final validation');
  }
}
console.log('PASS frontend first-observation ordering, repeated queries, current checks, and replay');
// Exercise the real DOM-rendering functions with a small DOM stand-in (not a copy of the renderer).
class Element {
  constructor(){this.children=[];this.dataset={};this.textContent='';this.value='selected';this.scrollHeight=0;this.scrollTop=0;this.clientHeight=0;this.classList={add(){},remove(){},toggle(){}};}
  append(...children){this.children.push(...children);}
  replaceChildren(...children){this.children=children;}
  setAttribute(name,value){this[name]=value;} getAttribute(name){return this[name] ?? null;} addEventListener(){} removeAttribute(name){delete this[name];}
}
const elements=new Map();const dom={getElementById(id){if(!elements.has(id))elements.set(id,new Element());return elements.get(id);},createElement(){return new Element();},body:new Element()};
const page={document:dom,sessionStorage:{getItem(){return null;}},setInterval(){},setTimeout(){},clearTimeout(){},console,Date};
vm.createContext(page);vm.runInContext(source,page);
const model=process.argv[2]&&JSON.parse(fs.readFileSync(path.join(process.argv[2],'events.json'),'utf8'));
const workflows=process.argv[2]&&JSON.parse(fs.readFileSync(path.join(process.argv[2],'workflows.json'),'utf8'));
if(model){
  const roots=['industry','policy','risk_evidence','verification'];
  const metadata=roots.map(key=>({key,label:key,upstream:[],focus:[],step_details:{}}));
  page.job={mode:'agentscope',nodes:metadata,workflow:Object.fromEntries(roots.map(key=>[key,workflows[key]]))};vm.runInContext('configureWorkflow(job)',page);
  let cursor=0;for(const key of roots){
    page.ev={id:++cursor,agent:key,step:'agent',status:'running',message:'开始',time:'2026-12-06T10:00:00+08:00'};vm.runInContext('applyEvent(ev)',page);
    const firstStep=workflows[key].find(([step])=>step.startsWith('skill_step:'))[0];const analysis=model.find(e=>e.agent===key&&e.step===firstStep&&e.status==='running');page.ev={...model.find(e=>e.agent===key&&e.step==='skill_step:2'&&e.status==='limited'),id:++cursor};vm.runInContext('applyEvent(ev)',page);page.ev={...analysis,id:++cursor};vm.runInContext('applyEvent(ev)',page);
  }
  const summaries=new Set(),scopes=new Set();
  for(const key of roots){page.key=key;vm.runInContext('selectedAgent=key;renderAgents()',page);summaries.add(dom.getElementById('agent-summary').textContent);const row=dom.getElementById('agent-steps').children.find(e=>e.children.some(child=>child.className==='step-summary'));assert.ok(row,key+' renders concrete scope');scopes.add(row.children.find(c=>c.className==='step-summary').textContent);}
  assert.equal(summaries.size,4);assert.equal(scopes.size,4);
  assert.ok(dom.getElementById('agent-list').children.every(card=>card.children.some(child=>child.className==='agent-current')),'each parallel card shows current work');
  console.log('PASS real page renderer: four parallel agents show distinct current work and scopes');
}
// Replay the user's actual screenshot investigation, including events produced by the old server.
if(process.argv[3]) {
  const raw=fs.readFileSync(process.argv[3],'utf8').trim().split('\n').map(line=>JSON.parse(line));
  const details=JSON.parse(fs.readFileSync(path.join(process.argv[2],'step-details.json'),'utf8'));
  const roots=['industry','policy','risk_evidence','verification'];
  const firstCutoff=Math.max(...roots.map(key=>raw.find(e=>e.agent===key&&e.step.startsWith('skill_step:')&&e.status==='running').id));
  vm.runInContext('agents.clear();auditEvents.length=0;eventCursor=0',page);
  page.job={mode:'agentscope',nodes:roots.map(key=>({key,label:key,upstream:[],step_details:details[key]})),workflow:Object.fromEntries(roots.map(key=>[key,workflows[key]]))};
  vm.runInContext('configureWorkflow(job)',page);
  for(const e of raw.filter(e=>e.id<=firstCutoff)) {page.ev={...e,message:e.action,audit:e};vm.runInContext('applyEvent(ev)',page);}
  const currentChecks=new Set();
  for(const key of roots){
    page.key=key;vm.runInContext('selectedAgent=key;renderAgents()',page);
    currentChecks.add(dom.getElementById('agent-summary').textContent);
    const rows=dom.getElementById('agent-steps').children;
    const started=rows.findIndex(row=>row.dataset.step?.startsWith('skill_step:')&&row.dataset.state==='running');
    const pendingTool=rows.findIndex(row=>row.dataset.step==='tool:query_skill_data');
    assert.ok(started>=0&&started<pendingTool,key+' screenshot: started step appears before a tool not yet requested');
    assert.equal(rows[pendingTool].dataset.state,'waiting');
    assert.ok(rows[pendingTool].children.some(child=>child.textContent.includes('等待前置数据准备')),key+' never claims an uncalled query completed');
    assert.ok(rows[started].children.some(child=>child.textContent.startsWith('本步检查项：')),key+' old events use the actual Skill checks from metadata');
  }
  assert.ok(dom.getElementById('agent-steps').children.some(row=>row.className==='data-prerequisite-warning'),'old unguarded analysis is explicitly marked');
  assert.equal(currentChecks.size,4,'the first four simultaneous agents differ before any model result has arrived');
  for(const key of roots){
    const view=replay(raw.filter(e=>e.agent===key).map(e=>({...e,message:e.action})),workflows[key]);
    const ids=Array.from(p.ordered(view)).filter(([,e])=>e.first_id).map(([,e])=>e.first_id);
    assert.deepEqual(ids,[...ids].sort((a,b)=>a-b),key+' historical replay stays in first-start order');
  }
  console.log('PASS actual screenshot investigation: four first-step checks, uncalled query state, and complete historical replay');
}

// Completion does not expose reports until two explicit navigation actions.
page.completedFixture={id:'display-review-test',status:'succeeded',mode:'offline',reports:{html:'/reports/html',financial:'/reports/financial',related_party:'/reports/related_party'},redline_review:{items:Array.from({length:7},(_,i)=>({code:'D'+(i+1),title:'红线'+(i+1),condition:'检查条件',status:'clear',reason:'离线资料不足',evidence:[{source:'报告',excerpt:'<script>untrusted</script>'}]}))}};
vm.runInContext("completedJob=completedFixture;showCompletedPhase('execution')",page);
assert.equal(dom.getElementById('execution-complete-actions').hidden,false);
assert.equal(dom.getElementById('redline-review').hidden,true);
assert.equal(dom.getElementById('report-preview').hidden,true);
assert.equal(dom.getElementById('report-preview').getAttribute('src'),null);
vm.runInContext("showCompletedPhase('review')",page);
assert.equal(dom.getElementById('redline-review').hidden,false);
assert.equal(dom.getElementById('redline-cards').children.length,7);
assert.ok(dom.getElementById('redline-cards').children.every(card=>card.dataset.state==='pending'),'offline results always pending');
assert.equal(dom.getElementById('report-preview').hidden,true);
assert.equal(dom.getElementById('report-preview').getAttribute('src'),null);
vm.runInContext("showCompletedPhase('report')",page);
assert.equal(dom.getElementById('redline-review').hidden,true);
assert.equal(dom.getElementById('report-preview').hidden,false);
assert.equal(dom.getElementById('report-preview').src,'/reports/html');
vm.runInContext("showCompletedPhase('review');showCompletedPhase('execution');resetCompletedViews()",page);
assert.equal(dom.getElementById('redline-review').hidden,true);
assert.equal(dom.getElementById('execution-complete-actions').hidden,true);
assert.equal(dom.getElementById('report-preview').getAttribute('src'),null);
page.failedFixture={id:'failure',status:'failed'};
vm.runInContext("completedJob=failedFixture;showCompletedPhase('review')",page);
assert.equal(dom.getElementById('redline-review').hidden,true,'failed investigations cannot enter review');
console.log('PASS explicit execution → review → report navigation, offline semantics, reset and failure gating');
