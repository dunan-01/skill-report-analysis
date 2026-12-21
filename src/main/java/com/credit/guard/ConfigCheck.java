package com.credit.guard;
import com.credit.support.Support;
import com.credit.data.BusinessDataClient;
import com.credit.agent.Skills;
import com.credit.pipeline.Workflow;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.credit.support.Support.arr;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.resource;
import static com.credit.support.Support.str;

/**
 * 配置一致性门禁：workflow（技能/工具）与 data-provider（接口/工具绑定）、skill-context、
 * validator-specs、contracts 等规则之间容易各改一处而互不知情，启动即校验，错误直接暴露。
 */
public final class ConfigCheck {

    private ConfigCheck() {}

    public static void validate(Map<String, String> env) {
        validate(Workflow.parseConfig(Workflow.readConfig()), provider(env));
    }

    public static void validate(Workflow.Config workflow, Map<String, Object> provider) {
        checkJsonSchemas();
        checkWorkflowAgainstProvider(workflow.nodes(), workflow.toolLabels(), provider);
        checkSkillContext(obj(parse(resource("skill-context.json"))), workflow.nodes(), provider);
        checkValidatorSpecs(obj(parse(resource("validator-specs.json"))), workflow.nodes());
        ReportRules.check(workflow.nodes());
        com.credit.agent.StepPolicy.check(workflow.nodes());
        com.credit.report.RiskLibrary.check(workflow.nodes());
        checkContracts(obj(parse(resource("rules/contracts.json"))));
        checkQuality(obj(parse(resource("quality.json"))));
        checkBusinessMapping(obj(parse(resource("business-mapping.json"))));
        checkIndicatorSpecs(arr(parse(resource("indicator-specs.json"))));
        checkFieldCatalog(obj(parse(resource("financial-field-catalog.json"))));
        checkDealerFields(obj(parse(resource("templates/dealer-fields.json"))));
    }

    /** 与 BusinessDataClient.configured 读取同一来源，避免校验的是 A 配置、运行的是 B 配置。 */
    public static Map<String, Object> provider(Map<String, String> env) {
        String file = env.getOrDefault("DATA_PROVIDER_CONFIG", "").strip();
        String text;
        if (file.isEmpty()) {
            text = resource("data-provider.internal.json");
        } else {
            try {
                text = Files.readString(Path.of(file));
            } catch (IOException e) {
                throw new IllegalArgumentException("无法读取业务数据接口配置文件：" + file, e);
            }
        }
        return obj(parse(text));
    }

    /** 所有分散 JSON 配置在启动期先过 Schema，再做跨文件语义一致性校验。 */
    private static void checkJsonSchemas() {
        Map<String, String> schemas = Map.of(
                "business-mapping.json", "schemas/business-mapping.schema.json",
                "rules/contracts.json", "schemas/contracts.schema.json",
                "quality.json", "schemas/quality.schema.json",
                "skill-context.json", "schemas/skill-context.schema.json",
                "validator-specs.json", "schemas/validator-specs.schema.json",
                "rules/evidence-guard.json", "schemas/evidence-guard.schema.json"
        );
        for (var entry : schemas.entrySet()) {
            var errors = JsonSchemaValidator.validate(
                    parse(resource(entry.getKey())), parse(resource(entry.getValue())));
            if (!errors.isEmpty())
                fail("JSON Schema 校验失败：" + entry.getKey() + " -> " + String.join("；", errors));
        }
    }

    private static void fail(String message) {
        throw new IllegalArgumentException("配置一致性校验失败：" + message);
    }

    private static List<String> allowed(Support.Node node, Map<String, Object> provider) {
        var p = obj(obj(provider.get("providers")).get(node.key()));
        return toolList(p,"allowed_tools",node.key());
    }

    private static List<String> toolList(Map<String,Object> p,String name,String key) {
        var values=arr(p.get(name));
        if (!(p.get(name) instanceof List<?>) || values.stream().anyMatch(v->!(v instanceof String t) || t.isBlank())
                || new LinkedHashSet<>(values).size()!=values.size())
            fail("技能 "+key+" 的 "+name+" 须为不重复的工具名数组");
        return values.stream().map(Support::str).toList();
    }

