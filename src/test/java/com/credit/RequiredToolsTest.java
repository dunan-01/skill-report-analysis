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

/** Required data is attempted once even if the model never asks, with honest failure input. */
public class RequiredToolsTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    public static void main(String[] args)throws Exception {
        var r=new Request("DEMO001","必要工具验证企业","2025","贷前尽调","tester","agentscope",map());
        var provider=DataProvider.configured(Map.of());var root=Files.createTempDirectory("required-tools-");
        var box=new Toolbox(node("risk_evidence"),r,provider);var trail=new AuditTrail(root.resolve("risk"),r);
        AgentScopeAgent.prepareRequiredData(box,trail);
        check(box.activeStep==null,"preparation restores step context");
        check(provider.endpointLoadCount("financial_info")==1 && box.preparedData.containsKey("query_financial_data"),"financial lookup guaranteed without model action");
        AgentScopeAgent.prepareRequiredData(box,trail);
        check(trail.after(0).stream().filter(e->"running".equals(e.get("status"))).count()==1,"required query attempted once per agent");
        var industry=new Toolbox(node("industry"),r,provider);
        AgentScopeAgent.prepareRequiredData(industry,new AuditTrail(root.resolve("industry"),r));
        check(provider.endpointLoadCount("financial_info")==1,"shared endpoint cache reused across required agents");
        var due=new Toolbox(node("due_diligence"),r,provider);
        AgentScopeAgent.prepareRequiredData(due,new AuditTrail(root.resolve("due"),r));
        check(provider.endpointLoadCount("element_business")==1 && provider.endpointLoadCount("fahai_litigation")==1
                &&provider.endpointLoadCount("pboc_fund_flow")==1 && due.preparedData.size()==7,"preload all authorized due diligence sources");
        SkillExecution.execute(prompt->{
            check(!prompt.contains("raw_response") && !prompt.contains("artifact_ref") && prompt.contains("financial_records"),
                    "model receives normalized records without raw duplicate or local file paths");
            check(prompt.contains("queried_data")&&prompt.contains("query_financial_data"),"queried result passed to model steps");
            return new AgentScopeAgent.Response(json(map("status","insufficient_data","summary","基于已取得财报分析，其他材料不足","evidence_refs",List.of("query_financial_data"))),null);
        },node("risk_evidence"),"调查",root.resolve("steps"),box,trail);
        var writer = json(SkillExecution.snapshot("risk_evidence",box,r.period()));
        check(!writer.contains("raw_response") && !writer.contains("artifact_ref") && writer.contains("evidence_refs")
                && writer.contains("financial_records") && json(box.skillStepEvents).contains("artifact_ref")
                && json(box.preparedData).contains("raw_response"), "writer projection preserves audit and source data");
        var config=obj(parse(resource("data-provider.internal.json")));
        obj(obj(config.get("endpoints")).get("financial_info")).put("mock_resource","mock/interfaces/missing-required-fixture.json");
        Path file=root.resolve("config.json");write(file,json(config));
        var failed=new Toolbox(node("risk_evidence"),r,DataProvider.configured(Map.of("DATA_PROVIDER_CONFIG",file.toString())));
        var failedTrail=new AuditTrail(root.resolve("failure"),r);
        AgentScopeAgent.prepareRequiredData(failed,failedTrail);
        check(failedTrail.events.stream().anyMatch(e -> "interface".equals(e.get("failure_category"))),"provider failure classified separately");
        check(failed.preparedData.isEmpty()&&failed.requiredToolFailures.containsKey("query_financial_data"),"failure retained explicitly without fabricating data");
        SkillExecution.execute(prompt->{
            check(prompt.contains("required_tool_failures")&&prompt.contains("failed"),"actual required failure supplied for model to explain");
            return new AgentScopeAgent.Response(json(map("status","not_executed","summary","财报工具查询失败，本步未执行","evidence_refs",List.of())),null);
        },node("risk_evidence"),"调查",root.resolve("failure-steps"),failed,failedTrail);
        check(failedTrail.after(0).stream().anyMatch(e->"tool:query_financial_data".equals(e.get("step"))&&"failed".equals(e.get("status"))),"failed attempt audited");
        obj(obj(config.get("providers")).get("industry")).put("required_tools",List.of("query_litigation"));write(file,json(config));
        boolean invalid=false;try{DataProvider.configured(Map.of("DATA_PROVIDER_CONFIG",file.toString()));}catch(IllegalArgumentException e){invalid=e.getMessage().contains("required_tools");}
        check(invalid,"required tools outside skill permission rejected at startup");
        System.out.println("PASS required tool guarantees, no optional prefetch, shared cache, failure context and config permissions");
    }
}
