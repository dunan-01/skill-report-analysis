package com.credit.agent;

import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** 按需工具的参数契约。错误消息只能包含固定提示和位置，不回显模型输入。 */
record QueryArguments(String year, List<String> codes, boolean detail, Set<String> changes) {
    private static final String CODE = "^[A-Za-z0-9_().-]{1,64}$";
    private static final Pattern REF = Pattern.compile("([0-9]{4})/(.+)");
    private static final int LIMIT = 30;

    static final class Invalid extends IllegalArgumentException {
        final String field;
        final String shape;
        Invalid(String field, Object value, String reason) {
            super(field + " " + reason);
            this.field = field;
            this.shape = value instanceof List<?> list ? "array[" + list.size() + "]"
                    : value instanceof String s ? "string(length=" + s.length() + ")"
                    : value instanceof Number ? "number" : value instanceof Boolean ? "boolean"
                    : value == null ? "null" : "object";
        }
    }

    static Map<String,Object> schema(boolean finance, String period) {
        // SDK 会先校验 schema。格式约束写在描述和下方校验器中，避免在名称、年度规范化前被拦截。
        var properties = map("field_codes",map("type","array","maxItems",LIMIT,
                "description","仅填当前工具的字段代码，最多30项，不填名称或证据路径。省略则使用默认视图。",
                "items",map("type","string","description","1至64位，限英文、数字、下划线、点、括号、连字符")));
        if (finance) {
            properties.put("report_period",map("type",List.of("string","integer"),
                    "description","单个四位年度，不晚于"+period+"。跨年查询省略此项，不传范围。"));
            properties.put("detail",map("type","boolean","description","展开明细及计算指标，默认 false"));
        }
        return map("type","object","additionalProperties",false,"properties",properties);
    }

    private static void validateYear(String year, String period, String field, Object raw) {
        if (!year.matches("[0-9]{4}") || year.compareTo(period)>0)
            throw new Invalid(field,raw,"须为不晚于"+period+"的四位年度，跨年查询请省略 report_period");
    }

    static QueryArguments parse(Map<String,Object> args, boolean finance, String period, Map<String,Object> names) {
        var changes = new LinkedHashSet<String>();
        for (var key : args.keySet()) {
            if ("field_codes".equals(key) || finance && Set.of("report_period","detail").contains(key)) continue;
            if (!finance && "unused".equals(key) && "".equals(args.get(key))) continue;
            throw new Invalid("arguments",args,"含不支持的参数，仅允许"+(finance?" report_period、detail、":"")+" field_codes");
        }
        Object rawYear = args.getOrDefault("report_period","");
        if (!(rawYear instanceof String || rawYear instanceof Integer || rawYear instanceof Long))
            throw new Invalid("report_period",rawYear,"请传四位年度或省略");
        String year = rawYear.toString().strip();
        if (!year.isEmpty()) {
            year = year.replaceFirst("年(?:度)?$","").strip();
            validateYear(year,period,"report_period",rawYear);
        }
        if (!year.equals(rawYear)) changes.add("report_period");
        Object detail = args.getOrDefault("detail",false);
        if (!(detail instanceof Boolean)) throw new Invalid("detail",detail,"须为布尔值 true 或 false");
        Object raw = args.getOrDefault("field_codes",List.of());
        if (!(raw instanceof List<?> list) || list.size()>LIMIT)
            throw new Invalid("field_codes",raw,"须为最多30项的代码数组");
        var codes = new LinkedHashSet<String>();
        int references = 0;
        for (int i=0;i<list.size();i++) {
            Object item = list.get(i);
            String field = "field_codes["+i+"]";
            if (!(item instanceof String text)) throw new Invalid(field,item,"须为字符串代码");
            String code = text.strip();
            var ref = REF.matcher(code);
            if (finance && ref.matches()) {
                validateYear(ref.group(1),period,field,item);
                if (!year.isEmpty() && !year.equals(ref.group(1)))
                    throw new Invalid(field,item,"年度冲突，请按年度分别查询");
                year = ref.group(1);
                code = ref.group(2).strip();
                references++;
                changes.add("report_period");
            }
            if (!code.matches(CODE)) {
                String label = code;
                var matches = names.entrySet().stream().filter(e -> label.equals(e.getValue()))
                        .map(Map.Entry::getKey).filter(k -> k.matches(CODE)).toList();
                if (label.isBlank() || matches.size()!=1)
                    throw new Invalid(field,item,"无法唯一匹配，请使用当前工具的字段代码");
                code = matches.get(0);
            }
            if (!codes.add(code) || !code.equals(text)) changes.add("field_codes");
        }
        if (references>0 && references<list.size() && rawYear.toString().isBlank())
            throw new Invalid("field_codes",raw,"混用带年度和无年度代码，请指定统一 report_period");
        return new QueryArguments(year,List.copyOf(codes),(boolean)detail,changes);
    }
}
