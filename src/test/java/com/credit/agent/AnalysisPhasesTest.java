package com.credit.agent;

import com.credit.report.ReportSources;
import com.credit.support.AuditTrail;
import java.nio.file.Files;
import java.util.*;
import static com.credit.support.Support.*;

public class AnalysisPhasesTest {
    static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        var request=new Request("DEMO001","试点样本","2025","贷前尽调","tester","agentscope",map());
        var trail=new AuditTrail(Files.createTempDirectory("phase-audit-"),request);
        for (var n:NODES) {
            var plan=AnalysisPhases.steps(n);
            if(n.strategy().direct()) check(Skills.steps(n).size()==1,"Java preparation only");
            int expected=switch(n.key()) { case "financial","equity","industry","verification"->3; case "due_diligence"->6; default->2; };
            var covered=plan.stream().flatMap(p->AnalysisPhases.checks(n,p.id()).stream()).toList();
            check(plan.size()==expected && covered.size()==Skills.checklist(n).size() && new HashSet<>(covered).size()==covered.size(),n.key());
        }
        var box=new Toolbox(node("financial"),request);
        AgentScopeAgent.prepareData(box,trail);
        var template=box.node.strategy().template(box.node,request,box);
        check(template.contains("12.41%") && template.contains("6256000.00元"),"annual template "+template.lines().filter(l->l.contains("净利率")).toList());
        check(FinancialTables.fill(box,"| 指标 | 2025年 |\n| 净利率 | 待核实 |\n| 净利率 | 77% |")
                .equals("| 指标 | 2025年 |\n| 净利率 | 12.41% |\n| 净利率 | 77% |"),"backfill only blanks");
        check(EvidenceIndex.splitRefs(List.of("E001E002、U003","U006（DSCR数据）","E123456789abc"),new HashSet<>())
                .equals(List.of("E001","E002","U003","U006","E123456789abc")),"short IDs");
        var item=map("step","skill_step:1","result_status","completed","summary_origin","model_reported",
                "risk_signals",List.of("风险提示","风险提示"),"evidence_refs",List.of("test"));
        check(Handoff.riskItems(List.of(item)).size()==1,"risk dedup");
        item.put("summary_origin","system_limited");
        check(Handoff.riskItems(List.of(item)).isEmpty(),"no unverified signals");
        var risk=new Toolbox(node("risk_extraction"),request);
        risk.upstreamInputs=Handoff.decode(Map.of("financial",Handoff.encode("financial",new Agents.Result("财务报告",box))));
        var riskSources=new ReportSources(risk);
        check(DirectReport.facts(risk).contains("-3744000"),"verified upstream calculations");
        String previous="# 风险提取\n\n## 工商\n\n需核对登记信息及实际经营情况。\n\n## 资金\n\n2025年营业收入为2元，需关注回款。";
        var repair=DirectReport.locate(previous,riskSources);
        check(repair!=null && repair.section().startsWith("## 资金"),"locate bad upstream amount");
        check(repair.merge("## 资金")==null && repair.merge("## 资金\n\n2025年营业收入为1亿元。\n## 其他\n多余章节")==null,"reject incomplete and extra sections");
        var merged=repair.merge("## 资金\n\n2025年营业收入为1亿元，需关注回款。");
        check(merged.contains("需核对登记信息及实际经营情况。") && riskSources.metricIssues(merged).isEmpty(),"preserve correct chapter");
        check(riskSources.contentIssues(merged+"\n待核实".repeat(60)).isEmpty(),"gaps alone cannot reject direct analysis");
        String intro="# 股权报告\n\n全部红线未触发。\n\n## 其他\n\n红线仍待核实。";
        var top=DirectReport.locate(intro,new ReportSources(new Toolbox(node("equity"),request)));
        check(top!=null && top.merge("# 股权报告\n\n尚需补齐材料再核查红线。").contains("## 其他"),"redline in introduction");
        var insertion=DirectReport.missing(previous,"## 工商\n## 经营\n## 资金",List.of("缺少章节：经营"));
        String complete=insertion.merge("## 经营\n需核对企业经营规模与销售合同。");
        check(complete.indexOf("## 经营")<complete.indexOf("## 资金") && complete.contains("## 工商"),"insert one missing chapter");
        String sample=node("equity").strategy().normalize("# 调查\n## 风险清单\n### 已识别风险：偿债压力\n依据财报，偿债备付率为0.63倍（E011）。\n### 潜在风险：回款压力\n核对账期。\n### 风险点R4：关联占款\n缺少明细，无法计算资金占用率。\n## 说明\n资产=负债+所有者权益，经营现金流（XJ25）。",new Toolbox(node("equity"),request));
        check(com.credit.report.Reports.cleanExplanations("利润总额-所得税=净利润").equals("利润总额扣除所得税后为净利润"),"historical formula");
        check(!has("XJ25|E011|资产=",sample),"clean client presentation");
        var records=new ArrayList<Object>();
        DirectReport.addSections(sample,records);
        var extracted=Handoff.riskItems(records);
        check(extracted.stream().map(x->obj(x).get("status")).toList().equals(List.of("已识别风险","潜在风险","资料缺口")),"classified risks "+extracted);
        check(extracted.stream().allMatch(x->"report_section:1".equals(obj(x).get("step"))),"risk source chapter");
        var check25=obj(FinancialTables.checks(box).get("2025"));
        check(((Number)check25.get("扣除资本开支及本息后的余额（元）")).intValue()==-3744000,"cash gap");
        var due=new Toolbox(node("due_diligence"),request);
        AgentScopeAgent.prepareRequiredData(due,trail);
        var sources=new ReportSources(due);
        String text=sources.independentAnalysis();
        check(text.contains("增速均高于收入增速") && text.contains("38%") && text.contains("3744000元") && text.contains("模拟关联企业乙"),text);
        check(!sources.contentIssues("## 核心结论\n"+text).isEmpty(),"missing chapters");
        var equity=new Toolbox(node("equity"),request);
        AgentScopeAgent.prepareRequiredData(equity,trail);
        var guard=new com.credit.guard.BusinessClaims(equity);
        check(!guard.issues("穿透权重达60%，呈绝对控制格局").isEmpty(),"weight is not control");
        check(!guard.issues("关联交易风险评级：高（因关键交易数据缺失）").isEmpty(),"missing evidence is not high risk");
        check(!guard.issues("**行业名称**：电子器件制造（显示面板）").isEmpty(),"industry conflict");
        check(!guard.issues("主营显示面板制造，行业地位较强").isEmpty(),"unsupported product");
        check(guard.issues("**行业名称**：通用设备制造业").isEmpty(),"registered industry");
        try {
            SkillExecution.requireAnalysis("## 六、财务状况与还款能力分析（京东方H）");
            throw new AssertionError("accepted heading");
        } catch (IllegalArgumentException expected) {}
        String wrong="- **自由现金流**：**7,256万元**（经营现金流14,256万 - 资本开支8,000万 = 6,256万？）。";
        check(!sources.metricIssues(wrong).isEmpty(),"reject inconsistent amount");
        String fixed=FinancialTables.reconcileCashFlow(due,wrong);
        check(fixed.contains("625.6万元") && fixed.contains("374.4万元") && sources.metricIssues(fixed).isEmpty(),fixed);
        check(!sources.metricIssues("| 指标 | 2025年 |\n|---|---|\n| 自由现金流 | 7256万元 |").isEmpty(),"annual table");
        var review=com.credit.report.RedlineReview.build(Map.of("due_diligence","D6 触发"),"agentscope",
                com.credit.report.RiskLibrary.snapshot(box.facts(),"2025"),"2025",false,List.of());
        String rendered=com.credit.report.RedlineReview.render("> **红线预警**：触发 D6\n|编号|结果|依据|\n|---|---|---|\n|D6|触发|短期借款|",review);
        check(!rendered.contains("触发 D6") && rendered.lines().anyMatch(l->l.startsWith("| D6 ") && l.contains("待核实")),rendered);
        check(guard.issues("以主营业务为核心，主营盈利能力增强，主营产品信息待核实。").isEmpty(),"business commentary");
        if (args.length>1) for(int i=1;i<args.length;i++) {
            var dir=java.nio.file.Path.of(args[i],"diagnostics");
            for (String key:List.of("financial","industry","related_party","risk_extraction","verification","enterprise_warning")) {
                var file=dir.resolve(key+"/"+(key.equals("related_party")?"rp_":"")+"attempt_2.normalized.md");
                if(!Files.exists(file)) continue;
                var test=new Toolbox(node(key),request);
                test.skillStepEvents.add(map("summary_origin","model_reported","evidence_refs",List.of("fixture")));
                var body=ReportSources.body(Files.readString(file));
                var issues=new ReportSources(test).contentIssues(body);
                check(issues.isEmpty() && guard.issues(body).stream().noneMatch(s->s.contains("主营业务")),key+" "+issues);
                if(key.equals("financial")) for(int a=1;a<=2;a++) {
                    var draft=Files.readString(dir.resolve("financial/attempt_"+a+".normalized.md"));
                    var converted=com.credit.report.Reports.cleanExplanations(com.credit.report.Reports.normalizeFinancial(draft));
                    check(com.credit.report.Reports.financialLayoutErrors(converted).isEmpty(),"layout "+a+" "+com.credit.report.Reports.financialLayoutErrors(converted));
                }
            }
        }
        if (args.length>0) {
            var dir=java.nio.file.Path.of(args[0],"diagnostics");
            String draft=Files.readString(dir.resolve("financial/attempt_1.normalized.md"));
            check(com.credit.report.Reports.financialLayoutErrors(com.credit.report.Reports.cleanExplanations(draft)).isEmpty(),"layout replay");
            String main=Files.readString(dir.resolve("due_diligence/attempt_1.normalized.md"));
            check(sources.metricIssues(main).stream().anyMatch(m->m.contains("自由现金流")),"cash flow replay");
            check(!FinancialTables.reconcileCashFlow(due,main).contains("7,256万元"),"repair replay");
            check(guard.issues(Files.readString(dir.resolve("equity/attempt_1.normalized.md"))).size()>=3,"equity replay");
        }
        System.out.println("PASS phase coverage, annual calculations, cross-checks and chapter acceptance");
    }
}
