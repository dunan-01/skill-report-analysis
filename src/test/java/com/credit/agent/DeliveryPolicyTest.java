package com.credit.agent;

import com.credit.support.AuditTrail;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public class DeliveryPolicyTest {
    static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        var req=new Request("demo005","京东方C","2025","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("risk_evidence"),req);
        var trail=new AuditTrail(Files.createTempDirectory("step-policy-"),req);
        AgentScopeAgent.prepareRequiredData(box,trail);
        box.activeStep="skill_step:1";
        String id=str(obj(obj(ModelContext.tools(box).get("query_financial_data")).get("evidence_ids")).get("2025/SY02"));
        check(!id.isBlank(),"fixture has financial ID");
        String secret="不能采信的风险结论";
        SkillExecution.execute(prompt -> {
            boolean retry=prompt.contains("上次结果未通过校验");
            if (retry) check(!prompt.contains("全量调查任务") && !prompt.contains("queried_data"),"compact correction");
            var answer=map("status","completed","summary","已核对资料","evidence_refs",List.of(id));
            switch(box.activeStep) {
                case "skill_step:1" -> {
                    answer.put("unused","无关返回");
                    answer.put("risk_signals",List.of("注意核实回款","2025年营业收入为2元",42));
                }
                case "skill_step:2" -> {
                    answer.put("summary",secret);
                    answer.put("evidence_refs",List.of(id,"E000000000000"));
                }
                case "skill_step:3" -> {
                    if (retry) return new AgentScopeAgent.Response("",map("evidence_refs",List.of(id)));
                    answer.put("evidence_refs",List.of("E000000000000"));
                }
                case "skill_step:4" -> answer=map("status","insufficient_data","summary","资料待补");
                case "skill_step:5" -> answer.put("summary","资料。".repeat(800));
            }
            return new AgentScopeAgent.Response("",answer);
        },box.node,"全量调查任务",trail.root,box,trail);
        check(!box.degraded && box.failedSteps().equals(List.of("skill_step:2")),"non-core isolation");
        var first=obj(box.skillStepEvents.get(0));
        check(arr(first.get("adjustments")).contains("extra_fields_removed") && arr(first.get("risk_signals")).equals(List.of("注意核实回款")),"local field and signal repair");
        var second=obj(box.skillStepEvents.get(1));
        check("step_limited".equals(second.get("validation_level")) && arr(second.get("financial_facts")).size()==1,"keep verified fields");
        check(Files.readString(trail.root.resolve("skill_step_2.review.json")).contains(secret),"manual review original");
        check(!json(ModelContext.steps(box)).contains(secret) && !Handoff.encode(box.node.key(),new Agents.Result("报告",box)).contains(secret),"no rejected content");
        var third=obj(box.skillStepEvents.get(2));
        check("patch".equals(third.get("correction_mode")) && "已核对资料".equals(third.get("summary")),"patch preserves unchanged fields");
        check(!arr(obj(box.skillStepEvents.get(3)).get("warnings")).isEmpty(),"incomplete gap warning");
        check(trail.after(0).stream().filter(e->"retrying".equals(e.get("status"))).count()==2,"only blockers corrected");
        var other=new Toolbox(node("risk_evidence"),req);
        var t=new AuditTrail(Files.createTempDirectory("core-"),req);
        SkillExecution.execute(prompt -> new AgentScopeAgent.Response("",map("status","completed",
                "summary",other.activeStep.equals("skill_step:1")?"已排除所有风险":"已核对")),other.node,"调查",t.root,other,t);
        check(other.degraded && "report_limited".equals(obj(other.skillStepEvents.get(0)).get("validation_level")),"unsupported core claim restricts report");
        System.out.println("PASS local repair, bounded patch, verified recovery, core and non-core delivery");
    }
}
