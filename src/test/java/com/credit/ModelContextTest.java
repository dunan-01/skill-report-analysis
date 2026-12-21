package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.data.FinancialFacts;
import com.credit.agent.Agents;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import com.credit.agent.ModelContext;
import com.credit.pipeline.AgentTeamPipeline;

import static com.credit.support.Support.*;
import io.agentscope.harness.agent.team.LocalTeamClient;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import java.util.*;
import java.nio.file.*;
import java.util.concurrent.TimeoutException;

public class ModelContextTest {
    static void check(boolean ok,String msg) { if (!ok) throw new AssertionError(msg); }
    static Map<String,Object> row(String code,Object value) {
        return map("report_period","2025","report_type","4","field_code",code,"amount",value);
    }
    public static void main(String[] args) throws Exception {
        var quarter = row("SY02",500); quarter.put("report_type","2");
        var future = row("SY02",600); future.put("report_period","2026");
        var facts = new FinancialFacts(List.of(row("SY02",100),row("SY02",null),quarter,future,
                row("SY07",60),row("SY30",0),row("CF34",null),row("XJ25",1),row("XJ25",2)),"2025");
        check("zero".equals(facts.status("2025","SY30")) && "null".equals(facts.status("2025","CF34"))
                && "missing".equals(facts.status("2025","CF35")), "zero, null and missing");
        check("conflict".equals(facts.status("2025","XJ25")) && facts.amount("2025","XJ25")==null,"conflicting values");
        check(!facts.calculated().containsKey("2026") && facts.amount("2025","SY02").intValue()==100,"annual period selection");
        var metrics=obj(obj(facts.calculated().get("2025")).get("指标"));
        check(obj(metrics.get("毛利率")).get("value").equals(0.4),"gross margin");
        var other=row("SY07",40);other.put("report_scope","other");
        check(new FinancialFacts(List.of(row("SY02",50),other),"2025").amount("2025","SY02")==null,"no mixing scopes");
        var req=new Request("DEMO001","模拟企业","2025","贷前尽调","tester","agentscope",map());
        Path root=Files.createTempDirectory("model-context-");
        var trail=new AuditTrail(root.resolve("model"),req);
        var provider=DataProvider.configured(Map.of());
        var box=new Toolbox(node("risk_evidence"),req,provider);
        AgentScopeAgent.prepareRequiredData(box,trail);
        var source=json(box.preparedData);
        box.activeStep="skill_step:1";
        String compact=json(ModelContext.tools(box));
        check(compact.length()<source.length()/2 && !compact.contains("raw_response"),"compact annual facts");
        System.out.println("Risk Mock tool JSON chars "+source.length()+" -> "+compact.length());
        var focused=box.call("query_financial_data",map("report_period","2025","field_codes",List.of("SY02")));
        var selected=obj(obj(obj(focused.get("materials")).get("financial_records")).get("年度"));
        check(selected.size()==1 && obj(obj(selected.get("2025")).get("科目")).keySet().equals(Set.of("SY02")),"targeted tool");
        check(provider.endpointLoadCount("financial_info")==1 && box.facts().amount("2025","SY07")!=null,"reuse full snapshot");
        box.activeStep="skill_step:5";
        check(json(ModelContext.tools(box)).length()>compact.length(),"financial step gets details");
        var amount=box.facts().amount("2025","SY02");
        SkillExecution.checkFacts(map("financial_facts",List.of(map("year","2025","code","SY02","amount",amount))),box);
        boolean rejected=false;
        try { SkillExecution.checkFacts(map("missing_sources",List.of("2025/SY02")),box); }
        catch(SkillExecution.FactMismatch expected) { rejected=true; }
        check(rejected,"false absence rejected");
        SkillExecution.execute(prompt -> {
            if (box.activeStep.equals("skill_step:1")) throw new java.io.IOException(new TimeoutException());
            var out=map("status","completed","summary","已完成");
            if(box.activeStep.equals("skill_step:2"))out.put("financial_facts",List.of(map("year","2025","code","SY02","amount",-999)));
            return new AgentScopeAgent.Response(json(out),null);
        },box.node,"调查",root,box,trail);
        check(box.degraded && box.skillStepEvents.stream().filter(e->"system_limited".equals(obj(e).get("summary_origin"))).count()==2
                && !json(box.skillStepEvents).contains("-999") && "succeeded".equals(obj(box.skillStepEvents.get(box.skillStepEvents.size()-1)).get("status")),"discard bad facts and continue");
        var partial=new AuditTrail(root.resolve("partial"),req);
        try {
            new AgentTeamPipeline(List.of(node("financial"),node("risk_evidence"),node("risk_extraction")),
                    new LocalTeamClient(new InMemoryStore()),(node,r,up,a,c)->{
                if(node.key().equals("financial")) throw new SkillExecution.InvalidStep("invalid");
                if(node.key().equals("risk_extraction"))throw new AssertionError("downstream must wait");
                Thread.sleep(150);
                return new Agents.Result("独立结果",box);
            }).run(req,partial,Map.of());
            throw new AssertionError("cannot deliver missing branch");
        } catch(SkillExecution.InvalidStep expected) {
            check(Files.readString(partial.root.resolve("diagnostics/risk_evidence/partial.md")).equals("独立结果"),"independent output retained");
        }
        System.out.println("PASS model context, annual facts, correction, timeouts and independent branch isolation");
    }
}
