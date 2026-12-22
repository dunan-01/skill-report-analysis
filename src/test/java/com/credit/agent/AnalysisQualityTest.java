package com.credit.agent;

import com.credit.report.ReportSources;
import com.credit.guard.ReportRules;
import com.credit.support.AuditTrail;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public class AnalysisQualityTest {
    static void check(boolean ok,String message) { if(!ok)throw new AssertionError(message); }
    static void reject(Runnable action) {
        try {action.run();} catch (SkillExecution.FactMismatch expected) {return;}
        throw new AssertionError("accepted invalid reference");
    }
    public static void main(String[] args) throws Exception {
        var req=new Request("demo011","京东方G","2025","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("equity"),req);
        box.activeStep="skill_step:2";
        box.call("query_business_info",map());
        box.call("query_equity_graph",map());
        var view=ModelContext.stepTools(box);
        var ids=obj(obj(view.get("query_business_info")).get("evidence_ids"));
        String id=str(ids.get("query_business_info/all_sh_names"));
        check(id.matches("E[0-9]{3}") && !json(view).matches("(?s).*E[0-9a-f]{12}.*"),"short wire IDs");
        var result=map("evidence_refs",List.of(id,id));
        box.evidence.resolve(result,new HashSet<>());
        check(arr(result.get("evidence_refs")).equals(List.of("query_business_info/all_sh_names"))
                && str(arr(result.get("evidence_ids")).get(0)).matches("E[0-9a-f]{12}"),"canonical evidence");
        reject(()->box.evidence.resolve(map("evidence_refs",List.of("E99999")),new HashSet<>()));
        reject(()->box.evidence.resolve(map("evidence_refs",List.of(id+"（说明）")),new HashSet<>()));
        box.evidence.begin(box);
        reject(()->box.evidence.resolve(map("evidence_refs",List.of(id)),new HashSet<>()));
        var dir=Files.createTempDirectory("analysis-quality-");
        var trail=new AuditTrail(dir,req);
        var pre=new Toolbox(node("related_party"),req);
        AgentScopeAgent.prepareData(pre,trail);
        pre.activeStep="skill_step:3";
        ModelContext.stepTools(pre);
        var sessions=new StepSessions(null,new AgentScopeAgent.Settings("http://localhost","test","test",false,true),pre,trail,"");
        var refs=obj(obj(sessions.schema(SkillExecution.SCHEMA).get("properties")).get("evidence_refs"));
        check(!arr(obj(refs.get("items")).get("enum")).isEmpty() && (int)refs.get("maxItems")<=12,"closed projection");
        box.skillStepEvents.add(map("step","skill_step:0","message","输入验证","summary_origin","system_limited","summary","错误结论不能采用"));
        box.skillStepEvents.add(map("step","skill_step:2","message","逐层穿透","summary_origin","model_reported","summary","最大股东为企业股东，风险等级：低风险。应进一步核查表决权。"));
        var sources=new ReportSources(box);
        String bad=args.length==0?"# 股权分析\n所有判断待核实。未触发红线条件（无法执行真实红线核查）":
                Files.readString(Path.of(args[0],"diagnostics","equity","attempt_1.raw.md"));
        var draft=sources.render(bad);
        var decision=ReportRules.delivery(box.node.strategy().validation(),box.node.key(),draft,req.name(),sources);
        check(decision.findings().stream().filter(f->f.id().equals("base.analysis") && f.action().equals("revise")).count()>=2,"detect empty report and unsupported clearance");
        var fallback=Agents.fallbackReport(new java.net.SocketTimeoutException(),box.node,box,trail,dir,1).report();
        for (String term:List.of("模拟股东甲","模拟股东乙","模拟关联企业丙","图谱权重 0.6","图谱权重 0.3","出质0次","冻结0次","表决权"))
            check(fallback.contains(term),"missing "+term);
        check(!has("低风险|错误结论不能采用|持股60%|未触发红线",fallback),"no unsupported inference");
        check(!sources.contentIssues(sources.independentAnalysis()).isEmpty(),"facts table cannot replace direct analysis");
        check(sources.contentIssues("第一大股东为企业股东，需核查表决权安排和控制权边界。"+sources.independentAnalysis()).isEmpty(),"grounded report accepted");
        check(new ReportSources(new Toolbox(node("equity"),req)).independentAnalysis().isEmpty(),"no query no facts");
        System.out.println("PASS short aliases, whitelist, sparse reports, equity evidence and core isolation");
    }
}
