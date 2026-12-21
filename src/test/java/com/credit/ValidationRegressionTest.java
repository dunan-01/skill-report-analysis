package com.credit;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.data.BusinessFacts;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.credit.support.Support.*;

/**
 * 固化 2026-12 真实调查中记录的 17 条 validation.json 失败样例（fixture: src/test/resources/validation-regressions.json）。
 * 每条样例对应一个必须继续被拒绝的输入；若以后修改规则导致校验被悄悄放宽，本测试会失败。
 */
public final class ValidationRegressionTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    static Support.Request request() {
        return new Support.Request("DEMO001", "模拟测试企业", "2025", "贷前尽调", "tester", "agentscope", map());
    }

    static Toolbox box(String nodeKey) {
        return new Toolbox(node(nodeKey), request(), DataProvider.configured(Map.of()));
    }

    /** 构造只含指定接口字段的业务数据快照，字段状态由 BusinessFacts 统一判定。 */
    static Toolbox businessBox(String nodeKey, String tool, String endpoint, String group, Map<String, Object> fields) {
        var box = box(nodeKey);
        box.preparedData.put(tool, map(
                "materials", map(group, fields),
                "source_metadata", map(endpoint, map("status", "available"))));
        return box;
    }

    static void expectRejected(String expected, Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException rejected) {
            check(expected.equals(rejected.getMessage()),
                    "expected [" + expected + "] but was [" + rejected.getMessage() + "]");
            return;
        }
        throw new AssertionError("expected rejection: " + expected);
    }

    static Runnable mismatch(String nodeKey, String tool, String endpoint, String group, String field, String actual, String claim) {
        var box = businessBox(nodeKey, tool, endpoint, group, map(field, actual));
        return () -> SkillExecution.checkFacts(map("business_facts", List.of(
                map("tool", tool, "field", field, "value", claim))), box);
    }

    static Runnable missingOrEmpty(String nodeKey, String tool, String endpoint, String group, String field, Object actual, String state) {
        var fields = map();
        if (!"missing".equals(state)) fields.put(field, actual);
        var box = businessBox(nodeKey, tool, endpoint, group, fields);
        return () -> SkillExecution.checkFacts(map("evidence_refs", List.of(tool + "/" + field)), box);
    }

    static Runnable scenario(Sample sample) {
        String id = sample.agent + "/" + sample.step;
        return switch (id) {
            case "due_diligence/skill_step_2" -> () -> SkillExecution.parse(
                    "{\"status\":\"done\",\"summary\":\"步骤结果\"}", null);
            case "due_diligence/skill_step_3", "equity/skill_step_1", "equity/skill_step_2",
                 "equity/skill_step_7", "risk_extraction/skill_step_6" ->
                    mismatch(sample.agent, "query_business_info", "element_business", "business_registration",
                            "all_sh_names", "甲股东", "乙股东");
            case "due_diligence/skill_step_4" ->
                    mismatch(sample.agent, "query_equity_graph", "element_graph", "graph_metrics",
                            "rel_ent_names", "甲关联方", "乙关联方");
            case "due_diligence/skill_step_9" ->
                    missingOrEmpty(sample.agent, "query_business_info", "element_business", "business_registration",
                            "ZCFZ01", null, "missing");
            case "enterprise_warning/skill_step_3" ->
                    missingOrEmpty(sample.agent, "query_internal_related_flags", "internal_related_legal",
                            "internal_related_legal_metrics", "enterprise_in_internal_related_list", null, "missing");
            case "enterprise_warning/skill_step_5" ->
                    mismatch(sample.agent, "query_equity_graph", "element_graph", "graph_metrics",
                            "shareHoldLt20List", "0", "1");
            case "equity/skill_step_4" ->
                    missingOrEmpty(sample.agent, "query_equity_graph", "element_graph", "graph_metrics",
                            "weighted_shareholders", null, "missing");
            case "equity/skill_step_6" ->
                    missingOrEmpty(sample.agent, "query_business_info", "element_business", "business_registration",
                            "inv_org_names", List.of(), "empty");
            case "equity/skill_step_8" ->
                    missingOrEmpty(sample.agent, "query_business_info", "element_business", "business_registration",
                            "ctrl_sh_ent_name", null, "null");
            case "equity/skill_step_9" ->
                    missingOrEmpty(sample.agent, "query_equity_graph", "element_graph", "graph_metrics",
                            "nodes", null, "missing");
            case "financial/skill_step_0" -> () -> SkillExecution.parse(
                    "{\"status\":\"completed\",\"summary\":\"财务数据确认\",\"business_facts\":"
                            + "[{\"tool\":\"query_financial_data\",\"field\":\"SY02\",\"value\":\"120000\"}]}", null);
            case "verification/skill_step_0" ->
                    missingOrEmpty(sample.agent, "query_business_info", "element_business", "business_registration",
                            "customer_info", null, "missing");
            case "industry/skill_step_8" -> () -> {
                var box = box("industry");
                box.preparedData.put("query_financial_data", map("materials", map("financial_records", List.of(
                        map("report_period", "2022", "report_type", "4", "field_code", "SY02",
                                "amount", 100000, "report_scope", "1", "currency", "CNY")))));
                SkillExecution.checkFacts(map("financial_facts", List.of(
                        map("year", "2022", "code", "DSCR", "amount", 1.5))), box);
            };
            default -> throw new AssertionError("fixture 中的失败样例未纳入回归用例：" + id);
        };
    }

    record Sample(String run, String agent, String step, String error) {}

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        var fixture = obj(parse(Files.readString(Path.of("src", "test", "resources", "validation-regressions.json"))));
        var samples = arr(fixture.get("samples"));
        check(samples.size() == 17, "17 recorded validation failure samples preserved");
        for (Object item : samples) {
            var raw = obj(item);
            var sample = new Sample(str(raw.get("run")), str(raw.get("agent")), str(raw.get("step")), str(raw.get("error")));
            expectRejected(sample.error(), scenario(sample));
        }
        System.out.println("PASS " + checks + " validation failure regression assertions");
    }
}
