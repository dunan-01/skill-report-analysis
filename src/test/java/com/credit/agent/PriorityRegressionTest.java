package com.credit.agent;

import com.credit.guard.ReportRules;
import com.credit.report.ReportSources;
import com.credit.report.Reports;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public class PriorityRegressionTest {
    static void check(boolean ok,String name) { if (!ok) throw new AssertionError(name); }
    static void reject(Runnable run) {
        try { run.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("invalid input accepted");
    }
    static String fence(String value) { return "```json\n"+value+"\n```\n"; }

    public static void main(String[] args) throws Exception {
        var req=new Request("demo005","京东方C","2025","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("financial"),req);
        var sources=new ReportSources(box);
        String sample="### 2.1 核心盈利指标\n\n| 指标 | 2025年 |\n|---|---|\n| 净资产收益率（归母口径，非扣非） | 19.5% |\n";
        String normalized=Reports.normalizeFinancial(sample);
        check(normalized.contains("| 净资产收益率 | 19.5% |") && normalized.contains("归母口径，非扣非"),"preserve notes");
        check(normalized.equals(Reports.normalizeFinancial(normalized)),"idempotent");
        String wrong="2025年净利润13,200,000元，净利率12.41%，净现比1.15。";
        check(!sources.metricIssues(wrong).isEmpty(),"mixed profit basis");
        check(sources.metricIssues("2025年归母净利润12,408,000元，净利率12.41%，净现比1.15。DSCR=0.6256倍").isEmpty(),"rounded metrics");
        check(!sources.metricIssues("收入下降10%情景，DSCR≈1.47倍").isEmpty(),"missing scenario assumptions");
        String table="| 指标 | 2025年 | 行业 |\n|---|---|---|\n| 净利率 | 13.2% | 6% |";
        check(!sources.metricIssues(table).isEmpty() && sources.metricIssues(table.replace("13.2","12.41")).isEmpty(),"annual columns");
        check(ReportRules.delivery(box.node.strategy().validation(),"financial",wrong,"京东方C",sources).findings()
                .stream().anyMatch(f->f.id().equals("base.metrics") && f.action().equals("revise")),"metric revision");
        var field=SkillExecution.correctionField(box,new SkillExecution.FactMismatch("2025/ZCFZ06 已有数据"));
        check("应收账款".equals(field.get("field")) && field.get("amount")!=null,"correction includes fact");
        var index=new EvidenceIndex();
        index.registerUpstream(map("industry",map("steps",List.of(map("step","skill_step:2")))));
        var result=map("evidence_refs",List.of("upstream/industry/step:2","upstream/industry/skill_step:2"));
        var changes=new HashSet<String>();
        index.resolve(result,changes);
        check(arr(result.get("evidence_refs")).size()==1 && changes.contains("upstream_ref_normalized"),"authorized alias");
        reject(()->index.resolve(map("evidence_refs",List.of("upstream/industry/step:3")),changes));
        reject(()->index.resolve(map("evidence_refs",List.of("upstream/equity/step:2")),changes));
        var refs=new ArrayList<String>();
        for (int i=0;i<40;i++) refs.add("field/"+i);
        refs.add("field/1");
        var step=map("summary","字".repeat(1318),"status","completed","evidence_refs",refs);
        check(arr(SkillExecution.parse(json(step),null).value().get("evidence_refs")).size()==40,"deduplicate first");
        refs.add("field/40");
        reject(()->SkillExecution.parse(json(step),null));
        box.skillStepEvents.add(step);
        check(json(ModelContext.recentSteps(box)).contains("长摘要") && str(obj(ModelContext.steps(box).get(0)).get("summary")).length()==1318,"bounded history only");
        String a=fence(json(map("summary","甲","status","completed")));
        String b=fence(json(map("status","completed","summary","甲")));
        check(SkillExecution.parse(a+b,null).method().equals("json_consensus"),"same object");
        String bare=json(map("status","completed","summary","甲"));
        check(SkillExecution.parse(bare+"\n"+bare,null).method().equals("json_consensus"),"bare duplicate");
        reject(()->SkillExecution.parse(bare+bare.replace("甲","乙"),null));
        reject(()->SkillExecution.parse(a+b.replace("甲","乙"),null));
        String byId=fence(json(map("skill_step:2",map("summary","乙"))))+fence(json(map("skill_step:3",map("summary","丙"))));
        check("乙".equals(SkillExecution.decode(byId,null,"skill_step:2").value().get("summary")),"current step only");

        if (args.length>0) {
            Path root=Path.of(args[0]).resolve("diagnostics");
            for (int n=1;n<=3;n++) {
                String report=Reports.normalizeFinancial(Files.readString(root.resolve("financial/attempt_"+n+".raw.md")));
                var errors=ReportRules.delivery(box.node.strategy().validation(),"financial",sources.render(report),"京东方C",sources).revisions();
                check(errors.isEmpty(),"financial draft "+n+errors);
            }
            var issues=sources.metricIssues(Files.readString(root.resolve("risk_evidence/attempt_2.normalized.md")));
            System.out.println("Historical financial drafts passed, risk report findings "+issues);
            check(issues.size()>=3 && issues.stream().anyMatch(i->i.contains("混用")),"detect risk report conflicts");
            var longStep=SkillExecution.parse(Files.readString(root.resolve("risk_extraction/skill_step_3_2.raw.md")),null);
            check(str(longStep.value().get("summary")).length()>1000,"historical long response accepted");
            for (String agent:List.of("enterprise_warning","risk_extraction")) {
                String raw=Files.readString(root.resolve(agent+"/skill_step_5_2.raw.md"));
                reject(()->SkillExecution.parse(raw,null));
            }
        }
        System.out.println("PASS financial consistency, safe JSON selection, upstream aliases and step budgets");
    }
}
