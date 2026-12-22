const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const modules = require('./load-modules');
const source = modules.load();
const helpers = modules.progressModel();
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
const failedTool = p.merge({steps:new Map()}, {step:'tool:query_skill_data',status:'failed',id:50,time:'2026-12-06T10:00:00+08:00'});
const recoveredTool = p.merge({steps:new Map([['tool:query_skill_data',failedTool]])}, {step:'tool:query_skill_data',status:'succeeded',id:51,time:'2026-12-06T10:00:05+08:00'});
assert.equal(recoveredTool.failed_attempts,1,'a failed tool attempt remains visible after the model retries successfully');
const rejectedTool = p.merge({steps:new Map()}, {...failedTool,failure_category:'parameter_validation'});
const afterCorrection = p.merge({steps:new Map([[rejectedTool.step,rejectedTool]])}, {step:rejectedTool.step,status:'succeeded'});
assert.equal(afterCorrection.parameter_rejections,1);
assert.equal(afterCorrection.failed_attempts,0,'validation does not count as an interface failure');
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
  const roots=['industry','risk_evidence','verification'];
  const metadata=roots.map(key=>({key,label:key,upstream:[],focus:[],step_details:{}}));
  page.job={mode:'agentscope',nodes:metadata,workflow:Object.fromEntries(roots.map(key=>[key,workflows[key]]))};vm.runInContext('configureWorkflow(job)',page);
  let cursor=0;for(const key of roots){
    page.ev={id:++cursor,agent:key,step:'agent',status:'running',message:'开始',time:'2026-12-06T10:00:00+08:00'};vm.runInContext('applyEvent(ev)',page);
    const firstStep=workflows[key].find(([step])=>step.startsWith('skill_step:'))[0];const analysis=model.find(e=>e.agent===key&&e.step===firstStep&&e.status==='running');page.ev={...model.find(e=>e.agent===key&&e.step.startsWith('skill_step:')&&e.step!==firstStep&&e.status==='limited'),id:++cursor};vm.runInContext('applyEvent(ev)',page);page.ev={...analysis,id:++cursor};vm.runInContext('applyEvent(ev)',page);
  }
  const summaries=new Set(),scopes=new Set();
  for(const key of roots){page.key=key;vm.runInContext('selectedAgent=key;renderAgents()',page);summaries.add(dom.getElementById('agent-summary').textContent);const row=dom.getElementById('agent-steps').children.find(e=>e.children.some(child=>child.className==='step-summary'));assert.ok(row,key+' renders concrete scope');scopes.add(row.children.find(c=>c.className==='step-summary').textContent);}
  assert.equal(summaries.size,3);assert.equal(scopes.size,3);
  assert.ok(dom.getElementById('agent-list').children.every(card=>card.children.length===2 && card.children[1].textContent.startsWith('执行中 · ')),'compact status and time');
  console.log('PASS real page renderer: three parallel agents show distinct current work and scopes');
}
// Replay the user's actual screenshot investigation, including events produced by the old server.
if(process.argv[3]) {
  const raw=fs.readFileSync(process.argv[3],'utf8').trim().split('\n').map(line=>JSON.parse(line));
  const details=JSON.parse(fs.readFileSync(path.join(process.argv[2],'step-details.json'),'utf8'));
  const roots=['industry','risk_evidence','verification'];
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
    assert.ok(started>=0,key+' actual step is visible');
    assert.equal(pendingTool,-1,key+' no mandatory bulk tool row for on-demand skills');
    assert.ok(rows[started].children.some(child=>child.textContent.startsWith('本步检查项：')),key+' old events use the actual Skill checks from metadata');
  }
  assert.ok(!dom.getElementById('agent-steps').children.some(row=>row.className==='data-prerequisite-warning'),'on-demand analysis has no all-tools prerequisite warning');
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

