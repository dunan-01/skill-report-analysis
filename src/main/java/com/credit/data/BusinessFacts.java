package com.credit.data;
import com.credit.support.Support;
import com.credit.agent.Toolbox;
import static com.credit.support.Support.*;
import java.util.*;
import java.math.BigDecimal;

/** 使用适配后的业务值。字段说明只提供含义，不能证明接口返回过此字段。 */
public final class BusinessFacts {
    private BusinessFacts() {}
    public static final Map<String,String> GROUPS = Map.of(
            "element_business","business_registration", "element_graph","graph_metrics",
            "invoice_original","invoice_metrics", "pboc_fund_flow","fund_flow_metrics",
            "internal_related_legal","internal_related_legal_metrics", "fahai_litigation","litigation_metrics");

    public static String status(Map<String,Object> fields,String name) {
        if (!fields.containsKey(name)) return "missing";
        Object value = fields.get(name);
        if (value == null || (value instanceof String s && (s.isBlank() || "null".equalsIgnoreCase(s.strip()))))
            return "null";
        if (value instanceof List<?> list && list.isEmpty() || value instanceof Map<?,?> m && m.isEmpty())
            return "empty";
        if (value instanceof Number n && new BigDecimal(n.toString()).signum()==0) return "zero";
        return "available";
    }

    public static Map<String,Object> availability(Toolbox box) {
        var states = map();
        for (String tool : box.currentTools()) {
            String state = box.requiredToolFailures.containsKey(tool) ? "failed" :
                    box.preparedData.containsKey(tool) ? "available" : "not_queried";
            states.put(tool,state);
        }
        return states;
    }

    public static Map<String,Object> fields(Map<String,Object> data,String endpoint) {
        return obj(obj(data.getOrDefault("materials",data)).get(GROUPS.get(endpoint)));
    }

    public static void describe(String endpoint,Map<String,Object> source,Map<String,Object> data) {
        if (!GROUPS.containsKey(endpoint) || !"available".equals(source.get("status"))) return;
        var fields = fields(data,endpoint);
        var labels = obj(source.remove("field_descriptions"));
        var states = new TreeMap<String,List<String>>();
        var visible = map();
        var names = new LinkedHashSet<>(fields.keySet());
        names.addAll(labels.keySet());
        for (String key : names) {
            String state = status(fields,key);
            if (!state.equals("available")) states.computeIfAbsent(state,k -> new ArrayList<>()).add(key);
            if (fields.containsKey(key) && labels.containsKey(key)) visible.put(key,labels.get(key));
        }
        source.put("material",GROUPS.get(endpoint));
        source.put("field_descriptions",visible);
        source.put("field_exceptions",states);
    }

    // 按字段查询仅投影已经授权的工具结果，不覆盖原始快照。
    public static Map<String,Object> select(Map<String,Object> data,List<String> codes) {
        var selected = map();
        obj(data.get("source_metadata")).forEach((endpoint,meta) -> {
            if (!GROUPS.containsKey(endpoint)) return;
            var fields = fields(data,endpoint);
            var labels = obj(obj(meta).get("field_descriptions"));
            for (String key : codes) selected.put(key,map("name",labels.get(key),"value",fields.get(key),
                    "status",status(fields,key),"source",endpoint,"is_mock",obj(meta).get("is_mock"),
                    "as_of",obj(meta).get("as_of")));
        });
        return map("status","success","selected_fields",selected,"query_trace",data.get("query_trace"));
    }
}
