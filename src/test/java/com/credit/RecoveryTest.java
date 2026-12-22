package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import com.credit.agent.Agents;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.Toolbox;
import com.credit.agent.Checkpoint;
import com.credit.agent.Skills;
import com.credit.pipeline.Analysis;
import com.credit.job.JobStore;

import static com.credit.support.Support.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public class RecoveryTest {
    static void check(boolean condition,String name) { if (!condition) throw new AssertionError(name); }
    static HttpResponse<String> action(String url,Object body) throws Exception {
        return CreditIntegrationTest.CLIENT.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }
    public static void main(String[] args) throws Exception {
        var req = new Request("DEMO001","断点验证企业","2025","贷前尽调","tester","agentscope",map());
        var root = Files.createTempDirectory("recovery-");
        var first = new Job(req,root);
        var box = new Toolbox(node("industry"),req);
        AgentScopeAgent.prepareRequiredData(box,first.trail);
        var cp = new Checkpoint(first.trail,box,Map.of(),Map.of());
        var steps = Skills.steps(box.node);
        for (int i=0;i<2;i++)
            box.skillStepEvents.add(map("step",steps.get(i).id(),"summary","之前的结果","status","succeeded"));
        cp.save(null);
        for (int i=0;i<4;i++) {
            var next = new AuditTrail(root.resolve("check-"+i),req);
            next.parent=first.trail.root;
            var other = new Toolbox(box.node,req);
            AgentScopeAgent.prepareRequiredData(other,next);
            if (i==1) { next.retryAgent="industry";next.retryStep=steps.get(1).id(); }
            if (i==3) obj(other.preparedData.get("query_financial_data")).put("new_snapshot",true);
            var restore = new Checkpoint(next,other,i==2?Map.of("changed","yes"):Map.of(),Map.of());
            check(restore.restore()==null && other.skillStepEvents.size()==Math.max(0,2-i),"step resume "+i);
        }
        var runtime = new ModelRuntime(Map.of("LLM_MAX_CONCURRENCY","1","LLM_TIMEOUT_SECONDS","90"));
        check(runtime.timeoutSeconds==90 && runtime.slots.tryAcquire() && !runtime.slots.tryAcquire(),"model limits");
        runtime.record("industry",25,true,new io.agentscope.core.model.ChatUsage(10,5,1.0));
        runtime.record("industry",15,false,null);
        var usage = obj(obj(runtime.snapshot()).get("industry"));
        check(usage.get("usage_unavailable").equals(1) && usage.get("duration_ms").equals(40)
                && usage.get("input_tokens").equals(10) && usage.get("output_tokens").equals(5),"reported tokens only");
        var revisions = new com.credit.guard.Revisions();
        for (int i=0;i<10;i++) check(!revisions.stalled("progress"+i,List.of("a")),"no fixed attempt limit");
        for (int i=0;i<4;i++) check(revisions.stalled("stuck",List.of("a"))==(i==3),"stall detector");
        first.trail.partial=Map.of("industry",new Agents.Result("独立报告",box));
        first.artifacts=Analysis.partial(first.trail,first.started);
        first.status=first.trail.outcome;
        new JobStore(root).save(first);
        var app = new Main(root,Map.of("JOB_CONCURRENCY","1"));
        var server=CreditIntegrationTest.server(app);
        String base="http://127.0.0.1:"+server.getAddress().getPort();
        var gate=new CountDownLatch(1);
        app.runner.submit(() -> { gate.await();return null; });
        try {
            String url=base+"/api/jobs/"+first.id;
            var snapshot=app.snapshot(app.jobs.get(first.id));
            check("partial".equals(snapshot.get("status")) && !snapshot.containsKey("reports")
                    && obj(snapshot.get("drafts")).size()==1,"partial persisted without formal delivery");
            check(CreditIntegrationTest.get(base,"/api/jobs/"+first.id+"/reports/industry").body().contains("仅供人工复核"),"draft labeled");
            check(action(url+"/resume",map("agent","financial","step","skill_step:1")).statusCode()==400,"prefetch recovery remains report-level");
            var job=action(url+"/resume",map("agent","industry","step",steps.get(1).id()));
            String id=str(obj(parse(job.body())).get("id"));
            check(job.statusCode()==202 && !id.equals(first.id) && first.id.equals(app.jobs.get(id).parentId),"child job");
            check(action(url+"/resume",map()).statusCode()==409,"single admission");
            check(action(base+"/api/jobs/"+id+"/cancel",map()).statusCode()==202,"stop accepted");
            gate.countDown();
            app.runner.submit(()->{}).get(5,TimeUnit.SECONDS);
            check("cancelled".equals(app.jobs.get(id).status),"cancelled before model");
            check("cancelled".equals(obj(parse(Files.readString(root.resolve(id+"/summary.json")))).get("status")),"stop persisted");
        } finally {gate.countDown();server.stop(0);app.runner.shutdownNow();}
        System.out.println("PASS checkpoint reuse and invalidation, partial recovery, manual retry, stop and stall detection");
    }
}
