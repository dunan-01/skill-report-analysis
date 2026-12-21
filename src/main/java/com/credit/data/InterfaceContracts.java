package com.credit.data;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.math.BigDecimal;
import java.util.*;

/** Sheet2字段契约校验。缺字段不填默认值；默认占位与真实零值分开处理。 */
public final class InterfaceContracts {
    public static void validate(Map<String,Object> values,Map<String,Object> specs,boolean response) {
        for(var e:specs.entrySet()) {
            var s=obj(e.getValue());String key=e.getKey();
            // 文档必传标记仅作参考。入参必填由 requestBody 单独校验。
            Object v=values.get(key);if(v==null)continue;
            var accepted=arr(s.get("accepted_types"));boolean valid;
            if(accepted.isEmpty())valid=matches(v,str(s.get("type")));
            else valid=accepted.stream().anyMatch(t->matches(v,str(t)));
            if(!valid)throw new IllegalArgumentException("接口字段类型与Sheet2不符："+key);
        }
    }
    public static boolean matches(Object v,String type) {
        return switch(type.toLowerCase(Locale.ROOT)) {
            case "string" -> v instanceof String;
            case "integer","long" -> v instanceof Number && new BigDecimal(str(v)).stripTrailingZeros().scale()<=0;
            case "double","decimal" -> v instanceof Number && Double.isFinite(((Number)v).doubleValue());
            case "list" -> v instanceof List;
            case "json" -> v instanceof Map || v instanceof List || structuredJson(v);
            default -> true;
        };
    }
    private static boolean structuredJson(Object v) {
        if(!(v instanceof String))return false;
        try {Object parsed=parse(str(v));return parsed instanceof Map || parsed instanceof List;}catch(Exception ignored){return false;}
    }
    public static Object decodeJson(Object v) {
        if(v instanceof String && structuredJson(v))return parse(str(v));return v;
    }
    public static boolean isSentinel(Map<String,Object> endpoint,String key,Object v) {
        if(v==null)return false;
        for(Object expected:arr(obj(endpoint.get("sentinel_values")).get(key))) {
            if(v instanceof Number && expected instanceof Number) {
                if(new BigDecimal(str(v)).compareTo(new BigDecimal(str(expected)))==0)return true;
            } else if(Objects.equals(v,expected))return true;
        }
        return false;
    }
    private static boolean hasValue(Object value) {
        if (value instanceof Map<?,?> map) return map.values().stream().anyMatch(InterfaceContracts::hasValue);
        if (value instanceof List<?> list) return list.stream().anyMatch(InterfaceContracts::hasValue);
        if (value instanceof String text) return !text.isBlank() && !"null".equalsIgnoreCase(text.strip());
        return value != null; // 数字 0 和 false 都是有效观测
    }

    public static Map<String,Object> normalize(Map<String,Object> raw,Map<String,Object> endpoint,List<Object> unresolved) {
        var specs=obj(endpoint.get("response_field_specs"));validate(raw,specs,true);
        var normalized=new LinkedHashMap<>(raw);
        for(var e:raw.entrySet()) {
            String key=e.getKey();Object v=e.getValue();
            if(isSentinel(endpoint,key,v)) {
                normalized.put(key,null);
                unresolved.add(map("field",key,"raw_value",v,"reason","Sheet2定义的默认/无结果占位值，不作为实际业务观测", "description",obj(specs.get(key)).get("description")));
            } else if("json".equalsIgnoreCase(str(obj(specs.get(key)).get("type"))))normalized.put(key,decodeJson(v));
        }
        if (!specs.isEmpty() && specs.keySet().stream().noneMatch(k -> hasValue(normalized.get(k))))
            throw new IllegalArgumentException("响应缺少有效业务字段");
        return normalized;
    }
}
