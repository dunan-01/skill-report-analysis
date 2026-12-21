package com.credit.guard;
import com.credit.support.Support;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 启动期使用的极小 JSON Schema 校验器。
 *  覆盖项目配置实际用到的关键字：type/required/properties/additionalProperties/items/
 *  enum/pattern/minimum/minLength/minItems/minProperties/anyOf，不引入额外依赖。 */
public final class JsonSchemaValidator {

    private JsonSchemaValidator() {}

    public static List<String> validate(Object instance, Object schema) {
        var errors = new ArrayList<String>();
        validate("$", instance, schema, errors);
        return errors;
    }

    private static void validate(String path, Object value, Object rawSchema, List<String> errors) {
        if (!(rawSchema instanceof Map)) return;
        var schema = Support.obj(rawSchema);

        String type = Support.str(schema.get("type"));
        if (!type.isEmpty() && !matchesType(type, value)) {
            errors.add(path + " 类型应为 " + type + "，实际为 " + typeOf(value));
            return;
        }
        if (schema.containsKey("enum")) {
            boolean found = false;
            for (Object candidate : Support.arr(schema.get("enum")))
                if (candidate == null ? value == null : candidate.equals(value)) found = true;
            if (!found) errors.add(path + " 不在允许的枚举值中");
        }
        if (schema.containsKey("anyOf")) {
            boolean matched = false;
            for (Object branch : Support.arr(schema.get("anyOf"))) {
                var branchErrors = new ArrayList<String>();
                validate(path, value, branch, branchErrors);
                if (branchErrors.isEmpty()) matched = true;
            }
            if (!matched) errors.add(path + " 不满足 anyOf 分支");
        }

        if (value instanceof Map<?, ?> object) {
            var fields = Support.obj(value);
            for (Object key : Support.arr(schema.get("required"))) {
                if (!fields.containsKey(Support.str(key)))
                    errors.add(path + " 缺少必填字段 " + Support.str(key));
            }
            if (schema.containsKey("minProperties")
                    && fields.size() < number(schema.get("minProperties"), 0))
                errors.add(path + " 字段数量不足");
            if (schema.containsKey("maxProperties")
                    && fields.size() > number(schema.get("maxProperties"), Integer.MAX_VALUE))
                errors.add(path + " 字段数量超限");
            var properties = Support.obj(schema.get("properties"));
            Object additional = schema.get("additionalProperties");
            for (var entry : fields.entrySet()) {
                String key = entry.getKey();
                String child = path + "." + key;
                if (properties.containsKey(key)) {
                    validate(child, entry.getValue(), properties.get(key), errors);
                } else if (Boolean.FALSE.equals(additional)) {
                    errors.add(child + " 不是配置允许的字段");
                } else if (additional instanceof Map) {
                    validate(child, entry.getValue(), additional, errors);
                }
            }
        }

        if (value instanceof List<?> list) {
            if (schema.containsKey("minItems") && list.size() < number(schema.get("minItems"), 0))
                errors.add(path + " 数组元素不足");
            if (schema.containsKey("maxItems")
                    && list.size() > number(schema.get("maxItems"), Integer.MAX_VALUE))
                errors.add(path + " 数组元素超限");
            Object items = schema.get("items");
            if (items instanceof Map)
                for (int i = 0; i < list.size(); i++)
                    validate(path + "[" + i + "]", list.get(i), items, errors);
        }

        if (value instanceof String text) {
            if (schema.containsKey("minLength")
                    && text.codePointCount(0, text.length()) < number(schema.get("minLength"), 0))
                errors.add(path + " 文本长度不足");
            if (schema.containsKey("maxLength")
                    && text.codePointCount(0, text.length()) > number(schema.get("maxLength"), Integer.MAX_VALUE))
                errors.add(path + " 文本长度超限");
            String pattern = Support.str(schema.get("pattern"));
            if (!pattern.isEmpty() && !Pattern.compile(pattern).matcher(text).find())
                errors.add(path + " 不符合格式约束 " + pattern);
        }

        if (value instanceof Number number) {
            if (schema.containsKey("minimum")
                    && number.doubleValue() < number(schema.get("minimum"), Double.NEGATIVE_INFINITY))
                errors.add(path + " 小于最小值");
            if (schema.containsKey("maximum")
                    && number.doubleValue() > number(schema.get("maximum"), Double.POSITIVE_INFINITY))
                errors.add(path + " 大于最大值");
        }
    }

    private static boolean matchesType(String type, Object value) {
        return switch (type) {
            case "object" -> value instanceof Map;
            case "array" -> value instanceof List;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "null" -> value == null;
            case "integer" -> value instanceof Number n
                    && n.doubleValue() == Math.rint(n.doubleValue());
            case "number" -> value instanceof Number;
            default -> true;
        };
    }

    private static String typeOf(Object value) {
        if (value == null) return "null";
        if (value instanceof Map) return "object";
        if (value instanceof List) return "array";
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) return "integer";
        if (value instanceof Number) return "number";
        if (value instanceof Boolean) return "boolean";
        if (value instanceof String) return "string";
        return value.getClass().getSimpleName();
    }

    private static double number(Object value, double fallback) {
        return value instanceof Number n ? n.doubleValue() : fallback;
    }
}
