package com.credit.guard;

import com.credit.data.FinancialFacts;
import com.credit.report.Reports;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** Check explicit annual observations against the same calculations supplied to the writer. */
public final class MetricConsistency {
    private MetricConsistency() {}
    private static final String DSCR = "偿债备付率（DSCR）";
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})年(?:度)?");
    private static final Pattern RATE = Pattern.compile("(净利率|净现比|偿债备付率(?:[（(]DSCR[)）])?|DSCR)(?:为|是|仅为|约为|约|=|：|:|≈)?\\s*(-?\\d+(?:\\.\\d+)?)\\s*([%％倍]?)");
    private static final Pattern SERIES=Pattern.compile(
            "\\s*(?:→|->|⇒|至|到|升至|降至|增至|上升至|下降至|[-~～—–－])\\s*(-?\\d+(?:\\.\\d+)?)\\s*([%％倍]?)");
    private static final Pattern PERIOD=Pattern.compile("((?:19|20)\\d{2})年?\\s*(?:至|到|[-~～—–－])\\s*((?:19|20)\\d{2})年?");
    private static final Pattern VALUE = Pattern.compile("(-?\\d+(?:\\.\\d+)?)\\s*([%％倍]?)");
    private static final Pattern SCENARIO = Pattern.compile("假设|情景|压力测试|预计|预测|目标|行业|模拟测算|若|收入仅?下降|连续|上年|去年|同期|季度|半年|同比增|同比降|环比增|环比降");
    private static final Pattern THRESHOLD = Pattern.compile("收入下降[^。]*?(?:才|即导致|将导致)DSCR低于(\\d+(?:\\.\\d+)?)");
    private static final Pattern PROFIT = Pattern.compile("(?<!归母)净利润(?:为|是|：|:)?\\s*([\\d,]+(?:\\.\\d+)?)(亿元|万元|元)");

    private static BigDecimal metric(FinancialFacts facts,String year,String name) {
        var metrics = obj(obj(facts.calculated().get(year)).get("指标"));
        Object value = obj(metrics.get(name)).get("value");
        return value instanceof Number ? new BigDecimal(value.toString()) : null;
    }

    private static void compare(FinancialFacts facts,String year,String name,String value,String unit,Set<String> errors) {
        if (name.contains("DSCR") || name.equals("偿债备付率")) name=DSCR;
        if (!Set.of("净利率","净现比",DSCR).contains(name)) return;
        BigDecimal expected=metric(facts,year,name);
        if (expected==null) return;
        boolean percent = unit.equals("%") || unit.equals("％");
        if (percent) expected=expected.movePointRight(2);
        var displayed=new BigDecimal(value);
        if (expected.setScale(displayed.scale(),RoundingMode.HALF_UP).compareTo(displayed)!=0)
            errors.add(year+"年"+name+"与核算结果不符，应核对"+expected.stripTrailingZeros().toPlainString()+(percent?"%":"")
                    + (name.equals(DSCR)?"（经营现金流净额扣减资本开支后除以应还本息）":
                    facts.amount(year,"SY31")!=null?"（归母净利润口径）":"（净利润口径）"));
    }

    private static final Pattern MONEY=Pattern.compile("(自由现金流|经营(?:活动)?现金流(?:量)?(?:净额)?|资本开支|偿债资金缺口|营业收入|应收账款(?:余额)?|存货余额|归母净利润|货币资金|总负债|短期借款)\\h*(?:为|约为|约|是|达|[:：=])?\\h*([-+]?\\d[\\d,]*(?:\\.\\d+)?)\\h*(亿元|万元|元|万(?![元吨人件台]))");
    private static BigDecimal amount(FinancialFacts facts,String year,String label) {
        if (label.startsWith("经营") && label.contains("现金流")) return facts.amount(year,"XJ25");
        if (label.equals("自由现金流") || label.equals("偿债资金缺口")) {
            var cash=facts.amount(year,"XJ25");
            var capex=facts.amount(year,"XJ32");
            if (cash==null || capex==null) return null;
            if (label.equals("自由现金流")) return cash.subtract(capex);
            var service=facts.amount(year,"ANNEX07");
            return service==null?null:service.subtract(cash.subtract(capex)).max(BigDecimal.ZERO);
        }
        String code=switch(label) {
            case "资本开支"->"XJ32"; case "营业收入"->"SY02"; case "应收账款","应收账款余额"->"ZCFZ06";
            case "存货余额"->"ZCFZ15"; case "归母净利润"->"SY31"; case "货币资金"->"ZCFZ01";
            case "总负债"->"ZCFZ69"; case "短期借款"->"ZCFZ39"; default->"";
        };
        return code.isEmpty()?null:facts.amount(year,code);
    }

    private static void amounts(FinancialFacts facts,String year,String text,Set<String> errors) {
        var m=MONEY.matcher(text);
        while (m.find()) {
            String label=m.group(1);
            BigDecimal expected=amount(facts,year,label);
            if (expected==null) {
                errors.add(year+"年"+label+"缺少可核算科目，不可填写确定金额");
                continue;
            }
            var shown=new BigDecimal(m.group(2).replace(",",""));
            int scale=switch(m.group(3)){case "亿元"->8; case "万","万元"->4; default->0;};
            if (expected.movePointLeft(scale).setScale(shown.scale(),RoundingMode.HALF_UP).compareTo(shown)!=0)
                errors.add(year+"年"+label+"应为"+expected.stripTrailingZeros().toPlainString()+"元，请核对单位并删除冲突数值");
        }
    }

    public static List<String> check(FinancialFacts facts,String target,String markdown) {
        var errors=new LinkedHashSet<String>();
        for (var table:Reports.tables(markdown)) {
            if (table.size()<2) continue;
            var header=table.get(0);
            for (var row:table.subList(1,table.size())) {
                if (row.isEmpty()) continue;
                for (int i=1;i<Math.min(row.size(),header.size());i++) {
                    if (!header.get(i).matches("\\d{4}(?:年度?)?")) continue;
                    amounts(facts,header.get(i).substring(0,4),(row.get(0)+row.get(i)).replace("**",""),errors);
                    var value=VALUE.matcher(row.get(i));
                    if (value.matches()) compare(facts,header.get(i).substring(0,4),row.get(0),value.group(1),value.group(2),errors);
                }
            }
        }
        for (String line:markdown.replace("**","").split("[。\\n；;]|[，,](?=\\h*(?:而|其中)?(?:19|20)\\d{2}年)")) {
            if (line.stripLeading().startsWith("|")) continue;
            if (!has("假设|情景|预计|预测|若|目标值",line) && !PERIOD.matcher(line).find()) {
                var dates=YEAR.matcher(line);
                int pos=0;
                String selected=target;
                while (dates.find()) {
                    amounts(facts,selected,line.substring(pos,dates.start()),errors);
                    selected=dates.group(1);
                    pos=dates.end();
                }
                amounts(facts,selected,line.substring(pos),errors);
            }
            if (line.contains("收入下降") && line.contains("DSCR")) {
                var baseline=metric(facts,target,DSCR);
                var threshold=THRESHOLD.matcher(line);
                if (baseline!=null && threshold.find() && baseline.compareTo(new BigDecimal(threshold.group(1)))<0)
                    errors.add("基准DSCR已低于"+threshold.group(1)+"，不可把收入下降描述为首次突破该阈值");
                var rates=RATE.matcher(line);
                while (baseline!=null && rates.find()) {
                    if (!rates.group(1).contains("DSCR") || !rates.group(3).equals("倍")) continue;
                    if (new BigDecimal(rates.group(2)).compareTo(baseline)>0
                            && !has("资本开支|还本付息|应还本息|经营现金流|现金流转换",line))
                        errors.add("收入下降情景的DSCR高于基准"+baseline+"倍，须说明现金流、资本开支及应还本息假设并复算，无法核实请删除情景数值");
                }
            }
            if (SCENARIO.matcher(line).find()) continue;
            var period=PERIOD.matcher(line);
            if (period.find()) {
                var rangeRate=RATE.matcher(line);
                while (rangeRate.find()) {
                    var tail=SERIES.matcher(line).region(rangeRate.end(),line.length());
                    if (!tail.lookingAt() || !has("→|->|⇒|升至|降至|增至",tail.group())) continue;
                    String unit=rangeRate.group(3).isEmpty()?tail.group(2):rangeRate.group(3);
                    compare(facts,period.group(1),rangeRate.group(1),rangeRate.group(2),unit,errors);
                    var values=new ArrayList<String[]>();
                    do {
                        values.add(new String[]{tail.group(1),tail.group(2)});
                        tail.region(tail.end(),line.length());
                    } while (tail.lookingAt());
                    int first=Integer.parseInt(period.group(1)),last=Integer.parseInt(period.group(2));
                    for (int i=0;i<values.size();i++) {
                        // Intermediate points have an unambiguous year only for a complete annual series.
                        boolean endpoint=i==values.size()-1;
                        if (!endpoint && values.size()!=last-first) continue;
                        String[] value=values.get(i);
                        compare(facts,endpoint?period.group(2):String.valueOf(first+i+1),rangeRate.group(1),
                                value[0],value[1].isEmpty()?unit:value[1],errors);
                    }
                }
                continue;
            }
            var date=YEAR.matcher(line);
            String year=date.find()?date.group(1):target;
            if (date.find()) {
                // Multiple explicit annual observations must be checked against their own years.
                date.reset();
                int start=-1;
                while (date.find()) {
                    if (start>=0) observations(facts,year,line.substring(start,date.start()),errors);
                    year=date.group(1);
                    start=date.end();
                }
                observations(facts,year,line.substring(start),errors);
                continue;
            }
            var profit=PROFIT.matcher(line);
            var parent=facts.amount(year,"SY31");
            if (parent!=null && profit.find() && !line.contains("归母") && has("净利率|净现比",line)) {
                int scale=switch(profit.group(2)){case "万元" -> 4; case "亿元" -> 8; default -> 0;};
                var amount=new BigDecimal(profit.group(1).replace(",",""));
                if (parent.movePointLeft(scale).setScale(amount.scale(),RoundingMode.HALF_UP).compareTo(amount)!=0)
                    errors.add(year+"年净利润与比率口径混用，请区分净利润和归母净利润，并注明净利率、净现比采用归母净利润"+parent.toPlainString()+"元");
            }
            observations(facts,year,line,errors);
        }
        return List.copyOf(errors);
    }

    private static void observations(FinancialFacts facts,String year,String line,Set<String> errors) {
        var rates=RATE.matcher(line);
        while (rates.find()) {
            // Unanchored trends and intervals are not point observations.
            if (SERIES.matcher(line).region(rates.end(),line.length()).lookingAt()) continue;
            if (rates.group(3).isEmpty() && rates.group(1).equals("净利率")) continue;
            compare(facts,year,rates.group(1),rates.group(2),rates.group(3),errors);
        }
    }
}
