package com.credit;

import static com.credit.Support.arr;
import static com.credit.Support.map;
import static com.credit.Support.obj;
import static com.credit.Support.str;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 数据入口：Mock与真实模式使用同一接口配置、请求包裹、字段映射及技能组包链路。 */
final class DataProvider {
    private final BusinessDataClient client;
    private final Map<String, Object> snapshots = new java.util.concurrent.ConcurrentHashMap<>();

    private DataProvider(BusinessDataClient client) { this.client = client; }
    static DataProvider configured(Map<String, String> env) {
        return new DataProvider(BusinessDataClient.configured(env));
    }
    List<String> tools(String key) { return client.tools(key); }
    List<String> requiredTools(String key) { return client.requiredTools(key); }
    String toolDescription(String tool) { return client.toolDescription(tool); }
    Map<String,Object> loadTool(String key,String tool,Support.Request request) { return client.fetchTool(key,tool,request); }
    boolean real() { return client.real(); }
    int endpointLoadCount(String key) { return client.endpointLoadCount(key); }
    String provenanceRule() {
        return real()
                ? "当前已启用真实接口接入，覆盖参考资料中默认 Mock 或默认未接入的环境说明；若实际返回仍含模拟标记则须保留。只依据实际返回的来源、日期和可用性陈述，不把接口返回等同于独立核验。保留模拟标记、缺口和口径限制，不得补造未调用的数据。"
                : "所有外部业务数据当前是模拟数据，须明确注明，不得声称已查询实时权威数据库。";
    }
    /** 保留原入口，默认使用共享接口Mock组包；完整调查使用任务内配置实例共享响应。 */
    static Map<String, Object> get(String key, Support.Request r) {
        if (Support.NODES.stream().noneMatch(n -> n.key().equals(key)))
            throw new IllegalArgumentException("未知数据类型：" + key);
        return configured(Map.of()).load(key, r);
    }
    Map<String, Object> load(String key, Support.Request r) {
        if (Support.NODES.stream().noneMatch(n -> n.key().equals(key)))
            throw new IllegalArgumentException("未知数据类型：" + key);
        String cacheKey = key + "\n" + Support.json(r.context()) + "\n" + Support.json(r.interfaceParams());
        Object value = snapshots.computeIfAbsent(cacheKey, ignored -> switch (key) {
            case "industry" -> getIndustryData(r);
            case "risk_evidence" -> getRiskEvidenceData(r);
            case "verification" -> getVerificationData(r);
            case "due_diligence" -> getDueDiligenceData(r);
            case "equity" -> getEquityData(r);
            case "financial" -> getFinancialData(r);
            case "related_party" -> getRelatedPartyData(r);
            case "risk_extraction" -> getRiskExtractionData(r);
            case "enterprise_warning" -> fetch("enterprise_warning",r);
            default -> throw new IllegalArgumentException("未知数据类型");
        });
        // 每个调用者拿独立副本，工具的内部状态不能污染任务快照。
        return obj(Support.parse(Support.json(value)));
    }
    private Map<String, Object> fetch(String key, Support.Request r) {
        return client.fetch(key, r);
    }
    private Map<String, Object> getIndustryData(Support.Request r) { return fetch("industry", r); }
    private Map<String, Object> getRiskEvidenceData(Support.Request r) { return fetch("risk_evidence", r); }
    private Map<String, Object> getVerificationData(Support.Request r) { return fetch("verification", r); }
    private Map<String, Object> getDueDiligenceData(Support.Request r) { return fetch("due_diligence", r); }
    private Map<String, Object> getEquityData(Support.Request r) { return fetch("equity", r); }
    private Map<String, Object> getFinancialData(Support.Request r) { return fetch("financial", r); }
    private Map<String, Object> getRelatedPartyData(Support.Request r) { return fetch("related_party", r); }
    private Map<String, Object> getRiskExtractionData(Support.Request r) { return fetch("risk_extraction", r); }

