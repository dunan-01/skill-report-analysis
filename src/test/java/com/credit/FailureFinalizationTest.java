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