    /** workflow 的每个技能必须在 data-provider 中有 provider；工具必须有定义、有接口、且在本技能的接口组内。 */
    public static void checkWorkflowAgainstProvider(List<Support.Node> nodes, Map<String, String> labels,
                                             Map<String, Object> provider) {
        var providers = obj(provider.get("providers"));
        var tools = obj(provider.get("tools"));
        var endpoints = obj(provider.get("endpoints"));
        for (Support.Node node : nodes) {
            if (!providers.containsKey(node.key())) fail("数据接口配置缺少技能 provider：" + node.key());
            var p = obj(providers.get(node.key()));
            var calls = new LinkedHashSet<String>();
            for (Object raw : arr(p.get("calls"))) {
                var call = obj(raw);
                if (!Boolean.FALSE.equals(call.get("enabled"))) calls.add(str(call.get("endpoint")));
            }
            var allowed = allowed(node,provider);
            if (p.containsKey("execution") && !node.execution().equals(p.get("execution")))
                fail("技能 "+node.key()+" 的 execution 与 workflow 不一致");
            if (!node.onDemand() && (allowed.isEmpty() || p.containsKey("required_tools")))
                fail("预加载技能 "+node.key()+" 须配置非空 allowed_tools，全部按顺序执行，无需 required_tools");
            if (node.onDemand() && p.containsKey("required_tools")) {
                var required = toolList(p,"required_tools",node.key());
                for (String tool : required) {
                    if (!allowed.contains(tool)) fail("技能 " + node.key() + " 的 required_tools 不在 allowed_tools 内：" + tool);
                }
            }
            for (String tool : allowed) {
                if (!node.onDemand() && !node.strategy().supportsPrefetch(tool))
                    fail("预加载策略不支持工具："+node.key()+"/"+tool);
                if (!node.onDemand() && labels.getOrDefault(tool, "").isBlank()) {
                    fail("工具缺少中文标签：" + tool + "（技能 " + node.key() + "）");
                }
                if (!tools.containsKey(tool)) {
                    if (node.onDemand()) fail("缺少接口工具定义："+tool);
                    continue; // 预加载内置计算与材料读取不单独调用接口
                }
                String endpoint = str(obj(tools.get(tool)).get("endpoint"));
                if (!endpoints.containsKey(endpoint)) fail("工具 " + tool + " 指向不存在的接口：" + endpoint);
                if (!calls.contains(endpoint)) {
                    fail("技能 " + node.key() + " 的接口组未包含工具 " + tool + " 所需接口：" + endpoint);
                }
            }
        }
    }

    /** skill-context 的技能、步骤标题、取数范围必须与当前技能及工具授权一致。 */
    public static void checkSkillContext(Map<String, Object> config, List<Support.Node> nodes, Map<String, Object> provider) {
        int defaults = limit(config, "default_budget_chars", 28000, 4000, 150000);
        limit(config, "history_budget_chars", 6000, 500, 50000);
        var groups = obj(config.get("step_groups"));
        for (String name : groups.keySet()) {
            var node = nodes.stream().filter(n -> n.key().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("合并检查引用未启用节点："+name));
            Skills.groups(node,groups);
        }
        var fieldGroups = obj(config.get("field_groups"));
        var deterministic = obj(config.get("deterministic_steps"));
        for (String name : deterministic.keySet()) {
            var node = nodes.stream().filter(n -> n.key().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("确定性步骤引用未启用节点：" + name));
            var stepIds = Skills.steps(node).stream().map(Skills.Step::id).toList();
            var configured = arr(deterministic.get(name)).stream().map(v -> "skill_step:" + v).toList();
            if (new LinkedHashSet<>(configured).size() != configured.size())
                fail("确定性步骤重复：" + name);
            for (var id : configured)
                if (!stepIds.contains(id)) fail("确定性步骤不存在：" + name + "/" + id);
        }
        var skills = obj(config.get("skills"));
        for (var entry : skills.entrySet()) {
            String skill = entry.getKey();
            var node = nodes.stream().filter(n -> n.skill().equals(skill)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("配置一致性校验失败：skill-context.json 引用了未启用的技能：" + skill));
            var allowed = allowed(node, provider);
            var steps = Skills.steps(node);
            obj(entry.getValue()).forEach((title, raw) -> {
                var rule = obj(raw);
                var step = steps.stream().filter(s -> s.label().endsWith("：" + title)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("配置一致性校验失败：skill-context.json 未找到步骤：" + skill + "/" + title));
                for (Object tool : arr(rule.get("tools"))) {
                    // 外部配置可只启用部分专用工具。优先级不授予新权限，执行时只读取已准备的结果。
                    if (!node.onDemand() && !node.strategy().supportsPrefetch(str(tool)))
                        fail("预加载策略不支持上下文工具："+tool);
                    if (node.onDemand() && !allowed.isEmpty() && !allowed.contains(str(tool))) {
                        fail("skill-context 步骤 " + skill + "/" + title + " 引用了未授权工具：" + str(tool));
                    }
                }
                limit(rule, "years", 3, 1, 10);
                limit(rule, "budget_chars", defaults, 4000, 150000);
                for (Object ref:arr(rule.get("references"))) Skills.reference(skill,str(ref));
                for (Object group:arr(rule.get("field_groups"))) {
                    var spec = obj(fieldGroups.get(group));
                    if (arr(spec.get("fields")).isEmpty()) fail("未定义字段组 "+group);
                    if (!node.onDemand() || !arr(rule.get("tools")).contains(spec.get("tool")))
                        fail("字段组 "+group+" 需要对应的按需工具 "+spec.get("tool"));
                }
                if (rule.containsKey("detail") && !(rule.get("detail") instanceof Boolean)) {
                    fail("skill-context.json 步骤 " + skill + "/" + title + " 的 detail 须为布尔值");
                }
            });
        }
    }