vm.runInContext("selectedAgent='industry';auditEvents.length=0",page);
page.auditFixture={agent:'industry',audit:{status:'running',time:'2026-12-09T10:00:00+08:00',category:'智能体生命周期',action:'智能体开始执行',skill:'credit-industry-analysis',input_refs:{upstream:{LLM_API_KEY:{sha256:'secret-hash'}}},tool_result_sha256:'d'.repeat(64),artifact_ref:'/local/diagnostics/step.json',parse_method:'json',source_summary:{records_count:136}}};
vm.runInContext('auditEvents.push(auditFixture);renderExecutionLog()',page);
const entry=dom.getElementById('execution-log').children[0];
assert.equal(entry.children.length,2);
assert.ok(!entry.children.some(c=>c.textContent.includes('LLM_API_KEY')||c.textContent.includes('输入留痕：')));
assert.ok(!entry.children.some(c=>c.className==='audit-technical'),'technical section is removed rather than hidden');
Object.assign(page.auditFixture.audit,{operator:'operator-hidden',company_name:'company-hidden',skill:'skill-hidden',skill_version:'version-hidden',model:'model-hidden',provider:'provider-hidden',audit_id:'audit-id-hidden',duration:11.570558792,attempt:2,summary:'本步业务结果',errors:['本步异常说明']});
const auditBefore=JSON.stringify(page.auditFixture);
vm.runInContext('renderExecutionLog()',page);
const allText=element=>element.textContent+' '+element.children.map(allText).join(' ');
const simple=allText(dom.getElementById('execution-log'));
for(const hidden of ['operator-hidden','company-hidden','skill-hidden','version-hidden','model-hidden','provider-hidden','audit-id-hidden','技术详情','/local/diagnostics/step.json','secret-hash'])assert.ok(!simple.includes(hidden),'no repetitive or technical metadata: '+hidden);
assert.ok(simple.includes('智能体开始执行'));
assert.ok(!simple.includes('耗时')&&!simple.includes('本步业务结果')&&!simple.includes('本步异常说明'));
assert.equal(JSON.stringify(page.auditFixture),auditBefore,'presentation does not remove fields from exportable audit data');
console.log('PASS concise audit logs: no repeated identity metadata or technical section, full audit object preserved');

// A running event and its final state render as one row without modifying the audit history.
const auditEvent=(id,agent,step,status,extra={})=>({id,agent,step,audit:{id,agent,step,status,action:step,time:'2026-12-09T10:00:00+08:00',category:'技能业务步骤',...extra}});
page.mergeFixture=[
 auditEvent(1,'industry','skill_step:3','running'),
 auditEvent(2,'risk_evidence','skill_step:3','running'),
 auditEvent(3,'industry','skill_step:4','running'),
 auditEvent(4,'industry','skill_step:3','skipped',{summary:'本步未执行：缺少行业代码',duration:7.7}),
 auditEvent(5,'risk_evidence','skill_step:3','succeeded',{summary:'风险证据已核对'}),
 auditEvent(6,'industry','skill_step:4','limited',{summary:'本步资料不足'})
];
const rawBefore=JSON.stringify(page.mergeFixture);
const merged=vm.runInContext('auditLogRows(mergeFixture)',page);
assert.equal(merged.length,3);
assert.deepEqual(Array.from(merged,e=>[e.agent,e.step,e.audit.status]),[['industry','skill_step:3','skipped'],['risk_evidence','skill_step:3','succeeded'],['industry','skill_step:4','limited']]);
assert.equal(merged[0].audit.summary,'本步未执行：缺少行业代码');
assert.equal(JSON.stringify(page.mergeFixture),rawBefore,'full start/end audit history stays unchanged');
vm.runInContext("auditEvents.length=0;auditEvents.push(...mergeFixture);selectedAgent='industry';renderExecutionLog()",page);
assert.equal(dom.getElementById('execution-log').children.filter(e=>e.className==='log-entry').length,0,'ordinary steps stay in the center');

page.callsFixture=[
 auditEvent(1,'industry','tool:query_skill_data','running'),auditEvent(2,'industry','tool:query_skill_data','succeeded'),
 auditEvent(3,'industry','tool:query_skill_data','running'),auditEvent(4,'industry','tool:query_skill_data','failed'),
 auditEvent(5,'industry','report','running',{attempt:1}),auditEvent(6,'industry','report','succeeded',{attempt:1}),
 auditEvent(7,'industry','report','running',{attempt:2}),auditEvent(8,'industry','report','succeeded',{attempt:2})
];
const calls=vm.runInContext('auditLogRows(callsFixture)',page);
assert.equal(calls.length,4,'distinct repeated queries and report attempts remain separate');
assert.deepEqual(Array.from(calls,e=>e.audit.status),['succeeded','failed','succeeded','succeeded']);
page.carryFixture=[auditEvent(1,'industry','agent','running',{input_refs:{user_materials_present:true},persistence:'failed'}),auditEvent(2,'industry','agent','succeeded')];
const carried=vm.runInContext('auditLogRows(carryFixture)',page);
assert.ok(carried[0].audit.input_refs.user_materials_present);
assert.equal(carried[0].audit.persistence,'failed','audit persistence failure is never hidden by a final event');
if(model){
 page.realEvents=model;const fullMerged=vm.runInContext('auditLogRows(realEvents)',page);
 const business=fullMerged.filter(e=>(e.audit?.step||e.step)?.startsWith('skill_step:'));
 assert.equal(business.length,Object.values(workflows).flat().filter(([step])=>step.startsWith('skill_step:')).length,'all actual SDK business steps are merged once');
 assert.ok(business.every(e=>e.audit.status!=='running'),'SDK completion replay contains only final step states');
}
console.log('PASS one audit row per step: live/final merge, stable order, agent isolation, retries and export history preserved');

