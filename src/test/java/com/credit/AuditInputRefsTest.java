package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.agent.Agents;
import com.credit.agent.Toolbox;
import com.credit.pipeline.AgentTeamPipeline;

import static com.credit.support.Support.*;
import io.agentscope.harness.agent.team.LocalTeamClient;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import java.nio.file.*;
import java.util.*;

/** 上游留痕仅记录业务报告；环境变量既不写入input_refs，也不混入Agent的上游报告。 */
public final class AuditInputRefsTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception {
        var root=Files.createTempDirectory("credit-input-refs-");
        var request=new Request("DEMO001","输入摘要验证企业","2025","贷前尽调","tester","agentscope",map("text","本次用户材料"));
        var audit=new AuditTrail(root,request);
        var settings=Map.of("JETBRAINSCLIENT_VM_OPTIONS","RUNTIME_SETTING_ONLY","LLM_API_KEY","KEY_MUST_NEVER_APPEAR_IN_REFS");
        var reports=new java.util.concurrent.ConcurrentHashMap<String,String>();
        var pipeline=new AgentTeamPipeline(List.of(node("financial"),node("risk_extraction")),new LocalTeamClient(new InMemoryStore()),
            (node,r,upstream,trail,config)->{
                check(upstream.keySet().equals(new LinkedHashSet<>(node.upstream())),"runner receives only actual required reports");
                check(config.equals(settings),"runtime settings remain separate");
                String report="# "+node.label()+"\n\n模拟业务报告正文。";
                reports.put(node.key(),report);
                return new Agents.Result(report,new Toolbox(node,r));
            });
        pipeline.run(request,audit,settings);
        var starts=audit.after(0).stream().filter(e->e.get("step").equals("agent")&&e.get("status").equals("running")).toList();
        check(starts.size()==2,"two business start events");
        for(var event:starts){
            var refs=obj(event.get("input_refs"));var upstream=obj(refs.get("upstream"));
            check(Boolean.TRUE.equals(refs.get("user_materials_present")),"material presence is explicit without disclosing text");
            check(refs.get("user_materials_sha256").equals(sha(json(new TreeMap<>(request.materials())))),"material hash retained for audit");
            var n=node(str(event.get("agent")));
            check(upstream.keySet().equals(new LinkedHashSet<>(n.upstream())),"refs contain exact business dependencies");
            for(String key:n.upstream()) {
                var data=Files.readString(root.resolve("handoffs/"+key+".json"));
                check(obj(upstream.get(key)).get("sha256").equals(sha(data)) && obj(parse(data)).get("report_sha256").equals(sha(reports.get(key))),"upstream hash links structured input and delivered report");
            }
        }
        String disk=Files.readString(root.resolve("audit.jsonl"));
        check(!disk.contains("JETBRAINSCLIENT_VM_OPTIONS")&&!disk.contains("RUNTIME_SETTING_ONLY")&&!disk.contains("KEY_MUST_NEVER_APPEAR_IN_REFS"),"environment names and values never persisted as upstream input");
        check(!disk.contains("本次用户材料"),"raw user material absent from input fingerprint event");
        System.out.println("PASS "+checks+" business-only audit input reference assertions");
    }
}
