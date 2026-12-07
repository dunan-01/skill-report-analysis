package com.credit;

import static com.credit.Support.arr;
import static com.credit.Support.map;
import static com.credit.Support.obj;
import static com.credit.Support.str;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 数据提供层。加载 mock JSON 文件、替换占位符、汇总数据摘要。生产接入时替换 get() 实现 */
final class DataProvider {

    /** 根据技能 key 加载对应 mock/{key}.json，将 DEMO001 和公司名替换为请求参数 */
    static Map<String, Object> get(String key, Support.Request r) {
        var json = Support.resource("mock/" + key + ".json");
        return obj(bind(Support.parse(json), r));
    }

    /** 递归替换 JSON 中的 DEMO001 和公司名占位符 */
    private static Object bind(Object value, Support.Request r) {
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
