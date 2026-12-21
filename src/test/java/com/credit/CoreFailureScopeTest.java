package com.credit;

import com.credit.agent.Toolbox;
import com.credit.report.ReportSources;
import java.util.*;
import static com.credit.support.Support.*;

/** 核心步骤失败只影响依赖章节：综合结论待核实，其余章节的分析与已取得字段保留。 */
public class CoreFailureScopeTest {
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) {
        var request = new Request("demo006", "京东方C", "2025", "贷前尽调", "tester", "agentscope", map());
        var box = new Toolbox(node("enterprise_warning"), request);
        // 阶段4：风险等级评估 为核心步骤失败；阶段6 为非核心，不影响结论。
        box.skillStepEvents.add(map("summary_origin", "system_limited", "step", "skill_step:4", "status", "limited"));
        var sources = new ReportSources(box);
        check(sources.coreFailed(), "core step failure detected");

        String report = """
                # 京东方C风险预警报告

                ## 经营情况分析

                2025年营业收入同比增长12%，经营现金流净流入。财务健康评级：良好。

                ## 风险等级评估

                财务健康评级：良好。

                ## 综合结论

                综合风险等级：中风险。建议授信500万元。
                """;
        String output = sources.render(report);
        check(output.contains("2025年营业收入同比增长12%"), "acquired field analysis preserved");
        check(output.contains("经营情况分析") && output.contains("财务健康评级：良好。"), "independent chapter rating preserved: " + output);
        check(!has("综合风险等级：中风险|建议授信500万元", output), "overall verdict neutralized");
        check(output.contains("综合风险等级：待核实"), "overall rating marked pending: " + output);

        // 依赖失败步骤主题的章节：该章节内的评级结论必须待核实。
        int riskSection = output.indexOf("## 风险等级评估");
        int conclusion = output.indexOf("## 综合结论");
        check(riskSection >= 0 && conclusion > riskSection, "risk section present");
        String dependent = output.substring(riskSection, conclusion);
        check(dependent.contains("待核实") && !dependent.contains("财务健康评级：良好"), "dependent chapter neutralized: " + dependent);

        var hint = sources.writerHint();
        check(hint.contains("风险等级") && hint.contains("不要整篇写成待核实") && hint.contains("仅将依赖未通过步骤的章节结论写为待核实"),
                "writer hint scopes the failed step topics");

        // 非核心步骤失败不改变结论，保持原行为。
        var nonCore = new Toolbox(node("enterprise_warning"), request);
        nonCore.skillStepEvents.add(map("summary_origin", "system_limited", "step", "skill_step:6", "status", "limited"));
        var normal = new ReportSources(nonCore);
        check(!normal.coreFailed() && normal.render("## 综合结论\n\n综合风险等级：中风险。").contains("中风险"),
                "non-core failure leaves verdict unchanged");
        System.out.println("PASS core failure affects only dependent chapters and global verdict");
    }
}
