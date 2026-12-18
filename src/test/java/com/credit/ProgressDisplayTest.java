package com.credit;
import static com.credit.Support.*;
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
        Request offline=new Request(r.companyId(),r.companyName(),r.period(),r.scenario(),r.operator(),"offline",map());
        Map<String,String>reports=new LinkedHashMap<>();
        for(Node n:NODES)reports.put(n.key(),Agents.offline(n,offline,Map.of(),new AuditTrail(root.resolve("fixture-"+n.key()),offline)).report());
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
                for(var step:steps){
                    check(plan.contains(step.id()),"step in frontend plan");
                    int start=eventId(trail,step.id(),"running");check(start>last,"real skill order");
                    var ends=trail.after(start).stream().filter(e->step.id().equals(e.get("step"))&&Set.of("succeeded","limited","skipped").contains(e.get("status"))).toList();
                    check(ends.size()==1,"one terminal result per skill step");var end=ends.get(0);last=((Number)end.get("id")).intValue();
                    check(end.get("summary_origin").equals("model_reported")&&!arr(end.get("evidence_refs")).isEmpty(),"summary provenance and references");
                    check(Files.exists(Path.of(str(end.get("artifact_ref"))))&&end.get("parse_method").equals("native_structured"),"persisted official structured result");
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
                check(!writerRequests.isEmpty(),"separate report writer");
                if(n.key().equals("industry")) {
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
            check(NODES.size()==9,"nine enabled skills");
            check(NODES.stream().filter(n->n.upstream().isEmpty()).count()==3,"three independent roots");
            check(total==70,"all sixty-four enabled business steps executed");
            var details=map();for(Node n:NODES)details.put(n.key(),Skills.stepDetails(n));
            write(root.resolve("step-details.json"),json(details));
            write(root.resolve("events.json"),json(recorded));write(root.resolve("workflows.json"),json(workflows));
            System.out.println("PASS "+checks+" backend progress assertions; fixtures: "+root);
        }finally{server.stop(0);}
    }
}
