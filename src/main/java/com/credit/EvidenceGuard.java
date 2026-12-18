package com.credit;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static com.credit.Support.*;
import static com.credit.SkillExecution.FactMismatch;

/** 仅检查能确定到具体字段、具体年度的声明。区间、预测及其它来源不能用单年实绩替代。 */
final class EvidenceGuard {
    private EvidenceGuard() {}
    private static final Map<String,String> CODES = new HashMap<>();
    static {
        obj(parse(resource("financial-field-catalog.json"))).forEach((code,spec) -> {
            CODES.put(code,code);
            String name = str(obj(spec).get("field_name"));
            if (!name.isBlank()) CODES.put(name,code);
        });
        CODES.put("营收","SY02");
        CODES.put("归母净利润","SY31");
        CODES.put("经营现金流净额","XJ25");
    }
    private static final String SUBJECT = CODES.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(Collectors.joining("|","(?:",")"));
    private static final String YEAR = "(?:((?:19|20)[0-9]{2})年?度?\\s*)?";
    private static final String ABSENT = "(?:无法获取|无法取得|未取得|未获取|未查到|缺失|缺少|未提供|暂无数据|无数据|为空)";
    private static final Pattern DATE = Pattern.compile("(?<![0-9])((?:19|20)[0-9]{2})年");
    private static final Pattern MISSING = Pattern.compile(YEAR+"("+SUBJECT+")(?:数据|金额)?(?:均|仍)?"+ABSENT);
    private static final Pattern PREFIX = Pattern.compile(ABSENT+YEAR+"("+SUBJECT+")(?:数据|金额)?$");
    private static final Pattern MONEY = Pattern.compile(YEAR+"("+SUBJECT+")(?:为|是|[:：]|达)?(?:人民币)?"
            +"([-+]?\\d[\\d,]*(?:\\.\\d+)?)(亿元|万元|元)");
    private static final Pattern OTHER = Pattern.compile("预测|预计|预算|目标值|假设|情景|模拟测算|压力测试|季度|半年|月度|行业平均|上年|去年|同期|连续|多期|近.{1,2}年|明细|审计报告|发票|上传|[0-9]{4}年?[-—至到~]");
    private static final Pattern FIELD = Pattern.compile("(query_[a-z_]+)/([a-zA-Z0-9_().-]+)");

    static void verify(Map<String,Object> result,Toolbox box) {
        for (Object item : arr(result.get("business_facts"))) {
            var claim = obj(item);
            String ref = claim.get("tool")+"/"+claim.get("field");
            Object actual = checkField(box,ref,false);
            boolean same = actual instanceof String || actual instanceof Boolean;
            same = same && str(actual).equals(claim.get("value"));
            if (actual instanceof Number) {
                try {
                    same = new BigDecimal(str(actual)).compareTo(new BigDecimal(str(claim.get("value"))))==0;
                } catch (NumberFormatException invalid) { same = false; }
            }
            if (!same) throw new FactMismatch(ref+" 与本次接口标量值不一致，请按原值校验");
        }
        for (Object ref : arr(result.get("evidence_refs"))) checkField(box,str(ref),false);
        for (Object ref : arr(result.get("missing_sources"))) {
            checkField(box,str(ref),true);
            if (box.hasFinancialData()) checkText(box,result,str(ref),true);
        }
        if (box.hasFinancialData()) checkText(box,result,str(result.get("summary")),false);
    }

    private static Object checkField(Toolbox box,String ref,boolean missing) {
        var match = FIELD.matcher(ref);
        if (!match.matches() || match.group(1).equals("query_financial_data")) return null;
        String tool = match.group(1), field = match.group(2);
        var data = obj(box.preparedData.get(tool));
        for (String endpoint : obj(data.get("source_metadata")).keySet()) {
            if (!BusinessFacts.GROUPS.containsKey(endpoint)) continue;
            var state = BusinessFacts.status(BusinessFacts.fields(data,endpoint),field);
            boolean exists = state.equals("available") || state.equals("zero");
            if (exists == missing) throw new FactMismatch(ref+" 实际状态为 "+state+"，请核对证据");
            return BusinessFacts.fields(data,endpoint).get(field);
        }
        if (!missing) throw new FactMismatch("没有可核验的字段来源 "+ref);
        return null;
    }

    private static void checkText(Toolbox box, Map<String,Object> result, String text, boolean missing) {
        for (String clause : text.replaceAll("\\s+","").split("[，。；;！？、]")) {
            if (OTHER.matcher(clause).find()) continue;
            // 年度在句首时也适用于“2023年缺少营业收入”这类前置缺失声明。
            var date = DATE.matcher(clause);
            String period = date.find() ? date.group(1) : box.request.period();
            if (date.find()) continue;
            String line = (missing ? "缺少"+clause : clause)
                    .replaceAll("[（(][A-Z]+[0-9_]+[）)]","");
            for (var pattern : List.of(MISSING,PREFIX,MONEY)) {
                var m = pattern.matcher(line);
                while (m.find()) {
                    // 避免把其他年度、其他主体或否定语句错误套到调查年度。
                    String before = line.substring(0,m.start());
                    if (before.matches(".*(?:并非|并不|并未|不是|不|归母|扣非|非|行业|关联方|同行).*")) continue;
                    String year = m.group(1)==null ? period : m.group(1);
                    String code = CODES.get(m.group(2));
                    BigDecimal value = box.facts().amount(year,code);
                    if (pattern != MONEY) {
                        if (value != null) throw new FactMismatch(year+"/"+code+" 已有数据，请核对后删除缺失声明");
                        continue;
                    }
                    int scale = switch(m.group(4)) { case "亿元" -> 8; case "万元" -> 4; default -> 0; };
                    BigDecimal display = new BigDecimal(m.group(3).replace(",",""));
                    boolean linked = arr(result.get("financial_facts")).stream().map(Support::obj)
                            .anyMatch(f -> year.equals(f.get("year")) && code.equals(f.get("code")));
                    if (!linked || value==null || value.movePointLeft(scale)
                            .setScale(display.scale(),java.math.RoundingMode.HALF_UP).compareTo(display)!=0)
                        throw new FactMismatch(year+"/"+code+" 摘要金额与证据不符或未填写 financial_facts，请按原单位引用");
                }
            }
        }
    }
}
