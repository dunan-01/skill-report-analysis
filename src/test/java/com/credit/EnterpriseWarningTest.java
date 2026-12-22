package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.Toolbox;
import com.credit.agent.Skills;
import com.credit.pipeline.Analysis;
import com.credit.report.Reports;
import com.credit.job.JobStore;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** New warning skill uses all real interface adapters, and older investigations remain readable. */
public class EnterpriseWarningTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    public static void main(String[]args)throws Exception {
        var r=new Request("DEMO001","企业预警集成验证","2025","贷前尽调","tester","agentscope",map());
        var provider=DataProvider.configured(Map.of());var box=new Toolbox(node("enterprise_warning"),r,provider);
        var root=Files.createTempDirectory("enterprise-warning-");var trail=new AuditTrail(root.resolve("tools"),r);
        AgentScopeAgent.prepareRequiredData(box,trail);
        check(box.preparedData.size()==7&&box.requiredToolFailures.isEmpty(),"all seven interface tools provide data");
        for(String ep:List.of("element_business","element_graph","financial_info","invoice_original","pboc_fund_flow","internal_related_legal","fahai_litigation"))
            check(provider.endpointLoadCount(ep)==1,"one shared interface request: "+ep);
        String template=Skills.enterpriseWarningTemplate();
        String original=resource("skills/enterprise-risk-warning/references/templates.md");
        check(original.contains(template),"detailed template read verbatim from original references");
        check(template.startsWith("# 企业风险预警报告") && template.contains("## 风险事件明细")
                && template.contains("### [舆情风险]") && template.contains("## 数据来源")
                && template.contains("## 免责声明") && !template.contains("# 企业风险预警清单"),"full detailed version selected exclusively");
        check(Skills.checklist(node("enterprise_warning")).size()==6 && Skills.steps(node("enterprise_warning")).size()==1,"six original phases parsed");
        check(node("enterprise_warning").upstream().equals(List.of("related_party","risk_extraction","verification","risk_evidence","due_diligence")),"warning waits for all branches through dependencies");
        var job=new Job(r,root);
        try (var model=new ModelStub(r)) {
            job.artifacts=Analysis.run(r,job.trail,model.env());
        }
        job.status="succeeded";
        check(Files.readString(job.artifacts.get("html")).contains("企业风险预警分析"),"new report tab rendered");
        check(job.artifacts.containsKey("enterprise_warning"),"new markdown artifact generated");
        var old=new LinkedHashMap<>(job.artifacts);old.remove("enterprise_warning");
        var oldBodies=new LinkedHashMap<String,String>();
        for(var n:NODES)if(old.containsKey(n.key()))oldBodies.put(n.key(),Files.readString(old.get(n.key())));
        String oldHtml=Reports.render(oldBodies,r);write(old.get("html"),oldHtml);job.artifacts=old;
        var store=new JobStore(root);store.save(job);
        check(store.load().get(0).status.equals("succeeded"),"old eight-skill job remains succeeded on restart");
        var app=new Main(root,Map.of());
        try {check(Main.currentReportView(job,oldHtml).contains("本历史调查未执行此新增技能"),"old workbench states missing new skill honestly");}
        finally {app.runner.shutdownNow();}
        System.out.println("PASS enterprise warning seven-source acquisition, phase integration, report output and old-job compatibility");
    }
}
