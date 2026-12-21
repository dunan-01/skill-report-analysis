package com.credit.guard;
import com.credit.support.Support;
import com.credit.data.BusinessFacts;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static com.credit.support.Support.*;
import static com.credit.agent.SkillExecution.FactMismatch;

/** 仅检查能确定到具体字段、具体年度的声明。区间、预测及其它来源不能用单年实绩替代。
 *  别名、正则、排除词与金额单位统一来自 config/rules/evidence-guard.json，带版本号。 */
public final class EvidenceGuard {
    private EvidenceGuard() {}

    private static final Map<String, Object> RULES = obj(parse(resource("rules/evidence-guard.json")));
    private static final Map<String, Object> PATTERNS = obj(RULES.get("patterns"));
    private static final Map<String, String> CODES = new HashMap<>();

    static {
        if (!Integer.valueOf(1).equals(RULES.get("version")))
            throw new IllegalStateException("EvidenceGuard 规则版本不受支持：" + RULES.get("version"));
        obj(parse(resource("financial-field-catalog.json"))).forEach((code, spec) -> {
            CODES.put(code, code);
            String name = str(obj(spec).get("field_name"));
            if (!name.isBlank()) CODES.put(name, code);
        });
        obj(RULES.get("aliases")).forEach((name, code) -> CODES.put(name, str(code)));
    }

    private static final String SUBJECT = CODES.keySet().stream()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(Collectors.joining("|", "(?:", ")"));
    private static final Pattern DATE = Pattern.compile(pattern("date"));
    private static final Pattern MISSING = Pattern.compile(pattern("missing"));
    private static final Pattern PREFIX = Pattern.compile(pattern("prefix"));
    private static final Pattern MONEY = Pattern.compile(pattern("money"));
    private static final Pattern OTHER = Pattern.compile(pattern("other"));
    private static final Pattern FIELD = Pattern.compile(pattern("field"));
    private static final String NEGATION = pattern("negation");

    private static String pattern(String key) {
        String value = str(PATTERNS.get(key));
        if (value.isEmpty()) throw new IllegalStateException("EvidenceGuard 规则缺少 pattern：" + key);
        return value.replace("{YEAR}", str(PATTERNS.get("year")))
                .replace("{ABSENT}", str(PATTERNS.get("absent")))
                .replace("{SUBJECT}", SUBJECT);
    }

    private static int scale(String unit) {
        Object value = obj(RULES.get("units")).get(unit);
        if (!(value instanceof Number number))
            throw new FactMismatch("EvidenceGuard 规则缺少金额单位换算：" + unit);
        return number.intValue();
    }

    public static void verify(Map<String, Object> result, Toolbox box) {
        verify(result,box,null);
    }

    public static void verify(Map<String,Object> result,Toolbox box,Set<String> adjustments) {
        var checked = new HashSet<String>();
        for (Object item : arr(result.get("business_facts"))) {
            var claim = obj(item);
            String ref = claim.get("tool") + "/" + claim.get("field");
            Object actual = checkField(box, ref, false);
            checked.add(ref);
            boolean same = actual instanceof String || actual instanceof Boolean;
            same = same && str(actual).equals(claim.get("value"));
            if (actual instanceof Number) {
                try {
                    same = new BigDecimal(str(actual)).compareTo(new BigDecimal(str(claim.get("value")))) == 0;
                } catch (NumberFormatException invalid) { same = false; }
            }
            if (!same) throw new FactMismatch(ref + " 与本次接口标量值不一致，请按原值校验");
        }
        for (Object ref : arr(result.get("evidence_refs"))) if (checked.add(str(ref))) checkField(box, str(ref), false);
        if (box.hasFinancialData()) checkText(box, result, str(result.get("summary")), false);
        // Isolate only an independent gap in an already inconclusive result.
        var gaps=arr(result.get("missing_sources"));
        var kept=new ArrayList<Object>();
        for (int i=0;i<gaps.size();i++) {
            String gap=str(gaps.get(i));
            checkField(box,gap,true);
            if (!box.hasFinancialData()) continue;
            try {
                var parts=gap.strip().split("/",-1);
                if (parts.length==2 && box.facts().amount(parts[0],parts[1])!=null)
                    throw new GapConflict("已有年度科目 "+gap+"，不得标为缺失");
                checkText(box,result,gap,true);
                kept.add(gap);
            } catch (GapConflict conflict) {
                String summary=str(result.get("summary"));
                if (adjustments==null || !"insufficient_data".equals(result.get("status"))
                        || has("授信|评级|红线|排除|不存在|未发现|确认|可控|无风险|无异常|通过核验",summary)
                        || MONEY.matcher(gap).find() || !arr(result.get("risk_signals")).isEmpty()) throw conflict;
                adjustments.add("missing_source_isolated["+i+"] "+conflict.getMessage());
            }
        }
        if (box.hasFinancialData() && kept.size()!=gaps.size()) result.put("missing_sources",List.copyOf(kept));
    }

