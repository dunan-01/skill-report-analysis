package com.credit;

import static com.credit.Support.*;
import java.util.*;

/** 统一模型输入。只投影已取得的资料，不发起查询，也不修改缓存或审计原件。 */
final class ModelContext {
    private ModelContext() {}

    static Map<String, Object> tools(Toolbox box) {
        var view = map();
        box.preparedData.forEach((name, value) ->
                view.put(name, value instanceof Map ? result(obj(value)) : value));
        return view;
    }

    static Map<String, Object> result(Map<String, Object> data) {
        var view = new LinkedHashMap<>(data);
        view.remove("query_trace");
        if (data.get("source_metadata") instanceof Map) {
            var sources = map();
            obj(data.get("source_metadata")).forEach((name, value) -> {
                var source = new LinkedHashMap<>(obj(value));
                // 各接口的规范化业务字段在 materials 或工具结果中。保留来源、口径和未解析字段。
                source.remove("raw_response");
                sources.put(name, source);
            });
            view.put("source_metadata", sources);
        }
        return view;
    }

    static List<Object> steps(Toolbox box) {
        var history = new ArrayList<Object>();
        for (var event : box.skillStepEvents) {
            var step = new LinkedHashMap<>(obj(event));
            step.keySet().removeAll(List.of("artifact_ref", "duration", "parse_method", "step_focus"));
            history.add(step);
        }
        return history;
    }
}
