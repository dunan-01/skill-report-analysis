package com.credit.report;

import com.credit.agent.Toolbox;
import java.util.*;
import static com.credit.support.Support.*;

/** Business-facing disclosures. Never use rejected model prose or raw validation errors here. */
public final class ReportLimitations {
    private ReportLimitations() {}
    public static final String HEADING="## 调查限制及待核实事项";
    public static final String SUMMARY="本次仅列示分项核查记录，未形成完整调查报告。请逐项复核，不能据此排除风险或作出授信决定。";

    public static String finish(String report, Toolbox box, String review) {
        var rows=new LinkedHashSet<String>();
        for (Object raw:box.skillStepEvents) {
            var step=obj(raw);
            String name=str(step.get("message")).replaceFirst("^(?:步骤|阶段)\\s*\\d+\\s*[：:]\\s*","")
                    .replace('|','｜').replaceAll("[\\r\\n]+"," ");
            if (name.isBlank()) name=box.node.label();
            if ("system_limited".equals(step.get("summary_origin"))) {
                boolean core=box.node.core(str(step.get("step")));
                String reason=str(step.get("summary")).contains("超时") ? "未能在本次调查中完成核查" : "本次分析未能形成可核实的结论";
                rows.add("| "+name+" | "+reason+(core?"，综合判断待核实":"，本项结论暂不采用")+" | 对照原始资料复核"+name+"的判断依据 |");
            } else if ("insufficient_data".equals(step.get("result_status")) || "limited".equals(step.get("status"))) {
                var materials=new LinkedHashSet<String>();
                for (Object item:arr(step.get("missing_sources"))) {
                    String gap=str(item);
                    if (has("发票|invoice",gap)) materials.add("发票明细");
                    if (has("银行流水|资金流水|fund_flow",gap)) materials.add("资金流水");
                    if (gap.contains("合同")) materials.add("合同原件");
                    if (gap.contains("征信")) materials.add("征信资料");
                    if (has("到期结构|还款安排|还款计划",gap)) materials.add("债务到期及还款明细");
                    if (gap.contains("账龄")) materials.add("账龄明细");
                    if (gap.contains("审计报告")) materials.add("审计报告");
                }
                String action=materials.isEmpty() ? "对照本项所列资料缺口补充佐证" : "补充核对"+String.join("、",materials);
                rows.add("| "+name+" | 现有资料不足以完成全部核查 | "+action+" |");
            }
        }
        if (!review.isBlank()) rows.add("| 报告范围 | "+review+" | 对照原始资料复核后再使用相关结论 |");
        if (rows.isEmpty()) return report;
        return report.stripTrailing()+"\n\n"+HEADING+"\n\n| 待核实事项 | 影响范围 | 建议核查内容 |\n|---|---|---|\n"
                +String.join("\n",rows)+"\n";
    }

    // Only project old system notices when reading an archive. Keep signed handoff hashes intact.
    public static String historical(String markdown) {
        if (!legacyNotice(markdown)) return markdown;
        String text=markdown.replaceFirst("(?m)^(# [^\\r\\n]+)（受限稿）\\h*$","$1")
                .replace("，受限稿）","，相关结论待核实）")
                .replace("待核实（核心步骤未通过，须人工复核）","待核实")
                .replace("受限交付：已隔离","核查说明：已隔离")
                .replace("以下仅为步骤摘要，未经交付校验，须人工复核。",SUMMARY);
        if (text.contains("> 步骤待复核：") || text.contains("> 受限交付：")) {
            text=text.replaceFirst("(?m)^> (?:步骤待复核|受限交付)：",HEADING+"\n\n$0")
                    .replace("> 步骤待复核：", "- 请复核以下事项。")
                    .replace("。未采信这些步骤的模型结论。","。相关结论暂不采用。")
                    .replace("> 受限交付：调查步骤或报告校验存在待核实项，须人工复核。","- 相关调查结论仍需对照原始资料复核。")
                    .replace("> 受限交付：","- 核查说明：");
        }
        return text;
    }

    public static boolean legacyNotice(String text) {
        return text.contains("受限稿") || text.contains("受限交付：") || text.contains("步骤待复核：")
                || text.contains("核心步骤未通过，须人工复核");
    }
}