    /** 递归替换 JSON 中的 DEMO001 和公司名占位符 */
    static Object bind(Object value, Support.Request r) {
        if (value instanceof String s) {
            return s.replace("DEMO001", r.companyId())
                    .replace("示例制造股份有限公司", r.name());
        }
        if (value instanceof Map<?, ?> m) {
            var result = map();
            m.forEach((k, v) -> result.put(str(k), bind(v, r)));
            return result;
        }
        if (value instanceof List<?> l) {
            return l.stream().map(v -> bind(v, r)).toList();
        }
        return value;
    }

    /** 按 business-mapping.json 映射规则组装工商基础信息和列表数据 */
    static Map<String, Object> mapBusinessData(Map<String, Object> raw) {
        var basic = obj(raw.getOrDefault("basic", map()));
        var mapping = obj(Support.parse(Support.resource("business-mapping.json")));

        var out = map(
                "company_id", raw.getOrDefault("company_id", ""),
                "company_name", basic.getOrDefault("entname",
                        raw.getOrDefault("entname", ""))
        );

        obj(mapping.get("basic")).forEach((k, v) -> {
            out.put(k, basic.getOrDefault(str(v), ""));
        });

        obj(mapping.get("lists")).forEach((k, v) -> {
            var srcKey = str(((Map<?, ?>) v).get("source"));
            var fields = obj(((Map<?, ?>) v).get("fields"));
            var items = new ArrayList<>();
            for (var item : arr(raw.get(srcKey))) {
                var itemMap = obj(item);
                var row = map();
                fields.forEach((fk, fv) -> row.put(str(fk), itemMap.getOrDefault(str(fv), "")));
                items.add(row);
            }
            out.put(str(k), items);
        });

        return out;
    }

    /** 从财务记录中提取所有非重复报告期并排序 */
    static List<String> periods(List<Object> rows) {
        return rows.stream()
                .map(row -> str(obj(row).get("report_period")))
                .distinct()
                .sorted()
                .toList();
    }

    static Map<String, Object> summarize(Object input) {
        var raw = obj(input);
        var summary = map();
        if(raw.containsKey("transactions_provided"))summary.put("transactions_provided",raw.get("transactions_provided"));

        if (raw.containsKey("source_system")) {
            summary.put("source_system", raw.get("source_system"));
        }

        for (var key : List.of("records", "raw_fields", "transactions", "related_parties")) {
            var val = raw.get(key);
            if (val instanceof List<?> list) {
                summary.put(key + "_count", list.size());
                var systems = list.stream()
                        .map(item -> str(obj(item).get("source_system")))
                        .filter(s -> !s.isEmpty())
                        .distinct()
                        .sorted()
                        .toList();
                if (!systems.isEmpty()) {
                    summary.put("source_systems", systems);
                }
            }
        }

        if (raw.get("materials") instanceof Map) {
            var coverage = map();
            obj(raw.get("materials")).forEach((k, v) -> {
                if (v == null || v.equals(List.of()) || v.equals(Map.of())) {
                    coverage.put(k, "未提供");
                } else {
                    coverage.put(k, "已提供");
                }
            });
            summary.put("material_coverage", coverage);
        }

        for (var key : List.of("data_source_availability", "data_sources")) {
            if (raw.get(key) instanceof Map) {
                var availability = map();
                obj(raw.get(key)).forEach((k, v) -> {
                    if (v instanceof Boolean) {
                        availability.put(k, v);
                    }
                });
                summary.put("availability", availability);
            }
        }

        if (raw.get("source_metadata") instanceof Map) {
            var queried = map();
            obj(raw.get("source_metadata")).forEach((key, value) -> queried.put(key,
                    map("label", obj(value).get("label"), "status", obj(value).get("status"), "is_mock", obj(value).get("is_mock"))));
            summary.put("queried_interfaces", queried);
        }

        if (raw.get("periods") instanceof List) {
            summary.put("report_periods", raw.get("periods"));
        }

        var data = obj(raw.get("data"));
        if (data.containsKey("materials") || data.containsKey("source_system")) {
            summary.putAll(summarize(data));
        }

        return summary;
    }
}
