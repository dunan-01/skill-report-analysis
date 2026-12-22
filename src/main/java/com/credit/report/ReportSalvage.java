package com.credit.report;

import com.credit.agent.Toolbox;
import com.credit.guard.ReportRules;
import java.util.*;
import static com.credit.support.Support.*;

/** A review copy may reuse draft paragraphs only after all delivery rules run again. */
public final class ReportSalvage {
    private ReportSalvage() {}
    public record Copy(String markdown,List<Map<String,Object>> isolated) {}
    private static final Set<String> LOCAL=Set.of("base.provenance","base.metrics","base.analysis");

    public static Optional<Copy> recover(Toolbox box,ReportSources sources,String draft,ReportRules.Decision decision) {
        if (draft==null || decision==null || decision.has("block") || decision.revisions().isEmpty()
                || decision.findings().stream().anyMatch(f->f.action().equals("revise") && !LOCAL.contains(f.id())))
            return Optional.empty();

        var isolated=new ArrayList<Map<String,Object>>();
        var kept=new ArrayList<String>();
        boolean hasContent=false;
        String heading="";
        int index=0;
        boolean sparse=decision.findings().stream().anyMatch(f->f.id().equals("base.analysis") && f.action().equals("revise"));
        boolean scenarioConflict=decision.revisions().stream().anyMatch(s->s.contains("情景") || s.contains("阈值"));
        // Keep tables and contiguous lists intact. They must not lose their column labels or assumptions.
        for (String block:ReportSources.body(draft).split("\\R\\h*\\R+|\\R(?=#{1,6}\\h)")) {
            if (block.isBlank()) continue;
            index++;
            boolean title=block.matches("#{1,6}\\h+[^\\r\\n]+");
            if (title) heading=block;
            var issues=new LinkedHashSet<>(sources.violations(block));
            issues.addAll(sources.metricIssues(block));
            if (!title && (has("综合结论|综合判断|评级结论|授信建议|审批意见|建议额度|建议授信",heading+"\n"+block)
                    || scenarioConflict && has("压力情景|压力测试|轻度压力|中度压力|重度压力|外部压力|收入下降",block)))
                issues.add("结论或压力分析依赖待复核资料");
            if (!issues.isEmpty()) {
                isolated.add(map("block",index,"issues",List.copyOf(issues)));
                kept.add("> 本段依据尚待核实，相关结论暂不采用。");
            } else {
                kept.add(block);
                if (!title && !block.matches("[-* ]+")) hasContent=true;
            }
        }
        if (sparse) {
            if (!draft.contains("## 已取得资料与分析")) kept.add(sources.independentAnalysis());
            var observations=new LinkedHashSet<String>();
            for (Object item:box.skillStepEvents) {
                var step=obj(item);
                if (!"model_reported".equals(step.get("summary_origin")) || arr(step.get("evidence_refs")).isEmpty()) continue;
                var summary=str(sources.limitedStep(step,new LinkedHashSet<>()).get("summary")).strip();
                if (!summary.isBlank() && !draft.contains(summary)) observations.add(summary);
            }
            if (!observations.isEmpty()) kept.add("## 分阶段核查依据\n\n"+String.join("\n\n",observations));
        }
        if (!hasContent || (!sparse && isolated.isEmpty())) return Optional.empty();
        String body=String.join("\n\n",kept);
        String note="\n\n> 核查说明：已隔离 "+isolated.size()+" 处待复核内容。其余内容仅供核查，不能据此排除风险或作出授信决定。";
        if (isolated.isEmpty()) note="\n\n> 本稿已补充可核查依据，综合判断须人工复核。";
        int firstBreak=body.indexOf('\n');
        if (!body.startsWith("# ") || firstBreak<0) return Optional.empty();
        String report=sources.render(body.substring(0,firstBreak)+note+body.substring(firstBreak));
        var node=box.node;
        var checked=ReportRules.delivery(node.strategy().validation(),node.key(),report,box.request.name(),sources);
        if (checked.has("block") || !checked.revisions().isEmpty()) return Optional.empty();
        return Optional.of(new Copy(report,List.copyOf(isolated)));
    }
}
