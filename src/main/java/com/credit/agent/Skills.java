package com.credit.agent;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.pipeline.Workflow;
import static com.credit.support.Support.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class Skills {

    public static final Map<String, Object> CONTRACTS = obj(parse(resource("rules/contracts.json")));

    /** 工具中文标签来自 config/workflow.json 的 tool_labels，不再在代码中重复维护。 */
    public static final Map<String, String> LABELS = Workflow.toolLabels();

    public static String rule(String key) {
        return str(CONTRACTS.get(key));
    }

    public static String text(Node n) {
        return resource("skills/" + n.skill() + "/SKILL.md");
    }

    public static String analysis(String text) {
        text = text.replaceAll("(?msi)^ {0,3}```[^\\n]*\\n.*?^ {0,3}```[ \\t]*$",
                "（代码示例省略；结构或股权关系使用纯Markdown表格表达）");
        text = text.replaceAll("(?i)```(?:json|mermaid|markdown)?", "代码围栏");
        text = text.replaceFirst("(?s)\\A---\\s*\\n.*?\\n---\\s*\\n", "");
        var sb = new StringBuilder();
        int skipLevel = 0;
        var lines = text.split("\n", -1);
        for (var line : lines) {
            var m = Pattern.compile("^(#{1,6})\\s+(.+)$").matcher(line);
            if (m.find()) {
                int level = m.group(1).length();
                if (skipLevel > 0 && level <= skipLevel) {
                    skipLevel = 0;
                }
                if (has("^(?:(?:[一二三四五六七八九十]+|\\d+)[、.．]\\s*)?(?:审计日志|审计追踪|示例|踩坑记录|当前 Demo 接入与编排)",
                        m.group(2).strip())) {
                    skipLevel = level;
                }
            }
            if (skipLevel == 0) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString().strip()
                .replace("Mermaid", "Markdown关系表")
                .replace("mermaid", "Markdown关系表")
                .replace("红色标注", "Markdown引用加粗警示（颜色由页面负责）");
    }

    public static String delivery(String text) {
        text = analysis(text);
        var m = Pattern.compile("(?m)^#{1,2}\\s+[^\\n]*(?:报告|分析)[^\\n]*(?:[—－-]|\\[客户|\\[企业)[^\\n]*$").matcher(text);
        return m.find() ? text.substring(m.start()) : text;
    }

    public static String stepSystem(Node node, DataProvider provider) {
        var prompt = new StringBuilder("你负责"+node.label()+(AnalysisPhases.active(node)
                ? "的指定业务阶段。每阶段只返回步骤JSON，不生成整份报告。"
                : "的指定调查步骤。遵守各步前置条件。只返回步骤JSON，不生成整份报告，不采用客户报告模板。")
                + "报告输出类步骤只汇总结构化结论与报告要点，不生成完整报告正文、模板章节或免责声明；完整 Markdown 报告统一由报告撰写阶段成文。"
                + "当前步骤的操作要求以本轮输入为准。工具已注册不代表取得结果；只依据实际返回的数据分析。"
                + "evidence_refs只列实际证据，未调用/未取得的来源放missing_sources，不能在summary中声称已取得。"
                + "资料不足时明确说明，禁止输出内部思考过程。"+provider.provenanceRule()+rule("STEP_EXECUTION_RULES"));
        if (AnalysisPhases.active(node)) prompt.append("本轮执行一个业务阶段。检查项是覆盖范围，只返回一个综合结果。目标章节字段用于组织summary中的成文段落，不输出整篇报告。");
        if (node.strategy().riskReview()) prompt.append(com.credit.report.RiskLibrary.instructions());
        return prompt.toString();
    }

    static List<String> defaultReferences(String skill) {
        String root="skills/"+skill+"/references/";
        return resourceFiles(root.substring(0,root.length()-1)).stream()
                .filter(f -> f.endsWith(".md") && !f.contains("template") && !f.contains("example"))
                .map(f -> f.substring(root.length())).toList();
    }

    public static String reference(String skill,String selector) {
        if (!selector.matches("[a-zA-Z0-9_-]+\\.md(?:#[一二三四五六七八九十]+)?")
                || selector.contains("template") || selector.contains("example"))
            throw new IllegalArgumentException("非法步骤参考文件 "+selector);
        String[] parts=selector.split("#");
        var path="skills/"+skill+"/references/"+parts[0];
        String content=analysis(resource(path));
        if (parts.length==1) return content;
        for (String section:content.split("(?m)(?=^##\\h+)"))
            if (section.startsWith("## "+parts[1]+"、")) return section.strip();
        throw new IllegalArgumentException("步骤参考章节不存在 "+skill+"/"+selector);
    }

    /** Keep the original detailed template as the single source of truth. */
    public static String enterpriseWarningTemplate() {
        String source = resource("skills/enterprise-risk-warning/references/templates.md");
        var match = Pattern.compile("(?s)## 模板 1：风险预警报告（详细版）\\s*```markdown\\s*\\n(.*?)\\n```").matcher(source);
        if (!match.find()) throw new IllegalArgumentException("企业风险预警详细版模板缺失");
        return match.group(1).strip();
    }

    public record Step(String id, String label, String instructions) {}

    /** 报告输出/结论汇总类步骤：只产出结构化结论，完整 Markdown 报告由报告撰写阶段统一生成。 */
    public static boolean conclusionStep(Step step) {
        return has("报告输出|输出最终报告|生成财务分析报告|格式整合输出|报告聚合|风险评估与授信建议生成|综合判断与授信建议|风险趋势研判", step.label());
    }

    /** Read executable steps from Skill definitions, using the same heading boundaries as Python. */
    public static List<Step> steps(Node node) {
        if (!node.strategy().direct()) return AnalysisPhases.steps(node);
        return List.of(new Step("skill_step:0","资料确认与核算","核对已取得的数据来源、上游分析及资料缺口。"));
    }

    public static List<Step> checklist(Node node) {
        String text = text(node);
        var matches = Pattern.compile("(?m)^###\\s+(?:步骤|阶段)\\s*(\\d+)\\s*[:：]\\s*(.+)$").matcher(text);
        var result = new ArrayList<Step>();
        while (matches.find()) {
            String title = matches.group(2).split("\\s*\\[(?:数据来源|确认机制)|[（(]数据来源", 2)[0].strip();
            String rest = text.substring(matches.end());
            var end = Pattern.compile("(?m)^#{1,3}\\s").matcher(rest);
            result.add(new Step("skill_step:" + matches.group(1), (node.strategy().profile()==ExecutionStrategy.Profile.WARNING ? "阶段" : "步骤") + matches.group(1) + "：" + title,
                    end.find() ? rest.substring(0, end.start()) : rest));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("技能没有可执行步骤：" + node.key());
        return List.copyOf(result);
    }

    /** Display planned checks from the current Skill step, never as completed findings. */
    public static List<String> stepFocus(Step step) {
        var checks = step.instructions().lines()
                .map(String::strip)
                .map(line -> line.replaceFirst("^(?:>\\s*)+", "")
                        .replaceFirst("^(?:[-*+]\\s+|\\d+[.、]\\s*)", "")
                        .replace("**", "").replace("`", ""))
                .filter(line -> !line.isBlank() && !line.startsWith("#") && !line.startsWith("|"))
                .filter(line -> !has("^(?:运行|数据来源|确认机制|执行主体|✅|❌|验证通过|验证失败|对抗模型偷懒)|scripts/|./run\\.sh|```", line))
                .limit(3)
                .map(line -> line.substring(0, line.offsetByCodePoints(0, Math.min(140, line.codePointCount(0, line.length())))))
                .toList();
        return checks.isEmpty() ? List.of(step.label()) : checks;
    }

    public static Map<String,Object> phaseChecks(Node node) {
        var mapping=map();
        if (AnalysisPhases.active(node))
            for (var step:steps(node)) mapping.put(step.id(),AnalysisPhases.checks(node,step.id()));
        return mapping;
    }

    public static Map<String, Object> stepDetails(Node node) {
        var details = map();
        for (var step : steps(node)) details.put(step.id(), stepFocus(step));
        return details;
    }

    public static boolean onDemand(String key) {
        return NODES.stream().filter(n -> n.key().equals(key)).map(Support.Node::onDemand).findFirst().orElse(true);
    }

    /** 仅供默认配置查询。执行任务使用其自身的 DataProvider。 */
    public static List<String> tools(String key) {
        return DataProvider.configured(Map.of()).tools(key);
    }

    /** 当前单轮分析的业务范围；不是已经逐项执行完成的步骤。 */
    public static List<String> focus(String key) {
        return NODES.stream().filter(n -> n.key().equals(key)).map(Support.Node::focus).findFirst().orElse(List.of());
    }

    public static String analysisLabel(String key) {
        return NODES.stream().filter(n -> n.key().equals(key)).map(Support.Node::analysisLabel)
                .findFirst().orElse("执行技能分析");
    }

    public static String toolLabel(String key, String tool) {
        if (!tool.equals("query_skill_data")) return LABELS.getOrDefault(tool, "执行业务工具");
        return NODES.stream().filter(n -> n.key().equals(key)).map(Support.Node::skillDataLabel)
                .filter(label -> !label.isBlank()).findFirst()
                .orElseGet(() -> LABELS.getOrDefault(tool, "查询本技能数据来源接口"));
    }

    public static String dataLabel(String key) {
        return "准备" + node(key).label() + "的接口与工具";
    }

    public static Map<String, Object> workflows() {
        return workflows(DataProvider.configured(Map.of()));
    }

    public static Map<String, Object> workflows(DataProvider provider) {
        var result = map();
        for (var n : NODES) {
            var steps = new ArrayList<>();
            if (!n.upstream().isEmpty()) steps.add(List.of("dependencies", "等待必需上游报告"));
            steps.add(List.of("data", dataLabel(n.key())));
            if (!onDemand(n.key())) for (var tool : provider.tools(n.key())) steps.add(List.of("tool:" + tool, toolLabel(n.key(), tool)));
            for (var step : steps(n)) steps.add(List.of(step.id(), step.label()));
            steps.add(List.of("report", n.strategy().direct() ? "综合分析及报告撰写" : "整理" + n.label() + "报告正文"));
            steps.add(List.of("validation", "校验" + n.label() + "报告交付规范"));
            result.put(n.key(), steps);
        }
        return result;
    }
}