// The right panel records operations, not a second copy of model analysis and citations.
page.operationFixture=[
 auditEvent(10,'industry','skill_step:9','succeeded',{summary:'操作执行完成；'+'详细业务分析结论。'.repeat(30)+'完整的业务限定仅在中间栏',evidence_refs:['中间栏独有的证据引用']}),
 auditEvent(11,'industry','report','succeeded',{attempt:1}),
 auditEvent(12,'industry','tool:query_skill_data','running'),
 auditEvent(13,'industry','tool:query_skill_data','succeeded',{duration:0.1,source_summary:{queried_interfaces:{financial_info:{label:'查询财报信息',status:'available'}},raw_fields_count:136,report_periods:['2023','2024','2025']}}),
 auditEvent(14,'industry','dependencies','succeeded',{action:'上游材料已交接'}),
 auditEvent(15,'industry','validation','failed',{action:'报告需要修正',errors:['报告缺少必须的风险警示'],attempt:1}),
 auditEvent(16,'industry','skill_step:3','failed',{action:'步骤3执行失败',errors:['模型请求超时']}),
 auditEvent(17,'risk_evidence','validation','succeeded',{action:'其他智能体校验通过'})
];
vm.runInContext("auditEvents.length=0;auditEvents.push(...operationFixture);selectedAgent='industry';renderExecutionLog()",page);
const operations=dom.getElementById('execution-log');const operationText=allText(operations);
assert.equal(operations.children.length,3);
for(const expected of ['步骤3执行失败','报告需要修正','report'])assert.ok(operationText.includes(expected),expected);
for(const duplicate of ['完整的业务限定仅在中间栏','中间栏独有的证据引用','其他智能体校验通过','上游材料已交接','财务记录'])assert.ok(!operationText.includes(duplicate),duplicate);
page.centerEvent=page.operationFixture[0];
vm.runInContext("ensureAgent('industry').steps.clear();ensureAgent('industry').steps.set('skill_step:9',{...centerEvent.audit,message:'步骤9：输出最终报告'});renderAgents()",page);

assert.ok(allText(dom.getElementById('agent-steps')).includes('完整的业务限定仅在中间栏'));
assert.ok(allText(dom.getElementById('agent-steps')).includes('中间栏独有的证据引用'));
page.gatePlan = [['dependencies','依赖'],['data','准备资料'],['skill_step:0','阶段0：核对调查资料和上游报告'],
  ['skill_step:4','阶段1：主体、治理与集团关系'],['skill_step:5','阶段2：行业定位与市场环境'],
  ['skill_step:6','阶段3：经营真实性与交叉验证'],['skill_step:7','阶段4：财务状况与还款能力'],
  ['skill_step:8','阶段5：资信、红线与授信建议'],['report','生成报告'],['validation','交付校验']];
page.gateFixture = [0,4,5,6,7,8].map((id,i)=>auditEvent(15+i,'due_diligence','skill_step:'+id,
  id===4?'limited':'succeeded',{covered_checks:id===4?['skill_step:4','skill_step:1','skill_step:2','skill_step:3']:undefined,summary:id===4?'材料不足':'主引擎结果'+id}));