    private static final class GapConflict extends FactMismatch {
        GapConflict(String message) { super(message); }
    }

    public static void verifySignal(Map<String,Object> result,Toolbox box,String signal) {
        if (box.hasFinancialData()) checkText(box,result,signal,false);
    }

    private static Object checkField(Toolbox box, String ref, boolean missing) {
        var match = FIELD.matcher(ref);
        if (!match.matches() || match.group(1).equals("query_financial_data")) return null;
        String tool = match.group(1), field = match.group(2);
        var data = obj(box.preparedData.get(tool));
        for (String endpoint : obj(data.get("source_metadata")).keySet()) {
            if (!BusinessFacts.GROUPS.containsKey(endpoint)) continue;
            var state = BusinessFacts.status(BusinessFacts.fields(data, endpoint), field);
            boolean exists = state.equals("available") || state.equals("zero");
            if (exists == missing) throw new FactMismatch(ref + " 实际状态为 " + state + "，请核对证据");
            return BusinessFacts.fields(data, endpoint).get(field);
        }
        if (!missing) throw new FactMismatch("没有可核验的字段来源 " + ref);
        return null;
    }

    private static void checkText(Toolbox box, Map<String, Object> result, String text, boolean missing) {
        // A shared suffix can qualify a list of loan subjects, but not an independent balance claim.
        if (missing && text.matches("(?:财务报表[—:：-]+)?(?:短期借款|长期借款|应付债券)(?:、(?:短期借款|长期借款|应付债券))*[（(]?(?:有息负债)?(?:到期结构|到期明细|还款安排|还款计划|合同明细|利率明细)[）)]?")) return;
        for (String clause : text.replaceAll("\\s+", "").split("[，。；;！？、]")) {
            if (OTHER.matcher(clause).find()) continue;
            // 年度在句首时也适用于“2023年缺少营业收入”这类前置缺失声明。
            var date = DATE.matcher(clause);
            String period = date.find() ? date.group(1) : box.request.period();
            if (date.find()) continue;
            String line = (missing ? "缺少" + clause : clause)
                    .replaceAll("[（(][A-Z]+[0-9_]+[）)]", "");
            for (var pattern : List.of(MISSING, PREFIX, MONEY)) {
                var m = pattern.matcher(line);
                while (m.find()) {
                    // 避免把其他年度、其他主体或否定语句错误套到调查年度。
                    String before = line.substring(0, m.start());
                    if (before.matches(NEGATION)) continue;
                    String year = m.group(1) == null ? period : m.group(1);
                    String code = CODES.get(m.group(2));
                    BigDecimal value = box.facts().amount(year, code);
                    if (pattern != MONEY) {
                        if (value != null) throw new GapConflict(year + "/" + code + " 已有数据，请核对后删除缺失声明");
                        continue;
                    }
                    int scale = scale(m.group(4));
                    BigDecimal display = new BigDecimal(m.group(3).replace(",", ""));
                    boolean linked = arr(result.get("financial_facts")).stream().map(Support::obj)
                            .anyMatch(f -> year.equals(f.get("year")) && code.equals(f.get("code")));
                    if (!linked || value == null || value.movePointLeft(scale)
                            .setScale(display.scale(), java.math.RoundingMode.HALF_UP).compareTo(display) != 0)
                        throw new FactMismatch(year + "/" + code + " 摘要金额与证据不符或缺少对应年度科目编号，请核对金额和单位后引用 evidence_ids");
                }
            }
        }
    }
}
