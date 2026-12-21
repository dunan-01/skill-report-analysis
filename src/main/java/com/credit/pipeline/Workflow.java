package com.credit.pipeline;
import com.credit.support.Support;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技能工作流配置加载器。config/workflow.json 是技能节点、执行方式与展示文案的唯一来源。
 * 启动时校验字段、重复 key、未知上游、停用依赖与依赖环；配置有误立即失败，不进入半可用状态。
 */
public final class Workflow {

    private Workflow() {}

    /** 解析结果：启用的节点 + 全局工具中文标签。 */
    public record Config(List<Support.Node> nodes, Map<String, String> toolLabels) {}

    private static volatile Map<String, String> toolLabels = Map.of();

    public static List<Support.Node> load() {
        var config = parseConfig(readConfig());
        toolLabels = config.toolLabels();
        return config.nodes();
    }

    public static Map<String, String> toolLabels() {
        Map<String, String> current = toolLabels;
        if (current.isEmpty()) {
            current = parseConfig(readConfig()).toolLabels();
            toolLabels = current;
        }
        return current;
    }

    /** 配置来源优先级：显式系统属性 > 开发模式源码目录 > classpath 打包资源。 */
    public static String readConfig() {
        String override = System.getProperty("credit.workflow", "").strip();
        if (!override.isEmpty()) return readFile(Path.of(override));
        Path dir = Support.resourcesDir();
        if (dir != null) {
            for (Path candidate : List.of(Path.of("config", "workflow.json"), dir.resolve("workflow.json"))) {
                if (Files.isRegularFile(candidate)) return readFile(candidate);
            }
        }
        return Support.resource("workflow.json");
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取工作流配置：" + path, e);
        }
    }

    public static List<Support.Node> parse(String text) {
        return parseConfig(text).nodes();
    }

    public static Config parseConfig(String text) {
        Object root;
        try {
            root = Support.parse(text);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("workflow.json 不是有效 JSON：" + invalid.getMessage(), invalid);
        }
        if (!(root instanceof Map<?, ?> rootMap)) throw new IllegalArgumentException("workflow.json 顶层须为对象");
        var map = Support.obj(rootMap);
        var labels = labels(map.get("tool_labels"));
        var rawNodes = Support.arr(map.get("nodes"));
        if (rawNodes.isEmpty()) throw new IllegalArgumentException("workflow.json 缺少 nodes 配置");

        var all = new LinkedHashMap<String, Support.Node>();
        var enabled = new LinkedHashSet<String>();
        for (int i = 0; i < rawNodes.size(); i++) {
            if (!(rawNodes.get(i) instanceof Map<?, ?> raw)) {
                throw new IllegalArgumentException("workflow.json 第 " + (i + 1) + " 个节点须为对象");
            }
            var item = Support.obj(raw);
            String key = required(item, "key", i);
            if (!key.matches("[a-z][a-z0-9_]*")) {
                throw new IllegalArgumentException("workflow.json 节点 key 格式无效：" + key + "（须为小写字母、数字、下划线）");
            }
            if (all.containsKey(key)) throw new IllegalArgumentException("workflow.json 节点 key 重复：" + key);
            String skill = required(item, "skill", i);
            String label = required(item, "label", i);
            String requiredTool = required(item, "required_tool", i);
            if (!requiredTool.matches("[a-zA-Z][a-zA-Z0-9_]*")) {
                throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 required_tool 格式无效：" + requiredTool);
            }
            var upstream = stringList(item.get("upstream"), key, "upstream");
            for (String name : upstream) {
                if (name.equals(key)) throw new IllegalArgumentException("workflow.json 节点不能依赖自身：" + key);
            }
            boolean on = true;
            if (item.containsKey("enabled")) {
                if (!(item.get("enabled") instanceof Boolean flag)) {
                    throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 enabled 须为布尔值");
                }
                on = flag;
            }
            String execution = item.getOrDefault("execution", "on_demand").toString().strip();
            if (!Set.of("on_demand", "prefetch").contains(execution)) {
                throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 execution 只能是 on_demand 或 prefetch");
            }
            if (item.containsKey("tools")) {
                throw new IllegalArgumentException("workflow.json 节点 " + key
                        + " 不应声明 tools，请迁移至 data-provider 的 providers." + key + ".allowed_tools");
            }
            String analysisLabel = optional(item, "analysis_label", label, key);
            var focus = stringList(item.get("focus"), key, "focus");
            String skillDataLabel = optional(item, "skill_data_label", "", key);
            var core = item.containsKey("core_steps") ? stringList(item.get("core_steps"),key,"core_steps") : List.<String>of();
            if (item.containsKey("core_steps") && (core.isEmpty() || core.size()!=Support.arr(item.get("core_steps")).size() || core.stream().anyMatch(id -> !id.matches("skill_step:[0-9]+"))))
                throw new IllegalArgumentException("无效核心步骤："+key);
            all.put(key, new Support.Node(key, skill, label, requiredTool, List.copyOf(upstream),
                    execution, analysisLabel, List.copyOf(focus), skillDataLabel,
                    com.credit.agent.ExecutionStrategy.parse(item,key,execution),List.copyOf(core)));
            if (on) enabled.add(key);
        }

        for (Support.Node node : all.values()) {
            if (!enabled.contains(node.key())) continue;
            for (String upstream : node.upstream()) {
                if (!all.containsKey(upstream)) {
                    throw new IllegalArgumentException("workflow.json 节点 " + node.key() + " 依赖未知上游：" + upstream);
                }
                if (!enabled.contains(upstream)) {
                    throw new IllegalArgumentException("workflow.json 节点 " + node.key() + " 依赖已停用节点：" + upstream);
                }
            }
        }
        detectCycles(all, enabled);
        var nodes = all.values().stream().filter(n -> enabled.contains(n.key())).toList();
        if (nodes.isEmpty()) throw new IllegalArgumentException("workflow.json 未启用任何节点");
        return new Config(nodes, labels);
    }

    private static Map<String, String> labels(Object raw) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> map)) throw new IllegalArgumentException("workflow.json 的 tool_labels 须为对象");
        var result = new LinkedHashMap<String, String>();
        map.forEach((key, value) -> {
            String name = Support.str(key).strip();
            if (!name.matches("[a-zA-Z][a-zA-Z0-9_]*") || !(value instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("workflow.json 的 tool_labels 条目无效：" + name);
            }
            result.put(name, text.strip());
        });
        return Map.copyOf(result);
    }

    private static String required(Map<String, Object> item, String field, int index) {
        if (!(item.get(field) instanceof String value) || value.isBlank()) {
            throw new IllegalArgumentException("workflow.json 第 " + (index + 1) + " 个节点缺少必填字段：" + field);
        }
        return value.strip();
    }

    private static String optional(Map<String, Object> item, String field, String fallback, String key) {
        Object value = item.get(field);
        if (value == null) return fallback;
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 " + field + " 须为非空字符串");
        }
        return text.strip();
    }

    private static List<String> stringList(Object raw, String key, String field) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 " + field + " 须为字符串数组");
        }
        var result = new ArrayList<String>();
        for (Object value : list) {
            String name = Support.str(value).strip();
            if (name.isEmpty()) throw new IllegalArgumentException("workflow.json 节点 " + key + " 的 " + field + " 不能包含空字符串");
            if (!result.contains(name)) result.add(name);
        }
        return result;
    }

    private static void detectCycles(Map<String, Support.Node> all, Set<String> enabled) {
        var state = new LinkedHashMap<String, Integer>();
        for (String key : enabled) visit(key, all, enabled, state, new ArrayList<>());
    }

    private static void visit(String key, Map<String, Support.Node> all, Set<String> enabled,
                              Map<String, Integer> state, List<String> path) {
        int current = state.getOrDefault(key, 0);
        if (current == 2) return;
        if (current == 1) {
            var cycle = new ArrayList<>(path.subList(path.indexOf(key), path.size()));
            cycle.add(key);
            throw new IllegalArgumentException("workflow.json 存在循环依赖：" + String.join(" -> ", cycle));
        }
        state.put(key, 1);
        path.add(key);
        for (String upstream : all.get(key).upstream()) {
            if (enabled.contains(upstream)) visit(upstream, all, enabled, state, path);
        }
        path.remove(path.size() - 1);
        state.put(key, 2);
    }
}
