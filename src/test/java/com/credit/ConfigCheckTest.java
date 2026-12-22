package com.credit;
import com.credit.support.Support;
import com.credit.guard.ConfigCheck;
import com.credit.guard.JsonSchemaValidator;

import java.util.List;
import java.util.Map;

import static com.credit.support.Support.*;

/** 配置一致性门禁回归：valid 配置必须通过，跨文件漂移必须启动即失败。 */
public final class ConfigCheckTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    static void expect(String expected, Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException invalid) {
            check(invalid.getMessage() != null && invalid.getMessage().contains(expected),
                    "expected [" + expected + "] but was [" + invalid.getMessage() + "]");
            return;
        }
        throw new AssertionError("expected config rejection: " + expected);
    }

    public static void main(String[] args) {
        ConfigCheck.validate(Map.of());

        // 每个散落配置都应有对应 Schema，且当前内容必须通过。
        var schemas = Map.of(
                "business-mapping.json", "schemas/business-mapping.schema.json",
                "rules/contracts.json", "schemas/contracts.schema.json",
                "quality.json", "schemas/quality.schema.json",
                "skill-context.json", "schemas/skill-context.schema.json",
                "validator-specs.json", "schemas/validator-specs.schema.json",
                "rules/evidence-guard.json", "schemas/evidence-guard.schema.json");
        for (var entry : schemas.entrySet())
            check(JsonSchemaValidator.validate(parse(resource(entry.getKey())),
                    parse(resource(entry.getValue()))).isEmpty(), "schema accepts " + entry.getKey());
        check(!JsonSchemaValidator.validate(map("limitations", List.of()),
                parse(resource("schemas/quality.schema.json"))).isEmpty(), "schema rejects empty limitations");
        var evidenceRules = obj(parse(resource("rules/evidence-guard.json")));
        check(Integer.valueOf(1).equals(evidenceRules.get("version")), "evidence rules carry version");
        check("SY02".equals(obj(evidenceRules.get("aliases")).get("营收")), "evidence aliases externalized");

        var provider = ConfigCheck.provider(Map.of());
        var industry = Support.node("industry");
        var ghost = new Support.Node("ghost", "ghost-skill", "幽灵技能", "get_ghost_data", List.of(),
                "on_demand", "幽灵", List.of(), "");
        expect("缺少技能 provider", () -> ConfigCheck.checkWorkflowAgainstProvider(List.of(ghost), Map.of(), provider));

        var brokenProvider = map(
                "endpoints", map("financial_info", map()),
                "tools", map("query_financial_data", map("endpoint", "financial_info")),
                "providers", map("industry", map(
                        "calls", List.of(map("endpoint", "financial_info", "enabled", true)),
                        "allowed_tools", List.of("query_financial_data"),
                        "required_tools", List.of("query_unknown_tool"))));
        expect("不在 allowed_tools", () -> ConfigCheck.checkWorkflowAgainstProvider(List.of(industry), Map.of(), brokenProvider));

        expect("未启用的技能", () -> ConfigCheck.checkSkillContext(
                map("skills", map("ghost-skill", map())), Support.NODES, provider));
        expect("未授权工具", () -> ConfigCheck.checkSkillContext(
                map("default_budget_chars", 28000, "skills", map("credit-due-diligence",
                        map("企业基本情况分析", map("tools", List.of("query_unknown_tool"))))),
                Support.NODES, provider));
        for (var groups : List.of(List.of(List.of(0,2)),List.of(List.of(0,1),List.of(1,2))))
            expect("step_groups 已移除", () -> ConfigCheck.checkSkillContext(
                    map("step_groups",map("industry",groups)),Support.NODES,provider));
        expect("未找到步骤", () -> ConfigCheck.checkSkillContext(
                map("skills", map("credit-due-diligence", map("不存在的步骤", map()))), Support.NODES, provider));

        expect("未启用的技能", () -> ConfigCheck.checkValidatorSpecs(
                map("ghost", map("REQUIRED_SECTIONS", List.of("章节"))), Support.NODES));
        expect("缺少文本规则", () -> ConfigCheck.checkContracts(map()));
        expect("不是有效正则", () -> ConfigCheck.checkContracts(map(
                "CLIENT_REPORT_RULES", "规则", "PRESENTATION_RULES", "规则", "CHATTER", "(", "TAG", "<[^>]+>",
                "STEP_EXECUTION_RULES", "规则", "PERCENT_INDICATORS", List.of("毛利率"),
                "METRICS", map("毛利率", "1"), "RAW_FIELDS", map("SY02", "营业收入"))));
        expect("limitations", () -> ConfigCheck.checkQuality(map("limitations", List.of())));
        expect("不能为空", () -> ConfigCheck.checkIndicatorSpecs(List.of()));
        expect("缺少证据别名", () -> ConfigCheck.checkFieldCatalog(map("SY02", map("field_name", "营业收入"))));
        expect("字段格式无效", () -> ConfigCheck.checkDealerFields(map("ent_name", List.of("企业名称"))));

        System.out.println("PASS " + checks + " cross-config consistency assertions");
    }
}
