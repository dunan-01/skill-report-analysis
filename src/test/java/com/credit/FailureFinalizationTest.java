package com.credit;
import static com.credit.Support.*;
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
        var box = new Toolbox(node("industry"), r);
        try {
            Agents.fallbackReport(timeout, node("industry"), box, fallbackTrail, root, 1);
            throw new AssertionError("empty steps cannot produce report");
        } catch (java.io.IOException expected) { check(expected == timeout, "preserve original timeout"); }
        box.skillStepEvents.add(map("message","资料验证","summary","资料不足","status","limited",
                "missing_sources",List.of("行业代码")));
        var failure = new java.io.IOException("model authentication failed");
        try {
            Agents.fallbackReport(failure, node("industry"), box, fallbackTrail, root, 1);
            throw new AssertionError("non-timeout error must propagate");
        } catch (java.io.IOException expected) { check(expected == failure, "preserve non-timeout error"); }
        var results = new AgentTeamPipeline(List.of(node("industry"),node("due_diligence")),
                new LocalTeamClient(new InMemoryStore()), (n,req,up,a,c) -> {
            if (n.key().equals("industry")) return Agents.fallbackReport(timeout, n, box, a, root, 2);
            check(up.get("industry").contains("须人工复核") && up.get("industry").contains("行业代码"), "limited handoff");
            return new Agents.Result("下游完成", new Toolbox(n, req));
        }).run(r, fallbackTrail, Map.of());
        check(results.get("industry").limited() && !results.get("due_diligence").limited(), "limited upstream continues");
        check(Files.readString(root.resolve("fallback.md")).equals(results.get("industry").report()), "saved fallback");
        check(fallbackTrail.after(0).stream().anyMatch(e -> "industry".equals(e.get("agent"))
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
            var job=app.create(r);app.runner.submit(()->{}).get(15,TimeUnit.SECONDS);
            check(job.status.equals("failed")&&job.finished!=null,"job finalizes despite missing model configuration");
            check(job.trail.after(0).stream().anyMatch(e->"job".equals(e.get("step"))&&"failed".equals(e.get("status"))),"terminal job event delivered");
        }finally{app.runner.shutdownNow();}
        System.out.println("PASS bounded SDK cleanup, cancellation lifecycle, original failure and final job status");
    }
}
