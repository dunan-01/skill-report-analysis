package com.credit;

import com.credit.agent.*;
import com.credit.guard.ReportRules;
import com.credit.report.*;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public final class ReportRecoveryTest {
    static void check(boolean ok,String msg) { if (!ok) throw new AssertionError(msg); }
    static final Request REQ=new Request("demo005","京东方C","2025","贷前尽调","tester","agentscope",map());
    static ReportRules.Decision evaluate(Toolbox box,ReportSources sources,String report) {
        return ReportRules.delivery(box.node.strategy().validation(),box.node.key(),report,box.request.name(),sources);
    }
    public static void main(String[] args) throws Exception {
        var box=new Toolbox(node("risk_evidence"),REQ);
        box.activeStep="skill_step:1";
        box.call("query_financial_data",map());
        var sources=new ReportSources(box);
        for (String good:List.of("不得声称已查询实时权威数据库","不能认为已查询实时权威数据库",
                "并未查询实时权威数据库","本次模拟数据不代表已查询实时权威数据库"))
            check(sources.violations(good).isEmpty(),good);
        for (String bad:List.of("已查询实时权威数据库","不得声称已查询实时权威数据库，但已查询实时权威数据库",
                "并未查询实时权威数据库却已查询国家企业信用信息公示系统","不得声称已查询实时权威数据库且全部为真实数据"))
            check(!sources.violations(bad).isEmpty(),bad);
        for (String good:List.of("净利率11.96%→12.41%稳步提升","偿债备付率（DSCR）：0.57-0.63",
                "DSCR约0.59—0.63","2023年至2025年净利率12.11%→12.26%→12.41%","2025年净利率12.41%"))
            check(sources.metricIssues(good).isEmpty(),good);
        for (String bad:List.of("2025年DSCR为0.57","2025年净利率为11.96%","净利率11.96%→12.41%，DSCR为0.12",
                "2023年净利率12.11%，2025年净利率99%","2023年至2025年净利率12.11%→99%",
                "2023年至2025年净利率12.11%→99%→12.41%","2023年至2025年DSCR约0.59—0.63，2025年净利率99%"))
            check(!sources.metricIssues(bad).isEmpty(),bad);

        String draft=sources.render("# 京东方C风险报告\n\n## 主体信息\n\n基本信息待补充。\n\n## 核查\n\n已查询实时权威数据库。\n\n2025年DSCR为0.15。\n\n## 其他\n\n保留合规内容。");
        var decision=evaluate(box,sources,draft);
        var copy=ReportSalvage.recover(box,sources,draft,decision).orElseThrow();
        check(copy.isolated().size()==2 && copy.markdown().contains("基本信息待补充") && copy.markdown().contains("保留合规内容")
                && !copy.markdown().contains("实时权威数据库") && !copy.markdown().contains("0.15") && copy.markdown().contains("核查说明"),"selective isolation");
        check(evaluate(box,sources,copy.markdown()).revisions().isEmpty(),"revalidated");
        for(String action:List.of("block","revise")) {
            var findings=new ArrayList<>(decision.findings());
            findings.add(new ReportRules.Finding("financial.layout","error",action,"模板不合规"));
            check(ReportSalvage.recover(box,sources,draft,new ReportRules.Decision(findings)).isEmpty(),"cannot bypass "+action);
        }
        var warn=new Toolbox(node("enterprise_warning"),REQ);
        String verdict="| 综合风险等级 | 中风险 |\n\n风险等级：低风险。红线D1已触发。\n建议授信500万元。";
        warn.skillStepEvents.add(map("summary_origin","system_limited","step","skill_step:6","status","limited"));
        check(new ReportSources(warn).render(verdict).contains("中风险"),"non-core unchanged");
        warn.skillStepEvents.add(map("summary_origin","system_limited","step","skill_step:4","status","limited"));
        warn.skillStepEvents.add(map("summary_origin","model_reported","step","skill_step:5","summary",verdict));
        var constrained=new ReportSources(warn);
        String output=constrained.render(verdict+"\n\n| 事件 | 风险等级 | 建议额度 |\n|---|---|---|\n| 逾期 | 高风险 | 500万元 |");
        check(constrained.writerHint().contains("skill_step:4") && !constrained.writerHint().contains("skill_step:6"),"core hint");
        check(!has("中风险|低风险|高风险|500万元",output) && output.contains("待核实") && output.contains("红线D1已触发") && output.contains("逾期"),output);
        check(!Handoff.encode(warn.node.key(),new Agents.Result(output,warn,true)).contains("中风险"),"handoff isolation");
        var normal=new Toolbox(node("verification"),REQ);
        check(ReportLimitations.finish("正文",normal,"").equals("正文"),"no empty appendix");
        normal.skillStepEvents.add(map("message","步骤3：交叉验证","status","limited","result_status","insufficient_data",
                "missing_sources",List.of("合同、银行流水","内部路径/secret")));
        String notes=ReportLimitations.finish("正文",normal,"");
        check(notes.contains("交叉验证") && notes.contains("合同原件") && notes.contains("资金流水")
                && !notes.contains("secret"),"business gaps only");
        String archive="# 测试（受限稿）\n\n> 步骤待复核：阶段3：交叉验证。未采信这些步骤的模型结论。\n\n> 受限交付：调查步骤或报告校验存在待核实项，须人工复核。";
        String view=ReportLimitations.historical(archive);
        check(view.contains("交叉验证") && view.contains(ReportLimitations.HEADING) && !ReportLimitations.legacyNotice(view)
                && view.equals(ReportLimitations.historical(view)),"historical disclosure");
        if (args.length>0) {
            Path dir=Path.of(args[0]).resolve("diagnostics");
            for (String agent:List.of("industry","due_diligence","financial")) {
                String md=Files.readString(dir.resolve(agent+"/attempt_"+(agent.equals("financial")?1:2)+".normalized.md"));
                check(sources.metricIssues(md).isEmpty(),"historical metrics "+agent);
                if (agent.equals("industry")) check(sources.violations(md).isEmpty(),"historical disclaimer");
            }
            String rating=constrained.render(Files.readString(dir.resolve("enterprise_warning/attempt_2.normalized.md")));
            check(!rating.contains("中风险") && rating.contains("待核实"),"historical rating");
        }
        System.out.println("PASS denial scope, trends and ranges, revalidated recovery, core verdict and handoff");
    }
}
