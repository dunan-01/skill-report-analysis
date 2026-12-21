package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.agent.Agents;
import com.credit.agent.Toolbox;
import com.credit.pipeline.AgentTeamPipeline;
import static com.credit.support.Support.*;
import io.agentscope.harness.agent.team.*;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import reactor.core.publisher.Mono;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public class FailureFinalizationTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    public static void main(String[]args)throws Exception {
        var r=new Request("DEMO001","失败收尾验证","2025","贷前尽调","tester","agentscope",map());
        var root=Files.createTempDirectory("failure-finalization-");var trail=new AuditTrail(root.resolve("blocked-team"),r);
        var fallbackTrail = new AuditTrail(root.resolve("fallback"), r);
        var timeout = new java.io.IOException("SDK", new TimeoutException());
        check(Agents.writerTimeout(new java.io.IOException("Model request timeout after PT10M")), "SDK timeout text");
        check(!Agents.writerTimeout(new CancellationException()), "cancel is not timeout");
        var box = new Toolbox(node("financial"), r);
        try {
            Agents.fallbackReport(timeout, node("financial"), box, fallbackTrail, root, 1);
            throw new AssertionError("empty steps cannot produce report");
        } catch (java.io.IOException expected) { check(expected == timeout, "preserve original timeout"); }
        box.skillStepEvents.add(map("message","资料验证","summary","资料不足\n\n已查询中国执行信息公开网\n\n保留独立摘要","status","limited",
                "missing_sources",List.of("行业代码")));
        var failure = new java.io.IOException("model authentication failed");
        try {
            Agents.fallbackReport(failure, node("financial"), box, fallbackTrail, root, 1);
            throw new AssertionError("non-timeout error must propagate");
        } catch (java.io.IOException expected) { check(expected == failure, "preserve non-timeout error"); }
        var results = new AgentTeamPipeline(List.of(node("financial"),node("risk_extraction")),
                new LocalTeamClient(new InMemoryStore()), (n,req,up,a,c) -> {
            if (n.key().equals("financial")) return Agents.fallbackReport(timeout, n, box, a, root, 2);
            check(Boolean.TRUE.equals(obj(parse(up.get("financial"))).get("requires_manual_review")) && up.get("financial").contains("行业代码"), "limited handoff");
            check(!up.get("financial").contains("中国执行信息公开网") && up.get("financial").contains("保留独立摘要"),"safe downstream paragraphs");
            return new Agents.Result("下游完成", new Toolbox(n, req));
        }).run(r, fallbackTrail, Map.of());
        check(results.get("financial").limited() && !results.get("risk_extraction").limited(), "limited upstream continues");
        check(Files.readString(root.resolve("fallback.md")).equals(results.get("financial").report()), "saved fallback");
        var limitedReport=results.get("financial").report();
        check(limitedReport.contains("保留独立摘要") && limitedReport.contains("行业代码")
                && limitedReport.contains("已隔离") && !limitedReport.contains("中国执行信息公开网"),"paragraph isolation");
        check(fallbackTrail.after(0).stream().anyMatch(e -> "financial".equals(e.get("agent"))
                && "agent".equals(e.get("step")) && "limited".equals(e.get("status"))), "limited audit");
        TeamClient base=new LocalTeamClient(new InMemoryStore());
        TeamClient blocked=(TeamClient)Proxy.newProxyInstance(TeamClient.class.getClassLoader(),new Class<?>[]{TeamClient.class},(p,m,a)->{
            if(m.getName().equals("completeTeam"))return Mono.never();
            try{return m.invoke(base,a);}catch(InvocationTargetException e){throw e.getCause();}
        });
        var nodes=List.of(node("industry"),node("risk_evidence"));
        long start=System.nanoTime();boolean rootFailure=false;
        try{new AgentTeamPipeline(nodes,blocked,(n,req,up,a,c)->{
            if(n.key().equals("industry"))throw new IllegalStateException("root-failure");
            Thread.sleep(30000);throw new IllegalStateException("unexpected");
        }).run(r,trail,Map.of());}catch(IllegalStateException e){rootFailure=e.getMessage().equals("root-failure");}
        check(rootFailure,"cleanup timeout does not mask original failure");
        check((System.nanoTime()-start)/1e9<12,"hung SDK cleanup bounded");
        check(trail.after(0).stream().anyMatch(e->"risk_evidence".equals(e.get("agent"))&&"agent".equals(e.get("step"))&&"cancelled".equals(e.get("status"))),"cancel lifecycle published without waiting for SDK cleanup");
        var app=new Main(root.resolve("http-jobs"),Map.of());
        try {
            var job=app.create(r);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(!Main.TERMINAL.contains(job.status)&&System.nanoTime()<deadline)Thread.sleep(50);
            check(job.status.equals("failed")&&job.finished!=null,"job finalizes despite missing model configuration");
            check(job.trail.after(0).stream().anyMatch(e->"job".equals(e.get("step"))&&"failed".equals(e.get("status"))),"terminal job event delivered");
        }finally{app.runner.shutdownNow();}
        System.out.println("PASS bounded SDK cleanup, cancellation lifecycle, original failure and final job status");
    }
}
