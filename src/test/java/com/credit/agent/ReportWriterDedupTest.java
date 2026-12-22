package com.credit.agent;

import com.credit.data.DataProvider;
import java.util.List;
import java.util.Map;
import static com.credit.support.Support.*;

/** P1-1：报告输出类步骤只产出结构化结论，完整 Markdown 报告统一由 writer 成文，避免两处重复写报告。 */
public class ReportWriterDedupTest {
    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        var provider = DataProvider.configured(Map.of());
        for (Node node : NODES) {
            var steps = Skills.checklist(node);
            var conclusions = steps.stream().filter(Skills::conclusionStep).toList();
            check(!conclusions.isEmpty(), node.key() + " has a conclusion step");
            for (var step : conclusions) {
                String text = step.instructions();
                check(text.contains("不输出完整 Markdown 报告"), node.key() + "/" + step.id() + " defers full report to writer");
                check(!text.contains("使用 `assets/") && !text.contains("报告必须包含以下章节")
                        && !text.contains("输出结尾必须引用免责声明"), node.key() + "/" + step.id() + " has no report template instructions");
            }
            String system = Skills.stepSystem(node, provider);
            check(system.contains("只返回步骤JSON") && system.contains("不生成整份报告")
                    && system.contains("完整 Markdown 报告统一由报告撰写阶段成文"), node.key() + " step system separates writing");
            String writer = SkillExecution.writerSystem(node.key());
            if (node.strategy().direct()) {
                var prompt=node.strategy().prompt(node,new Request("D","企业","2025","贷前尽调","t","agentscope",map()),provider);
                check(writer.contains("独立完成深度分析") && prompt.contains("Skill 业务要求") && !prompt.contains("只按模板整合成文"),
                        node.key()+" independent analysis");
                continue;
            }
            check(writer.contains("只负责按模板整合成文") && writer.contains("不重复执行分析"), node.key() + " writer only composes");
            String prompt = node.strategy().prompt(node, new Request("D", "企业", "2025", "贷前尽调", "t", "agentscope", map()), provider);
            check(prompt.contains("只按模板整合成文") && !prompt.contains("请先自主调用"), node.key() + " writer prompt does not re-query");
        }
        var industry = node("industry");
        var industrySteps = Skills.checklist(industry);
        check(Skills.conclusionStep(industrySteps.get(industrySteps.size() - 1)), "last industry step is conclusion");
        check(!Skills.conclusionStep(industrySteps.get(0)), "data confirmation is not a conclusion step");
        System.out.println("PASS direct writer analyzes independently, phased writer composes once");
    }
}