    private static int limit(Map<String, Object> data, String key, int fallback, int min, int max) {
        Object value = data.getOrDefault(key, fallback);
        int n;
        try {
            n = Integer.parseInt(str(value));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("配置一致性校验失败：数值配置无效 " + key + "=" + value);
        }
        if (n < min || n > max) fail("数值配置越界 " + key + "=" + n);
        return n;
    }

    /** validator-specs 的 key 必须是当前启用的技能，避免停用技能后仍悄悄校验旧报告。 */
    public static void checkValidatorSpecs(Map<String, Object> specs, List<Support.Node> nodes) {
        var keys = new LinkedHashSet<String>();
        nodes.forEach(n -> keys.add(n.key()));
        for (var entry : specs.entrySet()) {
            String type = entry.getKey();
            if (!keys.contains(type)) fail("validator-specs.json 包含未启用的技能：" + type);
            var spec = obj(entry.getValue());
            if (spec.isEmpty()) fail("validator-specs.json 技能规则为空：" + type);
            for (var field : spec.entrySet()) {
                if (!(field.getValue() instanceof List<?> list) || list.isEmpty()) {
                    fail("validator-specs.json " + type + "/" + field.getKey() + " 须为非空数组");
                }
            }
        }
    }

    /** contracts 的字面量与正则在报告中直接参与渲染，缺失或写错应在启动时暴露。 */
    public static void checkContracts(Map<String, Object> contracts) {
        for (String key : List.of("CLIENT_REPORT_RULES", "PRESENTATION_RULES", "CHATTER", "TAG", "STEP_EXECUTION_RULES")) {
            if (!(contracts.get(key) instanceof String text) || text.isBlank()) {
                fail("contracts.json 缺少文本规则：" + key);
            }
        }
        if (!(contracts.get("PERCENT_INDICATORS") instanceof List<?> percents) || percents.isEmpty()) {
            fail("contracts.json 的 PERCENT_INDICATORS 须为非空数组");
        }
        for (String key : List.of("METRICS", "RAW_FIELDS")) {
            if (!(contracts.get(key) instanceof Map<?, ?> group) || group.isEmpty()) {
                fail("contracts.json 的 " + key + " 须为非空对象");
            }
        }
        for (String key : List.of("CHATTER", "TAG")) {
            try {
                Pattern.compile(key.equals("TAG") ? "(?s)" + str(contracts.get(key)) : str(contracts.get(key)));
            } catch (RuntimeException invalid) {
                fail("contracts.json 的 " + key + " 不是有效正则");
            }
        }
    }

    public static void checkQuality(Map<String, Object> quality) {
        var limitations = arr(quality.get("limitations"));
        if (limitations.isEmpty() || limitations.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank())) {
            fail("quality.json 的 limitations 须为非空字符串数组");
        }
    }

    public static void checkBusinessMapping(Map<String, Object> mapping) {
        for (String key : List.of("basic", "lists")) {
            var group = obj(mapping.get(key));
            if (group.isEmpty()) fail("business-mapping.json 的 " + key + " 不能为空");
        }
    }

    public static void checkIndicatorSpecs(List<Object> specs) {
        if (specs.isEmpty()) fail("indicator-specs.json 不能为空");
        var names = new LinkedHashSet<String>();
        for (Object raw : specs) {
            var spec = obj(raw);
            for (String key : List.of("name", "formula", "unit")) {
                if (!(spec.get(key) instanceof String text) || text.isBlank()) fail("indicator-specs.json 缺少 " + key);
            }
            if (arr(spec.get("codes")).isEmpty()) fail("indicator-specs.json 指标缺少 codes：" + spec.get("name"));
            if (!names.add(str(spec.get("name")))) fail("indicator-specs.json 指标名称重复：" + spec.get("name"));
        }
    }

    /** EvidenceGuard 的中文别名依赖固定科目代码，目录改动时必须同步。 */
    public static void checkFieldCatalog(Map<String, Object> catalog) {
        if (catalog.isEmpty()) fail("financial-field-catalog.json 不能为空");
        for (var entry : catalog.entrySet()) {
            var spec = obj(entry.getValue());
            if (!(spec.get("field_name") instanceof String name) || name.isBlank()) {
                fail("financial-field-catalog.json 缺少 field_name：" + entry.getKey());
            }
        }
        for (var alias : Map.of("营收", "SY02", "归母净利润", "SY31", "经营现金流净额", "XJ25").entrySet()) {
            if (!catalog.containsKey(alias.getValue())) {
                fail("financial-field-catalog.json 缺少证据别名 " + alias.getKey() + " 对应的科目 " + alias.getValue());
            }
        }
    }

    public static void checkDealerFields(Map<String, Object> fields) {
        if (fields.isEmpty()) fail("dealer-fields.json 不能为空");
        for (var entry : fields.entrySet()) {
            var row = arr(entry.getValue());
            if (row.size() < 3 || !(row.get(0) instanceof String name) || name.isBlank()
                    || !(row.get(2) instanceof Boolean)) {
                fail("dealer-fields.json 字段格式无效：" + entry.getKey());
            }
        }
    }
}
