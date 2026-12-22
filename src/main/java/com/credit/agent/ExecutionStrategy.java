package com.credit.agent;

import com.credit.data.DataProvider;
import com.credit.report.Reports;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.util.*;

/** Only registered profiles can supply executable behaviour. No reflective configuration. */
public record ExecutionStrategy(Profile profile, List<String> validation, boolean riskReview, boolean direct) {
    public enum Profile {
        STANDARD, FINANCIAL, RELATED, WARNING
    }
    private static final Map<String,Profile> REGISTRY = Map.of(
            "standard",Profile.STANDARD, "financial",Profile.FINANCIAL,
            "related",Profile.RELATED, "warning",Profile.WARNING);

    public static ExecutionStrategy defaults() {
        return new ExecutionStrategy(Profile.STANDARD,List.of("base","standard"),false,false);
    }

    public static ExecutionStrategy parse(Map<String,Object> item,String key,String execution) {
        if (!item.containsKey("strategy") && execution.equals("on_demand")) return defaults();
        var config=obj(item.get("strategy"));
        var profile=REGISTRY.get(str(config.get("profile")));
        String mode=str(config.getOrDefault("analysis_mode","phased_report"));
        boolean direct=mode.equals("direct_report");
        if (!Set.of("direct_report","phased_report").contains(mode) ||
                direct && (key.equals("due_diligence") || Boolean.TRUE.equals(config.get("risk_review"))))
            throw new IllegalArgumentException("workflow.json analysis_mode 无效："+key);
        var groups=arr(config.get("validation"));
        if (profile==null || groups.isEmpty() || groups.stream().anyMatch(x->!(x instanceof String name) || name.isBlank())
                || new HashSet<>(groups).size()!=groups.size()
                || !Set.of("profile","validation","risk_review","analysis_mode").containsAll(config.keySet())
                || !(config.getOrDefault("risk_review",false) instanceof Boolean)
                || execution.equals("prefetch")!=(profile==Profile.FINANCIAL || profile==Profile.RELATED))
            throw new IllegalArgumentException("workflow.json 策略无效或取数模式不匹配："+key);
        return new ExecutionStrategy(profile,groups.stream().map(Object::toString).toList(),Boolean.TRUE.equals(config.get("risk_review")),direct);
    }

    /** 专用策略支持的操作边界。实际启用子集及执行次序由 provider 决定。 */
    public boolean supportsPrefetch(String tool) {
        return switch (profile) {
            case FINANCIAL -> Set.of("query_financial_data","calculate_financial_indicators","get_data_quality_summary").contains(tool);
            case RELATED -> Set.of("get_customer_basic_info","get_equity_penetration","get_related_party_list",
                    "get_transaction_flows","get_data_source_status").contains(tool);
            default -> false;
        };
    }

    public boolean financial(){return profile==Profile.FINANCIAL;}
    public boolean related(){return profile==Profile.RELATED;}
    public boolean warning(){return profile==Profile.WARNING;}
    public String normalize(String raw,Toolbox box) {
        String text=DirectReport.present(raw);
        if (financial()) return FinancialTables.fill(box,Reports.cleanExplanations(Reports.normalizeFinancial(text)));
        if (warning()) return Reports.normalizeEnterpriseWarning(text);
        String draft=Reports.normalize(Reports.accountingText(text));
        return riskReview && box.hasFinancialData()?FinancialTables.reconcileCashFlow(box,draft):draft;
    }

    public String prompt(Node node,Request request,DataProvider provider) {
        if (direct) return DirectReport.task(node,request,provider);
        if (financial()) return "请依据已完成的财报分析步骤结果，对企业\"" + request.name() + "\"（company_id=" + request.companyId()
                    + "）开展财报分析。\n报告期：" + request.period()
                    + "；分析场景：" + request.scenario()
                    + "；操作人：" + request.operator()
                    + "。\n各步骤已完成取数、计算与分析，本阶段不要重复调用工具或重新执行步骤，只按模板整合成文并生成完整 Markdown 财报分析报告。\n"
                    + "最终回答严格填写 financial-report-template.md 全部章节和表格。"
                    + "面向客户经理，不展示公式或技术来源；数据缺口只在对应模板位置简述。\n";
        if (related()) return "请依据已完成的关联交易排查步骤结果，对企业\"" + request.name() + "\"（company_id=" + request.companyId()
                    + "）开展关联交易识别与关联风险排查。\n排查场景：" + request.scenario()
                    + "；操作人：" + request.operator()
                    + "。\n各步骤已完成取数与分析，本阶段不要重复调用工具或重新执行步骤，只按模板整合成文并生成完整 Markdown 关联风险报告。\n"
                    + "最终回答严格按照 related-party-report-template.md 模板生成完整 Markdown 报告。\n"
                    + "数据来源以本次步骤结果为准；只在步骤未覆盖且材料确实不存在时说明未执行或资料不足。\n";
        return "请依据已完成的调查步骤结果，对" + request.name() + "开展" + node.label() + "。企业ID：" + request.companyId()     // 构建报告撰写提示
                + "；报告期：" + request.period()
                + "；场景：" + request.scenario()
                + "；操作人：" + request.operator()
                + "。\n各步骤（含最后的结论汇总步骤）已完成取数、计算与分析，本阶段不要重复调用工具、不要重新执行步骤或输出步骤JSON，只按模板整合成文并生成完整 Markdown 分析报告。\n"
                + "最终回答是面向客户的报告正文，不要输出内部推理过程、字段代码或工具调用记录。\n"
                + "使用 Markdown 格式，不使用代码围栏。\n"
                + provider.provenanceRule() + "\n";

    }

    public String template(Node node, Request request, Toolbox toolbox) {
        String prompt="";
        switch (profile) {
            case FINANCIAL -> {
                var years = DataProvider.periods(toolbox.rows).stream().filter(p -> p.compareTo(request.period()) <= 0).toList();
                prompt += "\n【现在开始最终交付，不返回步骤JSON】仅填写以下骨架，保留行列与标题。\n"
                        + "表内程序已填的年度数字和单位原样保留。重点解释变动原因、偿债影响和证据边界。\n"
                        + FinancialTables.template(toolbox,years.isEmpty() ? List.of(request.period()) : years);
            }
            case RELATED -> {
                prompt += "\n【现在开始最终交付，不返回步骤JSON】严格填写以下客户报告模板，不附内部审计。\n" + Reports.relatedTemplate();
            }
            case WARNING -> {
                prompt += "\n【最终交付：严格采用references/templates.md模板1详细版】保留原模板的全部章节、五类风险及字段结构；"
                        + "不得改用精简版或自拟章节。模板示例事件、数值及来源只是占位，必须替换为本次实际材料；"
                        + "缺失字段写未获取/待核实，不能照抄示例事件或声称访问未接入平台。保留模拟与覆盖限制。\n"
                        + Skills.enterpriseWarningTemplate();
            }
            case STANDARD -> {
                for (String path : Support.resourceFiles("skills/" + node.skill() + "/assets").stream().sorted().toList()) {
                    if (path.endsWith(".md") && path.contains("template") && !path.contains("disclaimer"))
                        prompt += "\n【最终交付模板；仅输出客户正文】\n" + Skills.delivery(Support.resource(path));
                }
            }
        }
        return prompt;
    }
}
