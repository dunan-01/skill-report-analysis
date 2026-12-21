package com.credit.agent;

import java.util.*;
import static com.credit.support.Support.*;

public class StepReuseTest {
    static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    static void reject(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("accepted invalid input");
    }

    static Map<String,Object> resolve(Toolbox box,String id) {
        var result=map("evidence_refs",List.of(id));
        var changes=new HashSet<String>();
        box.evidence.resolve(result,changes);
        check(changes.contains("historical_evidence_reused"),"history audit");
        return result;
    }

    public static void main(String[] args) {
        var request=new Request("DEMO001","模拟测试企业","2025","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("due_diligence"),request);
        String tool="query_business_info", ref=tool+"/all_sh_names";
        box.activeStep="skill_step:4";
        box.call(tool,map());
        var ids=obj(obj(ModelContext.tools(box).get(tool)).get("evidence_ids"));
        String id=str(ids.get(ref));
        check(!id.isBlank(),"ownership ID");
        var event=map("evidence_ids",List.of(id),"evidence_refs",List.of(ref),"summary_origin","model_reported","status","succeeded");
        box.evidence.remember(box,event);
        box.activeStep="skill_step:2";
        box.evidence.begin(box);
        check(!json(ModelContext.tools(box)).contains(id),"projection changed");
        check(arr(resolve(box,id).get("evidence_refs")).equals(List.of(ref)),"reuse accepted ID");
        reject(()->resolve(box,id+"（query_business_info/wrong）"));
        reject(()->resolve(box,"E9420552a343a"));
        reject(()->resolve(new Toolbox(node("due_diligence"),request),id));
        box.skillStepEvents.add(event);
        box.evidence.restore(box);
        box.evidence.begin(box);
        resolve(box,id);
        obj(box.preparedData.get(tool)).put("status","failed");
        box.evidence.begin(box);
        reject(()->resolve(box,id));

        var expected=Set.of("skill_step:0","skill_step:1");
        var child=map("status","insufficient_data","summary","未取得资料");
        String group=json(map("response",map("skill_step:0",child,"skill_step:1",child)));
        String fenced="说明\n```json\n"+group+"\n```";
        var decoded=StepSessions.decodeGroup(new AgentScopeAgent.Response(fenced,null),expected);
        check(decoded.value().keySet().equals(expected) && decoded.method().equals("extracted_json_response"),"group envelope");
        check(SkillExecution.parse(json(map("response",child)),null).value().get("summary").equals("未取得资料"),"single");
        check(StepSessions.decodeGroup(new AgentScopeAgent.Response(fenced+"\n"+fenced,null),expected)
                .method().equals("json_consensus"),"identical group");
        for(String bad:List.of(fenced+"\n"+fenced.replace("未取得","已取得"),group.replace("step:1","step:0"),group.replace("step:1","step:2"),
                json(map("skill_step:0",child)),json(map("response",child,"extra",child))))
            reject(()->StepSessions.decodeGroup(new AgentScopeAgent.Response(bad,null),expected));
        System.out.println("PASS verified evidence reuse, checkpoint restore, snapshot isolation and grouped JSON");
    }
}
