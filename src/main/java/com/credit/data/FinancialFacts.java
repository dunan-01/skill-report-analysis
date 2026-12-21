package com.credit.data;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.math.BigDecimal;
import java.util.*;

/** 年度科目与计算共用同一份取数规则。原始报表仍可从工具快照追溯。 */
public final class FinancialFacts {
    public static final List<String> CORE = List.of("SY02","SY07","SY16","SY17","SY17_1","SY18","SY28",
            "SY30","SY31","ZCFZ38","ZCFZ69","ZCFZ79","XJ25","CF34","CF35","CF36");
    private static final Map<String,Object> CATALOG = obj(parse(resource("financial-field-catalog.json")));
    static Map<String,Object> fieldNames() {
        var names = map();
        CATALOG.forEach((code,value) -> names.put(code,obj(value).get("field_name")));
        return names;
    }
    private final Map<String,Map<String,Fact>> years = new TreeMap<>();
    private final Map<String,Set<String>> bases = new TreeMap<>();
    private final Map<String,Set<List<String>>> scopes = new TreeMap<>();
    private final Map<String,Object> calculated;
    private final String target;

    private static final class Fact {
        public BigDecimal amount;
        public boolean conflict;
        public void add(Object value) {
            if (value == null || str(value).isBlank()) return;
            try {
                var next = new BigDecimal(str(value));
                if (amount != null && amount.compareTo(next) != 0) conflict = true;
                else amount = next;
            } catch (NumberFormatException invalid) { conflict = true; }
        }
    }

    public FinancialFacts(List<Object> rows, String target) {
        this.target = target;
        for (Object item : rows) {
            var row = obj(item);
            String year = str(row.get("report_period"));
            String code = str(row.get("field_code")).strip();
            String type = str(row.get("report_type"));
            if (!year.matches("[0-9]{4}") || year.compareTo(target)>0 || code.isEmpty()) continue;
            // 4 为年报；历史快照可能不含类型。季度和月度不能冒充年报。
            if (!type.isBlank() && !"4".equals(type)) continue;
            var basis = List.of("report_scope","currency","report_date").stream()
                    .map(k -> str(row.get(k))).toList();
            scopes.computeIfAbsent(year,k -> new HashSet<>()).add(basis.subList(0,2));
            bases.computeIfAbsent(year,k -> new TreeSet<>()).add(json(basis));
            years.computeIfAbsent(year,k -> new TreeMap<>()).computeIfAbsent(code,k -> new Fact()).add(row.get("amount"));
        }
        var input = new TreeMap<String,Map<String,Object>>();
        years.forEach((year, fields) -> {
            var values = map();
            fields.forEach((code,f) -> {
                var value = amount(year,code);
                values.put(code, value == null ? null : value.doubleValue());
            });
            input.put(year,values);
        });
        calculated = Indicators.calculateAnnual(input);
    }

    public Map<String,Object> calculated() { return calculated; }

    private Fact get(String year,String code) {
        return years.getOrDefault(year,Map.of()).get(code);
    }

    public BigDecimal amount(String year,String code) {
        var f = get(year,code);
        return f == null || f.conflict || bases.get(year).size()!=1 ? null : f.amount;
    }

    public boolean comparable(int start,int end) {
        var combined=new HashSet<List<String>>();
        for(int year=start;year<=end;year++) {
            var scope=scopes.get(Integer.toString(year));
            if(scope==null || scope.size()!=1) return false;
            combined.addAll(scope);
        }
        return combined.size()==1;
    }

    public static Map<String,Object> fieldGuide(List<String> codes) {
        var guide = map();
        for (String code : codes) {
            String name = str(obj(CATALOG.get(code)).get("field_name"));
            if (!name.isBlank()) guide.put(code,name);
        }
        return guide;
    }

    public Map<String,Object> describe(String year,String code) {
        return map("year",year,"code",code,"field",obj(CATALOG.get(code)).getOrDefault("field_name",code),
                "status",status(year,code),"amount",amount(year,code));
    }

    public String status(String year,String code) {
        var f = get(year,code);
        if (f == null) return "missing";
        if (f.conflict || bases.get(year).size()!=1) return "conflict";
        if (f.amount == null) return "null";
        return f.amount.signum()==0 ? "zero" : "available";
    }

    public Map<String,Object> view(String period, List<String> codes, boolean detailed) {
        return view(period,codes,detailed,detailed ? Integer.MAX_VALUE : 3);
    }

    // 只用相邻年度、相同口径、正基数计算同比。零收入保留为真实观测。
    public Map<String,Object> growth(String year, String code) {
        String prior = String.valueOf(Integer.parseInt(year)-1);
        var now = amount(year,code);
        var base = amount(prior,code);
        var result = map("来源",List.of(year+"/"+code,prior+"/"+code),"单位","%","状态","available");
        if (now == null || base == null) result.put("状态","本期或上期不可用");
        else if (!Objects.equals(scopes.get(year),scopes.get(prior)) ||
                scopes.get(year).iterator().next().contains("")) result.put("状态","口径不明或不一致");
        else if (base.signum()<=0) result.put("状态","上期非正数");
        else result.put("值",now.subtract(base).movePointRight(2).divide(base,4,java.math.RoundingMode.HALF_UP));
        return result;
    }

    public Map<String,Object> view(String period,List<String> codes,boolean detailed,int yearsLimit) {
        var output = map();
        var periods = new TreeSet<>(years.keySet());
        periods.add(target);
        if (!period.isBlank()) periods = new TreeSet<>(List.of(period));
        else while (periods.size()>yearsLimit) periods.pollFirst();
        for (String year : periods) {
            var values = map();
            var selected = codes.isEmpty() ? (detailed ? years.getOrDefault(year,Map.of()).keySet() : CORE) : codes;
            for (String code : selected) {
                var label = obj(CATALOG.get(code)).getOrDefault("field_name",code);
                values.put(code,Arrays.asList(label, amount(year,code), status(year,code)));
            }
            var metrics = map();
            if (codes.isEmpty()) obj(obj(calculated.get(year)).get("指标")).forEach((name, data) -> {
                if (detailed || Set.of("毛利率","净利率","资产负债率","净现比","偿债备付率（DSCR）").contains(name)) {
                    var m = obj(data);
                    metrics.put(name,Arrays.asList(m.get("value"),m.get("unit"),m.get("status")));
                }
            });
            var growth = map();
            for (String code : List.of("SY02","SY30","XJ25"))
                if (values.containsKey(code) && year.matches("[0-9]{4}")) growth.put(code,growth(year,code));
            output.put(year,map("净利率与净现比口径",amount(year,"SY31")!=null ? "归母净利润 SY31"
                    : amount(year,"SY30")!=null ? "净利润 SY30" : "不可计算","科目",values,"同比",growth,"指标",metrics,"报表口径",bases.getOrDefault(year,Set.of())));
        }
        return map("目标年度",target,"可用报表年度",years.keySet(),"口径列",List.of("范围","币种","截止日期"),
                "科目列",List.of("名称","金额","状态"),"指标列",List.of("计算值","单位","状态"),
                "说明","年度报表。zero 为真实零值，null 为空值，missing 为未取得，conflict 须复核。摘要未列出的科目可按代码查询。","年度",output);
    }
}
