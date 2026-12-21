const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = require('./load-modules').load();
class Element {
  constructor() { this.children=[]; this.dataset={}; this.textContent=''; this.value='selected'; this.hidden=true; this.classList={add(){},remove(){},toggle(){}}; }
  append(...children){this.children.push(...children);}
  replaceChildren(...children){this.children=children;}
  setAttribute(k,v){this[k]=v;} getAttribute(k){return this[k]??null;}
  removeAttribute(k){delete this[k];} addEventListener(){}
}
const deferred = () => { let resolve; const promise=new Promise(r=>resolve=r); return {promise,resolve}; };
const tick = () => new Promise(r=>setImmediate(r));
function harness(fetcher) {
  const elements=new Map(), streams=[], requests=[];
  const document={body:new Element(),createElement(){return new Element();},getElementById(id){if(!elements.has(id))elements.set(id,new Element());return elements.get(id);}};
  const context={document,sessionStorage:{getItem(){return null;}},setInterval(){},setTimeout(){},clearTimeout(){},Date,console,AbortController,AbortSignal:{timeout(){}},fetch:async(url,options)=>{requests.push([url,options]);return fetcher(url,options);},EventSource:class {constructor(url){this.url=url;streams.push(this);}close(){this.closed=true;}}};
  vm.createContext(context);vm.runInContext(source,context);
  return {context,document,streams,requests,e:id=>document.getElementById(id),run:code=>vm.runInContext(code,context)};
}
const json=value=>({ok:true,json:async()=>value});
const snapshot=(id,status)=>({id,status,mode:'agentscope',started_at:'2026-12-09T10:00:00+08:00',...(status==='succeeded'?{finished_at:'2026-12-09T10:01:00+08:00',reports:{html:'/reports/html'}}:{}),summary:{company_name:'加载验证企业',report_period:'2025',scenario:'贷前尽调'},nodes:[{key:'industry',label:'行业分析',upstream:[]}],workflow:{industry:[['data','准备接口'],['skill_step:0','数据验证']]}});
const event=(id,step,status)=>({id,agent:step==='job'?'system':'industry',step,status,message:status==='succeeded'?'已完成':'正在核对行业',time:'2026-12-09T10:00:10+08:00'});
async function main(){
  const first=deferred(),history=deferred();let polls=0;
  const old=harness(url=>url.endsWith('?history=1')?history.promise:++polls===1?first.promise:Promise.resolve(json(snapshot('old','succeeded'))));
  const loading=old.run("activeJob='old';loadInvestigation(activeJob)");
  assert.equal(old.document.body.dataset.loadingInvestigation,'true');
  assert.equal(old.e('investigation-loading-title').textContent,'正在加载调查记录…');
  assert.equal(old.e('agent-list').children.length,0,'no fabricated industry node before metadata');
  assert.equal(old.streams.length,0,'no SSE before metadata or history');
  first.resolve(json(snapshot('old','succeeded')));await tick();
  assert.equal(old.document.body.dataset.loadingInvestigation,'true','snapshot alone cannot reveal zero-progress replay');
  assert.ok(old.e('investigation-loading-message').textContent.includes('不会重新启动'));
  history.resolve(json({events:[event(1,'agent','running'),event(2,'agent','succeeded'),event(3,'job','succeeded')],cursor:3}));
  await loading;
  assert.equal(old.document.body.dataset.loadingInvestigation,undefined);
  assert.equal(old.e('investigation-loading').hidden,true);
  assert.equal(old.e('job-state').hidden,true);
  assert.equal(old.document.title,'加载验证企业 · 尽调工作台');
  assert.equal(old.e('agent-detail-title').textContent,'行业分析');
  assert.equal(old.e('execution-complete-actions').hidden,false);
  assert.equal(old.streams.length,0,'completed tasks need no live stream');
  assert.equal(old.run("agents.get('industry').status"),'succeeded');
  assert.ok(old.requests.every(([,opts])=>!opts.method),'opening old workbench never POSTs');
  const current=harness(url=>Promise.resolve(json(url.endsWith('?history=1')?{events:[event(1,'agent','running')],cursor:1}:snapshot('new','running'))));
  await current.run("activeJob='new';loadInvestigation(activeJob)");
  assert.equal(current.document.body.dataset.loadingInvestigation,undefined);
  assert.equal(current.run("agents.get('industry').status"),'running');
  assert.equal(current.e('execution-complete-actions').hidden,true);
  assert.equal(current.e('job-state').hidden,true);
  assert.equal(current.streams.length,1);
  assert.equal(current.streams[0].url,'/api/jobs/new/events?after=1','subscribe after replay cursor to avoid duplicates and gaps');
  current.streams[0].onmessage({data:JSON.stringify(event(2,'skill_step:0','running'))});
  assert.ok(current.e('agent-summary').textContent.includes('正在核对行业'),'new task displays actual incoming work');
  let broken=true;
  const retry=harness(url=>{if(broken)throw Error('测试网络中断');return Promise.resolve(json(url.endsWith('?history=1')?{events:[],cursor:0}:snapshot('retry','queued')));});
  await retry.run("activeJob='retry';loadInvestigation(activeJob)");
  assert.equal(retry.e('job-title').textContent,'调查记录加载失败');
  assert.equal(retry.e('retry-status').hidden,false);
  assert.equal(retry.e('live-workspace').hidden,true,'failed load does not expose an empty pipeline');
  assert.equal(retry.document.body.dataset.loadingInvestigation,undefined);
  broken=false;await retry.run("loadInvestigation(activeJob)");
  assert.equal(retry.streams.length,1,'load retry restores live subscription');
  const missing=harness(()=>Promise.resolve({ok:false,status:404,json:async()=>({error:'调查不存在'})}));
  await missing.run("activeJob='missing';loadInvestigation(activeJob)");
  assert.equal(missing.streams.length,0);
  assert.equal(missing.e('live-workspace').hidden,true);
  assert.equal(missing.run('activeJob'),'missing','missing task cannot fall back to another record');
  // 首页提交路径：进入执行阶段必须隐藏录入引导空状态，轮询运行中也不得重新显示。
  const intake=harness(url=>Promise.resolve(json(url.endsWith('?history=1')?{events:[],cursor:0}:snapshot('intake','running'))));
  intake.e('empty-state').hidden=false;
  const intakeLoad=intake.run("activeJob='intake';loadInvestigation(activeJob)");
  assert.equal(intake.e('empty-state').hidden,true,'entering execution hides the intake empty state immediately');
  await intakeLoad;
  assert.equal(intake.e('empty-state').hidden,true,'running poll never brings the intake empty state back');
  assert.equal(intake.e('live-workspace').hidden,false,'running task reveals the live workspace after load');
  // 录入页固定视口：仅作用于未开始的录入阶段，排除流水线/报告/资料库；表单面板自身滚动。
  const css = fs.readFileSync(path.join(__dirname,'../../main/resources/app.css'),'utf8');
  const intakeSel = 'body:has(#phase-input.active):not(.is-investigating):not(.is-report-stage):not(.is-library-view)';
  assert.ok(css.includes(intakeSel + ' { height:100dvh; overflow:hidden; }'),
    'intake page locks the viewport without affecting pipeline/report/library stages');
  assert.ok(css.includes(intakeSel + ' .result-panel { height:100%; min-height:0; overflow:auto; }'),
    'intake form and result panels scroll internally');
  console.log('PASS completed/new workbench loading, history boundary, retry, missing-task isolation, intake empty-state hide and intake viewport lock');
}
main().catch(error=>{console.error(error);process.exitCode=1;});