vm.runInContext("eventCursor=0; agents.clear();configureWorkflow({nodes:[{key:'industry',label:'行业分析'},{key:'due_diligence',label:'尽调主引擎',phase_checks:{'skill_step:8':['skill_step:8','skill_step:9']}}],workflow:{due_diligence:gatePlan}});for(const e of gateFixture) applyEvent({...e,...e.audit})",page);
const timeline=dom.getElementById('workflow-gates');
assert.equal(timeline.children.length,10);
assert.ok(!allText(timeline).includes('主引擎结果'));
vm.runInContext("applyEvent({id:22,agent:'industry',step:'skill_step:4',status:'succeeded',summary:'行业结果'});applyEvent({id:23,agent:'due_diligence',step:'agent',status:'succeeded'})",page);
assert.ok(timeline.children.every(item=>allText(item).includes('待汇总')));
assert.ok(!allText(timeline).includes('材料不足'));
assert.ok(!allText(operations).includes('尽调主引擎'));
assert.equal(dom.getElementById('gate-count').textContent,'等待全部智能体完成');
vm.runInContext("applyEvent({id:24,agent:'industry',step:'agent',status:'succeeded'})",page);
assert.equal(dom.getElementById('gate-count').textContent,'10 / 10');
assert.ok(!allText(timeline).includes('行业结果'));
assert.ok(allText(timeline.children[0]).includes('主引擎结果0'));
for (const i of [1,2,3,4]) assert.ok(allText(timeline.children[i]).includes('资料不足'));
assert.ok(allText(timeline.children[1]).includes('基础材料合规检查'));
assert.ok(allText(timeline.children[4]).includes('材料不足'));
assert.ok(allText(timeline.children[8]).includes('主引擎结果8'));
assert.ok(allText(timeline.children[9]).includes('授信额度测算与调查结论'));
assert.ok(allText(timeline.children[9]).includes('已完成'));
assert.ok(allText(operations.children[0]).includes('尽调主引擎'));
dom.getElementById('agent-list').children[1].onclick();
assert.equal(dom.getElementById('agent-detail-title').textContent,'尽调主引擎');
assert.ok(allText(dom.getElementById('agent-steps')).includes('材料不足'));
assert.equal(vm.runInContext('agentStatus({status:"succeeded", duration:125})',page),'已完成 · 2分5秒');
page.reviewEvents=[
  auditEvent(25,'due_diligence','skill_step:3','limited',{action:'公司治理',summary_origin:'system_limited',validation_level:'report_limited',summary:'系统降级',blocking_errors:['内部错误'],missing_sources:['校验未通过']}),
  auditEvent(26,'due_diligence','agent','limited',{action:'受限稿已交接，须人工复核'})
];
vm.runInContext("for(const e of reviewEvents) applyEvent({...e,...e.audit,message:e.audit.action})",page);
for (const section of ['agent-list','agent-steps','agent-summary','workflow-gates','execution-log']) {
  assert.doesNotMatch(allText(dom.getElementById(section)),/受限稿|报告受限|系统降级|内部错误|校验未通过|待复核/);
}
assert.equal(page.reviewEvents[1].audit.action,'受限稿已交接，须人工复核');
assert.equal(vm.runInContext('agentStatus({status:"limited",reused:true})',page),'已沿用');
assert.equal(vm.runInContext('agentStatus({status:"limited", duration:125})',page),'已完成 · 2分5秒','completed delivery label');
assert.equal(vm.runInContext('agentStatus({status:"succeeded",steps:new Map([["s",{validation_level:"step_limited"}]]),duration:125})',page),'已完成 · 2分5秒');
console.log('PASS compact pipeline, ten gates mapped to main engine phases, global milestones and unchanged center details');

// Exercise the real workflow with the main engine declared before two of its dependencies.
{
  const nodes = JSON.parse(fs.readFileSync(path.join(__dirname,'../../../config/workflow.json'),'utf8')).nodes.filter(n=>n.enabled!==false);
  const roots = ['industry','risk_evidence','verification','equity','financial'];
  const order = [...roots,'due_diligence','related_party','risk_extraction','enterprise_warning'];
  const labels = keys => keys.map(key=>nodes.find(n=>n.key===key).label);
  const cards = ()=>dom.getElementById('agent-list').children;
  const displayed = ()=>cards().map(card=>card.title);
  const originalOrder = nodes.map(n=>n.key);
  page.pipelineJob={nodes,mode:'agentscope',status:'running'};
  vm.runInContext('agents.clear(); eventCursor=0; configureWorkflow(pipelineJob)',page);
  assert.deepEqual(displayed(), labels(order));
  cards()[5].onclick();
  for(const [index,key] of [...roots,'risk_extraction'].entries()){
    page.ev={id:index+1,agent:key,step:'agent',status:'running',time:new Date().toISOString()};
    vm.runInContext('applyEvent(ev)',page);
  }
  vm.runInContext('configureWorkflow(pipelineJob)',page);
  assert.deepEqual(displayed(),labels([...roots,'risk_extraction','due_diligence','related_party','enterprise_warning']));
  assert.equal(cards()[6]['aria-pressed'],'true');
  assert.equal(dom.getElementById('agent-detail-title').textContent,'尽调主引擎');
  assert.deepEqual(page.pipelineJob.nodes.map(n=>n.key),originalOrder);
  console.log('PASS dependency layers, ready agents before waiting, selected details survive refresh');
}
