package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** Verify lazy queries, skill permissions, cross-agent cache and parameter dependencies. */
public class StepDataToolsTest {
    static int checks;
    static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    static void denied(Runnable action){boolean failed=false;try{action.run();}catch(IllegalArgumentException expected){failed=true;}check(failed,"out-of-skill or non-investigation query rejected");}
    public static void main(String[]args)throws Exception {
        var r=new Request("DEMO001","分步取数验证企业","2025","贷前尽调","tester","agentscope",map());
        var provider=DataProvider.configured(Map.of());
        var box=new Toolbox(node("due_diligence"),r,provider);
        check(provider.endpointLoadCount("element_business")==0 && box.payload==null,"constructing toolbox does not query");
        denied(()->box.call("query_business_info",map()));
        box.activeStep="skill_step:0";
        check(box.schema().size()==7,"all skill tools available already at step zero");
        var restricted=new Toolbox(node("industry"),r,provider);restricted.activeStep="skill_step:0";
        denied(()->restricted.call("query_litigation",map()));
        var trail=new AuditTrail(Files.createTempDirectory("step-tools-"),r);
        var observed=new ArrayList<String>();
        SkillExecution.execute(prompt->{
            String step=box.activeStep;observed.add(step);
            if (step.equals("skill_step:4")) {
                check(provider.endpointLoadCount("element_business")==0,"business lookup deferred until model chooses the first analysis phase");
                check(box.schema().size()==7,"every step exposes the skill tool set");
                AgentScopeAgent.executeTool(box,trail,"query_business_info",map(),step,"agent_tool");
            }
            if (step.equals("skill_step:8")) AgentScopeAgent.executeTool(box,trail,"query_litigation",map(),step,"agent_tool");
            return new AgentScopeAgent.Response(json(map("status","insufficient_data","summary","依据已有材料分析，其他材料不足","evidence_refs",List.of())),null);
        },node("due_diligence"),"调查",trail.root,box,trail);
        check(observed.equals(List.of("skill_step:4","skill_step:5","skill_step:6","skill_step:7","skill_step:8")),"all chapter phases execute without all tools being mandatory; step 0 is deterministic");
        check(provider.endpointLoadCount("element_business")==1 && provider.endpointLoadCount("fahai_litigation")==1,"only requested interfaces loaded");
        check(provider.endpointLoadCount("financial_info")==0 && provider.endpointLoadCount("pboc_fund_flow")==0,"unused interfaces never queried");
        var other=new Toolbox(node("risk_extraction"),r,provider);other.activeStep="skill_step:2";
        var cached=other.call("query_business_info",map());
        check(provider.endpointLoadCount("element_business")==1,"cross-agent reuse avoids second query");
        check(json(cached.get("query_trace")).contains("cache"),"cache reuse recorded");
        check(obj(box.payload.get("source_metadata")).size()==2,"queried sources accumulate");
        check(trail.after(0).stream().filter(e->"tool:query_business_info".equals(e.get("step"))).allMatch(e->"skill_step:4".equals(e.get("parent_step"))),"tool audit belongs to real business step");
        box.activeStep="skill_step:6";var flow=box.call("query_fund_flow",map());
        check(provider.endpointLoadCount("invoice_original")==1 && provider.endpointLoadCount("element_graph")==1,"funding lazily loads configured invoice and graph dependencies");
        check(json(flow.get("query_trace")).contains("invoice_original"),"dependency query visible in trace");
        box.call("query_fund_flow",map());check(provider.endpointLoadCount("pboc_fund_flow")==1,"identical dependent request cached");
        var unqueried=new Toolbox(node("industry"),r,DataProvider.configured(Map.of()));
        boolean rejected=false;
        try {
            SkillExecution.execute(prompt->new AgentScopeAgent.Response(json(map("status","completed","summary","已取得结果","evidence_refs",List.of("query_financial_data"))),null),
                    node("industry"),"调查",trail.root.resolve("unqueried"),unqueried,trail);
        } catch (IllegalArgumentException expected) { rejected=expected.getMessage().contains("证据引用"); }
        check(unqueried.degraded && unqueried.skillStepEvents.stream().allMatch(v -> arr(obj(v).get("evidence_refs")).isEmpty()),"unqueried evidence discarded without stopping later steps");
        var finance = new Toolbox(node("financial"), r, provider);
        var financeTrail = new AuditTrail(Files.createTempDirectory("finance-tools-"), r);
        var calculated = AgentScopeAgent.executeTool(finance, financeTrail, "calculate_financial_indicators",
                map("report_period", "2022-2025"), "skill_step:4", "agent_tool");
        check("success".equals(calculated.get("status"))
                && financeTrail.after(0).stream().noneMatch(e -> "failed".equals(e.get("status"))),
                "indicator tool accepts a year range because it returns all calculated periods");
        System.out.println("PASS "+checks+" step data tools assertions");
    }
}
