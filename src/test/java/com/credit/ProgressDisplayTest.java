package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.Agents;
import com.credit.agent.Skills;
import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Full SDK execution against a local model stub: all 70 real steps and isolated writers. */
public class ProgressDisplayTest {
    static int checks;
    static void check(boolean condition,String message){checks++;if(!condition)throw new AssertionError(message);}
    static int eventId(AuditTrail trail,String key,String status){return trail.after(0).stream().filter(e->key.equals(e.get("step"))&&status.equals(e.get("status"))).mapToInt(e->((Number)e.get("id")).intValue()).findFirst().orElseThrow();}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("credit-progress-test-");
        Request r=new Request("DEMO001","示例制造股份有限公司","2025","贷前尽调","tester","agentscope",map());
        Map<String,String>reports=new LinkedHashMap<>();
        for(Node n:NODES)reports.put(n.key(),ReportFixtures.report(n,r));
        var failedStep=new java.util.concurrent.atomic.AtomicInteger(-1);
        var injectBadEvidence = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicReference<Node>current=new AtomicReference<>();
        AtomicReference<Throwable>serverError=new AtomicReference<>();
        List<Map<String,Object>>requests=new ArrayList<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",x->{try{
            Map<String,Object>body=obj(parse(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            requests.add(body);
            if(requests.size()<8)write(root.resolve("request-"+current.get().key()+"-"+requests.size()+".json"),json(body));
            if(requests.size()==1)System.out.println("Stub request samples: "+root);
            var messages=arr(body.get("messages"));
            boolean writer=json(messages.get(0)).contains("最终客户报告撰写Agent");
            boolean queried=messages.stream().anyMatch(m->"tool".equals(obj(m).get("role")));
            Map<String,Object>message;
            String finish;
            // Deliberately never request business tools: reproduce the model that skipped lookup.
            if(!writer){
                // The official SDK requests structured output through its generate_response tool.
                String all=json(messages);
                var matches=java.util.regex.Pattern.compile("步骤(\\d+)：").matcher(all);int step=0;while(matches.find())step=Integer.parseInt(matches.group(1));
                String status=step==2?"insufficient_data":step==3?"not_applicable":"completed";
                String summary=current.get().label()+"："+(step==2?"资料不足，待核实。":step==3?"本项不适用。":"已整理本步骤证据。");
                var value=map("status",status,"summary",summary,"evidence_refs",List.of(Skills.onDemand(current.get().key()) ? "Skill参考资料" : Skills.tools(current.get().key()).get(0)));
                if (step==failedStep.get()) value.put("evidence_refs",List.of("E000000000000"));
                value=ModelStub.batch(all,value);
                if (injectBadEvidence.get() && value.containsKey("skill_step:4")) {
                    obj(value.get("skill_step:3")).put("evidence_refs",List.of("E000000000000"));
                    obj(value.get("skill_step:4")).put("summary","不得继承的后续结论");
                }
                String name=arr(body.get("tools")).stream().map(t->obj(obj(t).get("function"))).map(f->str(f.get("name"))).filter(n->n.equals("generate_response")).findFirst().orElse("");
                if(name.isEmpty()){message=map("role","assistant","content",json(value));finish="stop";}
                else {message=map("role","assistant","content",null,"tool_calls",List.of(map("id","result-"+step,"type","function","function",map("name",name,"arguments",json(map("response",value))))));finish="tool_calls";}
            } else {
                long writerCalls=requests.stream().filter(b->json(arr(b.get("messages")).get(0)).contains("最终客户报告撰写Agent")).count();
                if (writerCalls > 5) throw new AssertionError("unexpected repeated invalid test fixture");
                String report=current.get().key().equals("industry")&&writerCalls<=3 ? "普通正文，等待修正。" : reports.get(current.get().key());
                message=map("role","assistant","content",report);finish="stop";
            }
            byte[]data=json(map("choices",List.of(map("message",message,"finish_reason",finish)))).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,data.length);try(var out=x.getResponseBody()){out.write(data);}
        }catch(Throwable failure){serverError.set(failure);failure.printStackTrace();x.sendResponseHeaders(500,-1);x.close();}});server.start();
        try{
            Map<String,String>env=Map.of("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1","LLM_MODEL","progress-test","LLM_API_KEY","test","LLM_STREAM","false");
            Map<String,Object>workflows=Skills.workflows();List<Object>recorded=new ArrayList<>();int total=0;
            for(Node n:NODES){current.set(n);requests.clear();AuditTrail trail=new AuditTrail(root.resolve(n.key()),r);
                Agents.run(n,r,Map.of(),trail,env);
                if(serverError.get()!=null)throw new AssertionError(serverError.get());
                var steps=Skills.steps(n);total+=steps.size();
                List<String>plan=arr(workflows.get(n.key())).stream().map(row->str(arr(row).get(0))).toList();
                for(String tool:Skills.onDemand(n.key())?List.<String>of():Skills.tools(n.key())){
                    check(plan.indexOf("tool:"+tool)<plan.indexOf(steps.get(0).id()),"tool before step plan");
                    check(eventId(trail,"tool:"+tool,"succeeded")<eventId(trail,"report","running"),"query before writer");
                }
                int last=0;
                int deterministic=arr(obj(obj(parse(resource("skill-context.json"))).get("deterministic_steps")).get(n.key())).size();
                for(var step:steps){
                    check(plan.contains(step.id()),"step in frontend plan");
                    int start=eventId(trail,step.id(),"running");check(start>last,"real skill order");
                    var ends=trail.after(start).stream().filter(e->step.id().equals(e.get("step"))&&Set.of("succeeded","limited","skipped").contains(e.get("status"))).toList();
                    check(ends.size()==1,"one terminal result per skill step");var end=ends.get(0);last=((Number)end.get("id")).intValue();
                    boolean javaStep="java_deterministic".equals(end.get("parse_method"));
                    if(javaStep) check("java_rule".equals(end.get("summary_origin")),"java rule provenance "+n.key()+"/"+step.id());
                    else check(end.get("summary_origin").equals("model_reported")&&!arr(end.get("evidence_refs")).isEmpty(),"summary provenance and references");
                    check(Files.exists(Path.of(str(end.get("artifact_ref")))) && (javaStep||"native_structured".equals(end.get("parse_method"))),"persisted structured result");
                }
                check(last<eventId(trail,"report","running"),"all steps finish before final writing");
                if (Skills.onDemand(n.key())) {
                    var required=DataProvider.configured(Map.of()).requiredTools(n.key());
                    for(String tool:required) check(eventId(trail,"tool:"+tool,"succeeded")<eventId(trail,steps.get(0).id(),"running"),"required data guaranteed before first model step");
                    check(trail.after(0).stream().filter(e->str(e.get("step")).startsWith("tool:")).allMatch(e->"required_tool".equals(e.get("execution_origin"))&&required.contains(str(e.get("step")).substring(5))),"no optional automatic query when model does not request tools");
                    check(json(requests.get(0)).contains("queried_data"),"required results reach first step");
                    check(json(requests.get(0)).contains("本技能允许自主选择的工具"),"skill-level permissions supplied");
                } else {
                check(trail.after(0).stream().filter(e->str(e.get("step")).startsWith("tool:")).allMatch(e->e.get("parent_step").equals("data") && e.get("execution_origin").equals("preflight")),"skipped model lookups are covered by real audited preflight calls");
                for(String tool:Skills.tools(n.key())) check(eventId(trail,"tool:"+tool,"succeeded")<eventId(trail,steps.get(0).id(),"running"),"all required data precedes the very first business step");
                check(json(requests.get(0)).contains("程序已真实执行的前置工具结果"),"analyst receives the actual tool responses even if it never requests tools");
                }
                check(trail.after(0).stream().filter(e->str(e.get("step")).startsWith("skill_step:")&&e.get("status").equals("running")).allMatch(e->!arr(e.get("step_focus")).isEmpty()),"every current step has actual planned checks");
                check(eventId(trail,"report","succeeded")<eventId(trail,"validation","running"),"report before validation");
                var writerRequests=requests.stream().filter(b->json(arr(b.get("messages")).get(0)).contains("最终客户报告撰写Agent")).toList();
                var checksByGroup=arr(obj(obj(parse(resource("skill-context.json"))).get("step_groups")).get(n.key()));
                int saved=checksByGroup.stream().mapToInt(g->arr(g).size()-1).sum();
                check(requests.size()-writerRequests.size()==steps.size()-saved-deterministic,"exact batch count "+n.key());
                for(var request:requests) {
                    var messages=arr(request.get("messages"));
                    check(messages.stream().noneMatch(m->"assistant".equals(obj(m).get("role"))),"fresh session "+n.key());
                }
                check(!writerRequests.isEmpty(),"separate report writer");
                if (n.key().equals("related_party") || n.key().equals("financial")) {
                    var firstTools=json(requests.get(0).get("tools"));
                    String supplemental=n.key().equals("financial") ? "calculate_financial_indicators" : "get_transaction_flows";
                    check(firstTools.contains(supplemental),"omitted results remain queryable via SDK");
                    for (String tool:Skills.tools(n.key())) if (!tool.equals(supplemental))
                        check(!firstTools.contains(tool),"do not offer a duplicate query "+tool);
                }
                if(n.key().equals("industry")) {
                    var firstSystem=json(arr(requests.get(0).get("messages")).get(0));
                    check(firstSystem.contains("行业分析标准框架") && firstSystem.contains("数据源与质量要求")
                            && !firstSystem.contains("产业链分析方法"),"merged SDK request scoped references");
                    check(writerRequests.size()==4,"fourth draft succeeds after three invalid drafts");
                    check(trail.after(0).stream().filter(e->"validation".equals(e.get("step")) && "retrying".equals(e.get("status"))).count()==3,"no final failure on third attempt");
                    String lastPrompt=json(writerRequests.get(3).get("messages"));
                    check(lastPrompt.contains("step_results") && lastPrompt.split("普通正文，等待修正。",-1).length==2,"only latest draft and source snapshot are retained");
                }
                if(n.key().equals("enterprise_warning"))check(json(writerRequests.get(0)).contains("风险预警汇总")&&json(writerRequests.get(0)).contains("风险事件明细")&&json(writerRequests.get(0)).contains("详细版"),"warning writer receives original detailed template");
                var firstMessages=arr(writerRequests.get(0).get("messages"));
                check(firstMessages.stream().noneMatch(m->"tool".equals(obj(m).get("role"))),"writer starts with fresh history");
                check(json(firstMessages).contains("step_results"),"writer receives step snapshot");
                if(n.key().equals("financial")){
                    check(!json(requests.get(0)).contains("【最终交付规则"),"financial writing rules excluded from analysis calls");
                    check(json(firstMessages).contains("【最终交付规则"),"financial writing rules retained in final writer only");
                    check(!json(requests.get(0)).contains("${CLIENT_REPORT_RULES}"),"no unresolved placeholder");
                    check(json(firstMessages).contains("delivery_years")&&json(firstMessages).contains("2023")&&json(firstMessages).contains("2024"),"writer receives three-year scope");
                }
                int beforeRestore = requests.size();
                var restored = new AuditTrail(root.resolve("restored-"+n.key()),r);
                restored.parent=trail.root;
                Agents.run(n,r,Map.of(),restored,env);
                check(requests.size()==beforeRestore,"reusing validated "+n.key()+" needs no model call");
                recorded.addAll(trail.after(0));
            }
            current.set(node("risk_evidence"));
            requests.clear();
            injectBadEvidence.set(true);
            var retryTrail = new AuditTrail(root.resolve("batch-retry"),r);
            var retryResult = Agents.run(current.get(),r,Map.of(),retryTrail,env);
            injectBadEvidence.set(false);
            check(requests.size()==7 && requests.stream().filter(b->json(b).contains("【合并检查】")).count()==1,
                    "one batch, single correction and fresh dependent check");
            check(retryTrail.after(0).stream().filter(e->"retrying".equals(e.get("status"))).map(e->e.get("step"))
                    .toList().equals(List.of("skill_step:3")),"retry only invalid member");
            check(!retryResult.limited() && !json(retryResult.toolbox().skillStepEvents).contains("不得继承的后续结论"),
                    "discard later batch claims after invalid evidence");
            current.set(node("related_party"));
            for (int id:List.of(4,1)) {
                requests.clear();
                failedStep.set(id);
                var local=new AuditTrail(root.resolve("step-failure-"+id),r);
                var result=Agents.run(current.get(),r,Map.of(),local,env);
                check(result.limited()==(id==1),"only core failure restricts an otherwise validated report");
                check(result.report().contains("调查限制及待核实事项") && !result.report().contains("受限交付") && result.report().contains("综合判断待核实")==result.limited(),"delivery notice");
                check(result.toolbox().failedSteps().equals(List.of("skill_step:"+id)),"isolate exactly one step");
                check(requests.stream().filter(b->json(b).contains("上次结果未通过校验")).count()==1,"one correction only");
                check(!Files.exists(local.root.resolve("checkpoints/related_party.json")),"never reuse degraded conclusions");
            }
            failedStep.set(-1);
            // A delivered job with no checkpoints must still rerun only the selected agent.
            var app = new Main(root.resolve("jobs"), env);
            try {
                var original = new com.credit.job.Job(r,app.root);
                original.status="succeeded";
                original.artifacts=new LinkedHashMap<>();
                for (Node n:NODES) {
                    Path file=original.trail.root.resolve(n.key()+".md");
                    write(file,"原稿-"+n.key());
                    original.artifacts.put(n.key(),file);
                }
                write(original.trail.root.resolve("handoffs/equity.json"),json(map("version",1,"agent","equity",
                        "steps",List.of(map("step","skill_step:1","summary","结构化股权交接样例")),
                        "report_sha256",sha("原稿-equity"))));
                var summary=original.trail.root.resolve("summary.json");
                write(summary,json(map("limited_agents",List.of("industry"),"input_data",map("record_count",42))));
                original.artifacts.put("summary",summary);
                original.trail.emit("due_diligence","skill_step:0","succeeded","步骤 0","summary","原始摘要");
                current.set(node("related_party"));
                requests.clear();
                var child=app.resume(original,"related_party","").job();
                app.runner.shutdown();
                check(app.runner.awaitTermination(40,java.util.concurrent.TimeUnit.SECONDS),"single rerun timeout");
                check("succeeded".equals(child.status),"single rerun delivered");
                var delivery=obj(app.snapshot(child).get("summary"));
                check(arr(delivery.get("limited_agents")).contains("industry") && obj(delivery.get("agents")).size()==9,
                        "status exposes inherited delivery flags without raw reports");
                var events=child.trail.after(0);
                check(events.stream().filter(e->"running".equals(e.get("status")) && !"system".equals(e.get("agent")))
                        .allMatch(e->"related_party".equals(e.get("agent"))),"no other agent started");
                check(events.stream().filter(e->"agent".equals(e.get("step")) && Boolean.TRUE.equals(e.get("reused"))).count()==8,"8 inherited");
                check(json(requests).contains("原稿-financial"),"legacy upstream used");
                check(json(requests).contains("结构化股权交接样例") && !json(requests).contains("原稿-equity"),
                        "structured upstream replaces report text");
                check(Files.readString(original.artifacts.get("related_party")).equals("原稿-related_party"),"source unchanged");
                for(Node n:NODES)if(!n.key().equals("related_party"))
                    check(Files.readString(child.artifacts.get(n.key())).equals("原稿-"+n.key()),"unchanged "+n.key());
                var merged=obj(parse(Files.readString(child.artifacts.get("summary"))));
                check(arr(merged.get("limited_agents")).contains("industry") && obj(merged.get("input_data")).get("record_count").equals(42),"preserve limits and financial metadata");
                check("related_party".equals(app.snapshot(child).get("single_agent")),"target exposed");
                Files.delete(original.artifacts.get("industry"));
                try {app.resume(original,"related_party","");throw new AssertionError("missing inherited report");}
                catch(IllegalStateException expected){check(expected.getMessage().contains("不完整"),"never fall back to DAG");}
            } finally {app.shutdown();}
            check(NODES.size()==9,"nine enabled skills");
            check(NODES.stream().filter(n->n.upstream().isEmpty()).count()==5,"five independent roots");
            check(total==70,"all sixty-four enabled business steps executed");
            var details=map();for(Node n:NODES)details.put(n.key(),Skills.stepDetails(n));
            write(root.resolve("step-details.json"),json(details));
            write(root.resolve("events.json"),json(recorded));write(root.resolve("workflows.json"),json(workflows));
            System.out.println("PASS "+checks+" backend progress assertions; fixtures: "+root);
        }finally{server.stop(0);}
    }
}
