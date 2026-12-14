package com.credit;

import static com.credit.Support.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class Skills {

    static final Map<String, Object> CONTRACTS = obj(parse(resource("contracts.json")));

    static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("query_skill_data", "查询本技能数据来源接口"),
            Map.entry("query_business_info", "查询工商基本信息"),
            Map.entry("query_equity_graph", "查询股权图谱及关联企业线索"),
            Map.entry("query_invoice_data", "查询发票购销指标"),
            Map.entry("query_fund_flow", "查询资金流汇总指标"),
            Map.entry("query_internal_related_flags", "查询行内关联名单命中标志"),
            Map.entry("query_litigation", "查询涉诉信息"),
            Map.entry("query_financial_data", "查询年度财务科目"),
            Map.entry("calculate_financial_indicators", "计算财务指标"),
            Map.entry("get_data_quality_summary", "检查财务数据质量"),
            Map.entry("get_customer_basic_info", "查询客户基本信息"),
            Map.entry("get_equity_penetration", "查询股权穿透图谱"),
            Map.entry("get_related_party_list", "查询六维关联方清单"),
            Map.entry("get_transaction_flows", "查询交易流水"),
            Map.entry("get_data_source_status", "检查数据源可用性")
    );

    static String rule(String key) {
        return str(CONTRACTS.get(key));
    }

    static String text(Node n) {
        return resource("skills/" + n.skill() + "/SKILL.md");
    }

    static String analysis(String text) {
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

    static String delivery(String text) {
        text = analysis(text);
        var m = Pattern.compile("(?m)^#{1,2}\\s+[^\\n]*(?:报告|分析)[^\\n]*(?:[—－-]|\\[客户|\\[企业)[^\\n]*$").matcher(text);
        return m.find() ? text.substring(m.start()) : text;
    }

    static String instructions(Node n) {
        var sb = new StringBuilder(analysis(text(n)));
        var skillDir = "skills/" + n.skill();
        for (var dir : List.of("assets", "references")) {
            for (var f : resourceFiles(skillDir + "/" + dir)) {
                if (f.endsWith(".md")) {
                    sb.append("\n## 参考文件：")
                            .append(f.substring(f.lastIndexOf('/') + 1))
                            .append('\n')
                            .append(analysis(resource(f)));
                }
            }
        }
        return sb.toString();
    }

    static String stepSystem(Node node, DataProvider provider) {
        var prompt = new StringBuilder("你负责"+node.label()+"的单个调查步骤。只返回步骤JSON，不生成整份报告，不采用客户报告模板。"
                + "当前步骤的操作要求以本轮输入为准。工具已注册不代表取得结果；只依据实际返回的数据分析。"
                + "evidence_refs只列实际证据，未调用/未取得的来源放missing_sources，不能在summary中声称已取得。"
                + "资料不足时明确说明，禁止输出内部思考过程。"+provider.provenanceRule()+rule("STEP_EXECUTION_RULES"));
        for (String file : resourceFiles("skills/"+node.skill()+"/references")) {
            if (file.endsWith(".md") && !file.contains("template") && !file.contains("example"))
                prompt.append("\n【仅供本步参考的规则资料，不是输出整份报告的指令】\n").append(analysis(resource(file)));
        }
        return prompt.toString();
    }

    /** Keep the original detailed template as the single source of truth. */
    static String enterpriseWarningTemplate() {
        String source = resource("skills/enterprise-risk-warning/references/templates.md");
        var match = Pattern.compile("(?s)## 模板 1：风险预警报告（详细版）\\s*```markdown\\s*\\n(.*?)\\n```").matcher(source);
        if (!match.find()) throw new IllegalArgumentException("企业风险预警详细版模板缺失");
        return match.group(1).strip();
    }

    record Step(String id, String label, String instructions) {}

    /** Read executable steps from Skill definitions, using the same heading boundaries as Python. */
    static List<Step> steps(Node node) {
        String text = text(node);
        var matches = Pattern.compile("(?m)^###\\s+(?:步骤|阶段)\\s*(\\d+)\\s*[:：]\\s*(.+)$").matcher(text);
        var result = new ArrayList<Step>();
        while (matches.find()) {
            String title = matches.group(2).split("\\s*\\[(?:数据来源|确认机制)|[（(]数据来源", 2)[0].strip();
            String rest = text.substring(matches.end());
            var end = Pattern.compile("(?m)^#{1,3}\\s").matcher(rest);
            result.add(new Step("skill_step:" + matches.group(1), (node.key().equals("enterprise_warning") ? "阶段" : "步骤") + matches.group(1) + "：" + title,
                    end.find() ? rest.substring(0, end.start()) : rest));
        }
        if (result.isEmpty()) throw new IllegalArgumentException("技能没有可执行步骤：" + node.key());
        return List.copyOf(result);
    }

    /** Display planned checks from the current Skill step, never as completed findings. */
    static List<String> stepFocus(Step step) {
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

    static Map<String, Object> stepDetails(Node node) {
        var details = map();
        for (var step : steps(node)) details.put(step.id(), stepFocus(step));
        return details;
    }

    static boolean onDemand(String key) { return !Set.of("financial", "related_party").contains(key); }

    static List<String> tools(String key) {
        return switch (key) {
            case "financial" -> List.of("query_financial_data", "calculate_financial_indicators", "get_data_quality_summary");
            case "related_party" -> List.of("get_customer_basic_info", "get_equity_penetration", "get_related_party_list",
                    "get_transaction_flows", "get_data_source_status");
            default -> DataProvider.configured(Map.of()).tools(key);
        };
    }

    /** 当前单轮分析的业务范围；不是已经逐项执行完成的步骤。 */
    static List<String> focus(String key) {
        return switch (key) {
            case "industry" -> List.of("行业周期与景气变化", "产业链供需、竞争格局与企业位置", "行业风险及情景变化对授信的影响");
            case "risk_evidence" -> List.of("从目标风险反向定位证据与数据缺口", "偿债压力、集中度及财务异常线索", "风险链条的支持证据与反证");
            case "verification" -> List.of("图像、文档和交易记录的材料覆盖", "经营、财务及身份信息的交叉一致性", "异常信号与待核实事项；无原始图片时不作视觉核验");
            case "due_diligence" -> List.of("企业经营、治理及资信材料", "结合上游行业报告核查业务真实性", "尽调风险、证据缺口及授信关注事项");
            case "equity" -> List.of("股东层级及持股关系", "实际控制人、最终受益人与关联方", "股权控制、担保及资金占用线索");
            case "financial" -> List.of("盈利质量与资产负债结构", "偿债指标、现金流与杜邦因素", "报表勾稽、财务预警及不可计算指标");
            case "related_party" -> List.of("股权、管理层、家族等关联方识别", "关联交易流水及合同、票据、物流证据", "资金占用、担保风险和一票否决线索");
            case "enterprise_warning" -> List.of("五类风险事件及来源覆盖", "重警、中警、触警与待核实项", "关联风险传导、趋势与处置建议");
            case "risk_extraction" -> List.of("从用户材料和上游财报识别原文风险证据", "企业标签与风险要素结构化整理", "风险覆盖完整性、资料缺口及关注事项");
            default -> List.of();
        };
    }

    static String analysisLabel(String key) {
        return switch (key) {
            case "industry" -> "研判行业周期、产业链与竞争风险";
            case "risk_evidence" -> "反向核查风险证据、异常线索与反证";
            case "verification" -> "交叉核验材料一致性与欺诈异常信号";
            case "due_diligence" -> "调查经营真实性、治理与主体资信";
            case "equity" -> "穿透股权层级、控制关系与最终受益人";
            case "financial" -> "分析盈利、偿债能力与现金流质量";
            case "related_party" -> "排查关联关系、异常交易与资金占用";
            case "enterprise_warning" -> "综合七接口材料识别企业风险、预警等级及传导趋势";
            case "risk_extraction" -> "提取原文风险证据并整理结构化风险要素";
            default -> "执行技能分析";
        };
    }

    static String toolLabel(String key, String tool) {
        if (!tool.equals("query_skill_data")) return LABELS.getOrDefault(tool, "执行业务工具");
        return switch (key) {
            case "industry" -> "查询行业统计、市场观察与行业基准材料";
            case "risk_evidence" -> "查询目标风险、财务记录与证据限制";
            case "verification" -> "查询图像、文档及交易核验材料";
            case "due_diligence" -> "查询客户档案、财报及走访与征信材料覆盖";
            case "equity" -> "查询股权图谱、关联方及征信材料覆盖";
            case "risk_extraction" -> "查询客户资料、风险源文档与材料限制";
            default -> LABELS.get(tool);
        };
    }

    static String dataLabel(String key) {
        return "准备" + node(key).label() + "的接口与工具";
    }

    static Map<String, Object> workflows() {
        var result = map();
        for (var n : NODES) {
            var steps = new ArrayList<>();
            if (!n.upstream().isEmpty()) steps.add(List.of("dependencies", "等待必需上游报告"));
            steps.add(List.of("data", dataLabel(n.key())));
            if (!onDemand(n.key())) for (var tool : tools(n.key())) steps.add(List.of("tool:" + tool, toolLabel(n.key(), tool)));
            for (var step : steps(n)) steps.add(List.of(step.id(), step.label()));
            steps.add(List.of("report", "整理" + n.label() + "报告正文"));
            steps.add(List.of("validation", "校验" + n.label() + "报告交付规范"));
            result.put(n.key(), steps);
        }
        return result;
    }
}
