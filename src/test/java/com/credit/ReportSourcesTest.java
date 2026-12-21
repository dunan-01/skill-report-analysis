package com.credit;

import com.credit.agent.Toolbox;
import com.credit.data.DataProvider;
import com.credit.guard.ReportRules;
import com.credit.report.ReportSources;
import static com.credit.support.Support.*;
import java.util.*;
import java.nio.file.*;

public class ReportSourcesTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        var provider=DataProvider.configured(Map.of());
        var req=SharedInterfacesTest.request();
        var risk=new Toolbox(node("risk_evidence"),req,provider);
        var verification=new Toolbox(node("verification"),req,provider);
        String old="# 模拟调查\n\n业务正文。\n\n## 数据来源\n\n- 企业工商信息：元素工商接口（模拟数据）\n- 财务信息：上游财务分析报告\n\n## 免责声明\n\n旧版声明";
        check(new ReportSources(risk).render(old).contains("未取得可列示"),"permissions alone provide no data");
        risk.activeStep="skill_step:1";
        for(int i=0;i<15;i++)risk.call("query_financial_data",map());
        var single=new ReportSources(risk);
        check(single.violations("### 2.3 上游分析\n产业链上游分析涉及玻璃基板。上游供应商议价能力分析。").isEmpty(),"supply chain is not an agent");
        for (String claim : List.of("基于上游分析结果","上游行业分析报告显示","上游供应商引用上游财务报告","依据 upstream/equity/skill_step:1"))
            check(!single.violations("### 2.3 上游分析\n"+claim).isEmpty(),"keep provenance guard "+claim);
        var report=single.render(old);
        check(report.equals(single.render(report)),"idempotent");
        check(report.split("查询财报信息",-1).length==2 && !report.contains("工商") && !report.contains("上游") && !report.contains("旧版"),"15 reads, one financial source");
        check(single.violations("未获取发票原始数据查询接口，无法交叉核验。未提供上游财务分析报告。").isEmpty(),"gaps allowed");
        for(String claim:List.of("来自上游财务分析报告","来源：元素工商接口","来源：上游/skill_step:1","根据用户上传文件","已查询实时权威数据库")){
            var decision=ReportRules.delivery(risk.node.strategy().validation(),risk.node.key(),single.render("# 企业\n"+claim),"企业",single);
            check(!decision.revisions().isEmpty(),"reject "+claim);
        }
        for(String plan:List.of("须补充国家企业信用信息公示系统、征信报告等权威数据源后重新评估。",
                "| 高 | 接入权威工商及司法数据库（如国家企业信用信息公示系统、中国执行信息公开网）进行实时查询 | 实时权威数据源 |",
                "建议通过国家企业信用信息公示系统查询")) check(single.violations(plan).isEmpty(),plan);
        for(String claim:List.of("已接入国家企业信用信息公示系统进行实时查询","国家企业信用信息公示系统显示资料不足",
                "建议复核中国执行信息公开网返回的结果","已查询国家企业信用信息公示系统但仍需补充资料"))
            check(!single.violations(claim).isEmpty(),claim);
        verification.activeStep="skill_step:1";
        verification.call("query_business_info",map());
        check(!new ReportSources(verification).render(old).contains("法海"),"optional not requested");
        verification.call("query_litigation",map());
        var two=new ReportSources(verification);
        check(arr(two.trace().get("sources")).size()==2 && two.render(old).contains("法海"),"two verified sources");
        var related=new Toolbox(node("related_party"),req,provider);
        obj(obj(related.payload.get("source_metadata")).get("element_graph")).put("status","unavailable");
        check(!new ReportSources(related).render(old).contains("元素图谱"),"failed endpoint excluded");
        related.upstreamInputs=map("financial",map("data_source","mock","status","limited","steps",List.of(map("step","skill_step:2"))));
        check(!new ReportSources(related).render(old).contains("上游"),"received but not cited");
        related.skillStepEvents.add(map("evidence_refs",List.of("upstream/financial/skill_step:2")));
        check(new ReportSources(related).render(old).contains("财务报表深度分析（模拟数据，相关结论待核实）"),"cited upstream and limitations");
        var supplied=new Request("TEST","企业","2025","调查","测试","agentscope",map("text","私人原文"));
        var box=new Toolbox(node("industry"),supplied,provider);
        check(!new ReportSources(box).render(old).contains("用户提供"),"not cited user text");
        box.skillStepEvents.add(map("evidence_refs",List.of("user_materials/text")));
        var user=new ReportSources(box).render(old);
        check(user.contains("用户提供")&&!user.contains("私人原文"),"no user contents in disclosure");
        if(args.length>0){
            var dir=Path.of(args[0]);
            var actual=single.render(Files.readString(dir.resolve("risk_evidence.md")));
            check(!single.violations(actual).isEmpty(),"historical invalid upstream caught");
            var verificationReport=two.render(Files.readString(dir.resolve("verification.md")));
            check(!two.violations(verificationReport).isEmpty(),"historical self-reference mislabeled upstream");
            check(two.violations(verificationReport.replace("上游分析","本智能体分析").replace("upstream/","")).isEmpty(),"corrected references accepted");
        }
        System.out.println("PASS per-agent disclosure, cache, failed sources, upstream, user materials and inconsistent claims");
    }
}
