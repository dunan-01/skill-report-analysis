package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;

import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Credit-system HTTP entry, idempotency, durable task links, and exact task-page binding. */
public class CreditIntegrationTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static final HttpClient CLIENT=HttpClient.newHttpClient();
    static HttpResponse<String> post(String base,Object body,String key)throws Exception{
        var b=HttpRequest.newBuilder(URI.create(base+"/api/jobs")).header("Content-Type","application/json");
        if(key!=null)b.header("Idempotency-Key",key);
        return CLIENT.send(b.POST(HttpRequest.BodyPublishers.ofString(json(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    static HttpResponse<String> get(String base,String path)throws Exception{return CLIENT.send(HttpRequest.newBuilder(URI.create(base+path)).GET().build(),HttpResponse.BodyHandlers.ofString());}
    static HttpServer server(Main app)throws Exception {var s=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);s.createContext("/",app::handle);s.start();return s;}
    public static void main(String[]args)throws Exception {
        for (String[] argsWithMode : List.of(new String[]{"--cli","--mode","offline"},new String[]{"--cli","--mode=offline"})) {
            try {
                com.credit.web.Cli.parse(argsWithMode);
                throw new AssertionError("CLI accepted offline");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("agentscope"),"CLI rejects removed mode");
            }
        }
        var root=Files.createTempDirectory("credit-integration-");
        var model=new ModelStub(new Request("DEMO001","信贷接口验证企业","2025","贷前尽调","credit-user","agentscope",map()));
        var env=new HashMap<>(model.env());
        env.putAll(Map.of("PUBLIC_BASE_URL","https://risk.internal.example","LLM_API_KEY","DO_NOT_PERSIST_CONFIG","JOB_CONCURRENCY","1"));
        var app=new Main(root,env);var http=server(app);String base="http://127.0.0.1:"+http.getAddress().getPort();
        var gate=new CountDownLatch(1);app.runner.submit(()->{try{gate.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        var request=map("request_id","LOAN-2026-001","company_id","DEMO001","company_name","信贷接口验证企业","report_period","2025","scenario","贷前尽调","operator","credit-user","mode","agentscope");
        String id;
        try {
            var invalidMode=new LinkedHashMap<>(request);
            invalidMode.put("mode","offline");
            check(post(base,invalidMode,null).statusCode()==400 && app.jobs.isEmpty(),"reject offline before job creation");
            var home=get(base,"/").body();
            check(!home.contains("离线预览")&&!home.contains("name=\"mode\""),"no mode picker");
            var created=post(base,request,null);check(created.statusCode()==202,"new request immediately accepted");
            var response=obj(parse(created.body()));id=str(response.get("job_id"));
            check(id.matches("[0-9a-f]{32}")&&response.get("id").equals(id),"legacy id and new job_id identify same task");
            check(response.get("status").equals("queued")&&app.jobs.get(id).trail.after(0).isEmpty(),"HTTP returns before the blocked investigator runs");
            check(response.get("workbench_url").equals("https://risk.internal.example/workbench/"+id),"browser-facing URL uses configured public origin");
            check(created.headers().firstValue("Location").orElseThrow().equals(response.get("status_url")),"Location points to status resource");
            check(Files.isRegularFile(root.resolve(id+"/job.json")),"accepted task persisted before response");
            check(!Files.readString(root.resolve(id+"/job.json")).contains("DO_NOT_PERSIST_CONFIG"),"configuration secrets not persisted");
            var replay=post(base,request,null);var repeated=obj(parse(replay.body()));
            check(replay.statusCode()==200&&repeated.get("reused").equals(true)&&repeated.get("job_id").equals(id)&&app.jobs.size()==1,"same request id reuses task while pending");
            var conflicting=new LinkedHashMap<>(request);conflicting.put("company_id","DEMO002");
            check(post(base,conflicting,null).statusCode()==409,"same request id cannot change company");
            var next=new LinkedHashMap<>(request);next.put("request_id","LOAN-2026-002");
            check(post(base,next,null).statusCode()==409,"configured job concurrency limit preserved");
            check(post(base,request,"DIFFERENT-ID").statusCode()==400,"header and body idempotency identifiers must agree");
            var page=get(base,"/workbench/"+id);
            check(page.statusCode()==200&&page.body().contains("data-job-id=\""+id+"\"")&&page.body().contains("class=\"task-workbench\""),"workbench route binds identity without form parameters");
            check(page.body().contains("type=\"module\" src=\"/app.js"),"workbench loads the ES module entry");
            var module=get(base,"/js/state.js");
            check(module.statusCode()==200&&module.body().contains("workbenchState"),"frontend modules served without a build step");
            check(get(base,"/js/unknown.js").statusCode()==404,"unknown module path is rejected");
            String unknown="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            check(get(base,"/workbench/"+unknown).body().contains("data-job-id=\""+unknown+"\""),"missing job page keeps requested identity rather than another task");
            check(get(base,"/api/jobs/"+unknown).statusCode()==404,"unknown investigation status is explicit");
            gate.countDown();app.runner.shutdown();check(app.runner.awaitTermination(30,TimeUnit.SECONDS),"AgentScope execution finishes");
            check(app.jobs.get(id).status.equals("succeeded"),"all enabled skills still complete");
            check(app.jobs.get(id).trail.after(0).stream().filter(e->str(e.get("step")).startsWith("skill_step:") && "running".equals(e.get("status"))).count()==14,"all 26 execution units started");
            var summary=obj(parse(Files.readString(app.jobs.get(id).artifacts.get("summary"))));
            check(obj(summary.get("model_usage")).size()==NODES.size() && arr(summary.get("limited_agents")).isEmpty(),
                    "all agents call model and deliver without fallback");
            var actualReview=obj(parse(Files.readString(app.jobs.get(id).artifacts.get("redline_review"))));
            String actualReport=Files.readString(app.jobs.get(id).artifacts.get("due_diligence"));
            check(Boolean.TRUE.equals(actualReview.get("report_bound")) && arr(actualReview.get("items")).size()==7,"shared review");
            for (Object item:arr(actualReview.get("items"))) {
                var rule=obj(item);
                check(actualReport.lines().filter(line->line.startsWith("| "+rule.get("code")+" | ") &&
                        line.contains("| "+rule.get("status_label")+" |")).count()==1,"one matching status "+rule.get("code"));
            }
            var context=obj(parse(resource("skill-context.json")));
            int expectedCalls=0;
            for(var n:NODES){
                int deterministic=arr(obj(context.get("deterministic_steps")).get(n.key())).size();
                if(n.strategy().direct()) {
                    check(((Number)obj(obj(summary.get("model_usage")).get(n.key())).get("calls")).intValue()==1,"one direct call "+n.key());
                    continue;
                }
                expectedCalls+=com.credit.agent.Skills.steps(n).size()-deterministic;
            }
            check(obj(summary.get("model_usage")).values().stream()
                    .mapToInt(m->((Number)obj(m).get("calls")).intValue()).sum()==expectedCalls+NODES.size(),
                    "analysis calls + 9 writers");
            for(var n:NODES) {
                var report=Files.readString(app.jobs.get(id).artifacts.get(n.key()));
                check(report.split("## 数据来源\\n",-1).length==2 && report.split("## 免责声明",-1).length==2
                        && report.contains("模拟数据") && !report.contains("上游财务分析报告"),"one generated disclosure "+n.key());
                var sources=obj(parse(Files.readString(root.resolve(id+"/diagnostics/"+n.key()+"/sources.json"))));
                if(n.key().equals("risk_evidence"))check(obj(sources.get("endpoints")).keySet().equals(Set.of("financial_info")),"only financial endpoint");
                var data=obj(parse(Files.readString(root.resolve(id+"/handoffs/"+n.key()+".json"))));
                var steps=arr(data.get("steps"));
                if(n.strategy().direct()) {
                    var sections=steps.stream().map(x->obj(x)).filter(x->"validated_report".equals(x.get("summary_origin"))).toList();
                    check(!sections.isEmpty() && sections.stream().allMatch(x->str(x.get("step")).startsWith("report_section:")
                            && report.contains(str(x.get("summary")))),"traceable report sections "+n.key());
                    if(n.key().equals("risk_extraction"))
                        check(obj(sources.get("upstream")).containsKey("financial") && obj(sources.get("endpoints")).keySet().equals(Set.of("element_business")),
                                "financial handoff is distinct from local acquisition");
                }
                check(n.key().equals(data.get("agent")) && steps.stream().filter(x->str(obj(x).get("step")).startsWith("skill_step:")).count()==com.credit.agent.Skills.steps(n).size()
                        && !data.containsKey("legacy_report"),"structured handoff "+n.key());
            }
            var status=obj(parse(get(base,"/api/jobs/"+id).body()));
            check(status.get("request_id").equals("LOAN-2026-001")&&obj(status.get("reports")).size()==NODES.size()+1,"credit identifier and enabled reports exposed");
            check(get(base,"/api/jobs/"+id+"/events").body().contains("调查完成"),"SSE replay remains usable");
            var history=obj(parse(get(base,"/api/jobs/"+id+"/events?history=1").body()));
            check(arr(history.get("events")).stream().anyMatch(e->"job".equals(obj(e).get("step"))&&"succeeded".equals(obj(e).get("status"))),"finite history restores terminal event without starting SSE");
            check(((Number)history.get("cursor")).intValue()==app.jobs.get(id).trail.after(0).size(),"history cursor identifies replay boundary");
            check(get(base,"/workbench/"+id).body().contains("data-loading-investigation=\"true\""),"task HTML starts in loading state before JavaScript executes");
            check(app.jobs.size()==1&&app.jobs.get(id).status.equals("succeeded"),"history reads never restart investigation");
        }finally{gate.countDown();http.stop(0);app.runner.shutdownNow();model.close();}
        // Only archived tasks may carry the retired mode.
        var legacy = new Job(new Request("OLD","历史企业","2025","贷前尽调","tester","offline",map()),root);
        legacy.status="succeeded";
        var oldReport=legacy.trail.root.resolve("industry.md");
        var oldHtml=legacy.trail.root.resolve("report.html");
        write(oldReport,"# 历史模拟报告");
        write(oldHtml,"<p>历史模拟报告</p>");
        legacy.artifacts=Map.of("html",oldHtml,"industry",oldReport);
        app.jobStore.save(legacy);
        var before=InvestigationQaTest.fingerprints(root.resolve(id));
        var restored=new Main(root,env);var restoredHttp=server(restored);String restoredBase="http://127.0.0.1:"+restoredHttp.getAddress().getPort();
        try {
            var oldUrl="/api/jobs/"+legacy.id;
            var historical=obj(parse(get(restoredBase,oldUrl).body()));
            check("offline".equals(historical.get("mode")) && Boolean.FALSE.equals(historical.get("can_resume")),
                    "preserve original preview status after restart");
            check(get(restoredBase,oldUrl+"/reports/industry").body().contains("历史模拟报告"),"legacy artifact readable");
            check(RecoveryTest.action(restoredBase+oldUrl+"/resume",map()).statusCode()==409,"legacy preview cannot restart");
            check(restored.jobs.get(id).status.equals("succeeded"),"completed task survives server restart");
            check(get(restoredBase,"/api/jobs/"+id+"/reports/html").body().contains("信贷接口验证企业"),"report accessible through same task id after restart");
            check(obj(parse(get(restoredBase,"/api/jobs/"+id+"/qa/context").body())).get("report_count").equals(NODES.size()),"read-only QA available for restored reports");
            var reused=post(restoredBase,request,null);
            check(reused.statusCode()==200&&obj(parse(reused.body())).get("job_id").equals(id),"request-id deduplication survives restart");
            check(before.equals(InvestigationQaTest.fingerprints(root.resolve(id))),"viewing/reusing completed task never changes archived files");
        }finally{restoredHttp.stop(0);restored.runner.shutdownNow();}
        // A restart does not silently rerun interrupted investigations.
        var interruptedRoot=Files.createTempDirectory("credit-interrupted-");var original=new Main(interruptedRoot,Map.of());
        var r=Request.validate(map("company_id","DEMO002","company_name","中断任务","report_period","2025","scenario","贷前尽调","operator","credit-user","mode","agentscope"));
        var interrupted=new Job("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",r,interruptedRoot,now(),"LOAN-INTERRUPTED");
        interrupted.status="running";original.jobStore.save(interrupted);original.runner.shutdownNow();
        var recovered=new Main(interruptedRoot,Map.of());
        try {
            var j=recovered.jobs.get(interrupted.id);
            check(j.status.equals("failed")&&j.error.contains("未自动重跑"),"interrupted task explicitly failed on recovery");
            check(recovered.submit(r,"LOAN-INTERRUPTED").reused(),"retry old identifier cannot silently rerun interrupted job");
        }finally{recovered.runner.shutdownNow();}
        // Missing mode defaults to the real AgentScope flow, not offline demo mode.
        var defaults=new Main(Files.createTempDirectory("credit-default-mode-"),Map.of());var defaultsHttp=server(defaults);
        var hold=new CountDownLatch(1);defaults.runner.submit(()->{try{hold.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        try {
            var data=new LinkedHashMap<>(request);data.remove("mode");data.remove("request_id");
            var response=post("http://127.0.0.1:"+defaultsHttp.getAddress().getPort(),data,"HEADER-REQUEST");
            String key=str(obj(parse(response.body())).get("id"));
            check(defaults.jobs.get(key).r.mode().equals("agentscope")&&defaults.jobs.get(key).requestId.equals("HEADER-REQUEST"),"real mode default and header idempotency key");
            check(obj(parse(response.body())).get("workbench_url").toString().startsWith("http://127.0.0.1:"),"unconfigured public URL derived from direct local request");
        }finally{defaultsHttp.stop(0);defaults.runner.shutdownNow();hold.countDown();defaults.runner.awaitTermination(10,TimeUnit.SECONDS);}
        for(String invalid:List.of("https://risk.example/prefix","https://user:password@risk.example","https://risk.example?token=x")){
            try{Main.validatePublicBaseUrl(invalid);throw new AssertionError("invalid public URL accepted");}catch(IllegalArgumentException expected){checks++;}
        }
        System.out.println("PASS "+checks+" credit-system integration assertions");
    }
}
