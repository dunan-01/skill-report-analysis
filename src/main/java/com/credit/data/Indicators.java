package com.credit.data;
import com.credit.support.Support;
import static com.credit.support.Support.arr;
import static com.credit.support.Support.map;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.resource;
import static com.credit.support.Support.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.DoubleSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 财务指标计算引擎。按会计科目字段代码计算 22 项核心指标，定义在 indicator-specs.json */
public final class Indicators {

    /** 将对象转为 Double，转换失败返回 null */
    public static Double num(Object x) {
        try {
            return x != null ? Double.valueOf(str(x)) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Double div(Double a, Double b) {
        if (a == null || b == null || b == 0.0) {
            return null;
        }
        return a / b;
    }

    public static Double sum(Double... xs) {
        double s = 0.0;
        for (var x : xs) {
            if (x == null) {
                return null;
            }
            s += x;
        }
        return s;
    }

    public static Double mul(Double... xs) {
        double p = 1.0;
        for (var x : xs) {
            if (x == null) {
                return null;
            }
            p *= x;
        }
        return p;
    }

    public static Double minus(Double a, Double b) {
        if (a == null || b == null) {
            return null;
        }
        return a - b;
    }

    public static Double avg(Double a, Double b) {
        return div(sum(a, b), 2.0);
    }

    public static Map<String, Object> calculate(List<Object> rows) {
        return new FinancialFacts(rows, "9999").calculated();
    }

    public static Map<String,Object> calculateAnnual(Map<String,Map<String,Object>> periodFields) {
        var result = map();

        for (var entry : periodFields.entrySet()) {
            var fields = entry.getValue();

            Double sy02 = (Double) fields.get("SY02");
            Double sy07 = (Double) fields.get("SY07");
            Double sy16 = (Double) fields.get("SY16");
            Double sy17 = (Double) fields.get("SY17");
            Double sy17_1 = (Double) fields.get("SY17_1");
            Double sy18 = (Double) fields.get("SY18");

            Double coreProfit = minus(minus(minus(minus(minus(sy02, sy07), sy16), sy17), sy17_1), sy18);

            Double sy31 = (Double) fields.get("SY31");
            Double sy30 = (Double) fields.get("SY30");
            Double netProfit = sy31 != null ? sy31 : sy30;
            String netNote = sy31 != null ? "采用归母净利润 SY31" : "SY31缺失，回退净利润SY30；口径已降级";

            Double avgEquity = avg((Double) fields.get("ANNEX13"), (Double) fields.get("ZCFZ79"));
            Double avgAssets = avg((Double) fields.get("ANNEX12"), (Double) fields.get("ZCFZ38"));

            Double ebit = sum((Double) fields.get("SY28"), (Double) fields.get("SY18_1"));

            Double taxRate = div((Double) fields.get("SY29"), (Double) fields.get("SY28"));

            Double nopat;
            if (fields.get("SY28") != null && (Double) fields.get("SY28") > 0.0) {
                nopat = mul(ebit, minus(1.0, taxRate));
            } else {
                nopat = null;
            }

            Double interestDebt = sum(
                    (Double) fields.get("ZCFZ39"),
                    (Double) fields.get("ZCFZ61"),
                    (Double) fields.get("ZCFZ62"),
                    (Double) fields.get("ZCFZ62_12")
            );

            Double investedCapital = minus(sum(interestDebt, (Double) fields.get("ZCFZ79")), (Double) fields.get("ZCFZ01"));

            Double netProfitMargin = div(netProfit, sy02);
            Double assetTurnover = div(sy02, avgAssets);
            Double equityMultiplier = div(avgAssets, avgEquity);

            Double roeDirect = div(netProfit, avgEquity);
            Double roa = div(netProfit, avgAssets);

            Double[] values = {
                    div(minus(sy02, sy07), sy02),          // 0: 毛利率
                    div(coreProfit, sy02),                  // 1: 核心利润率
                    netProfitMargin,                        // 2: 净利率
                    div(netProfit, avgEquity),              // 3: ROE
                    div(netProfit, avgAssets),              // 4: ROA
                    div(nopat, investedCapital),            // 5: ROIC
                    div((Double) fields.get("XJ01"), sy02), // 6: 收现比
                    div((Double) fields.get("XJ25"), netProfit), // 7: 净现比
                    div(coreProfit, (Double) fields.get("SY28")), // 8: 核心利润占比
                    div((Double) fields.get("ZCFZ69"), (Double) fields.get("ZCFZ38")), // 9: 资产负债率
                    div(interestDebt, (Double) fields.get("ZCFZ38")), // 10: 有息负债率
                    div((Double) fields.get("ZCFZ18"), (Double) fields.get("ZCFZ60")), // 11: 流动比率
                    div(minus((Double) fields.get("ZCFZ18"), (Double) fields.get("ZCFZ15")), (Double) fields.get("ZCFZ60")), // 12: 速动比率
                    div(ebit, (Double) fields.get("SY18_1")), // 13: 利息保障倍数
                    div(365.0, div(sy02, avg((Double) fields.get("ANNEX09"), (Double) fields.get("ZCFZ06")))), // 14: 应收账款周转天数
                    div(365.0, div(sy07, avg((Double) fields.get("ANNEX08"), (Double) fields.get("ZCFZ15")))), // 15: 存货周转天数
                    assetTurnover,                          // 16: 总资产周转率
                    mul(netProfitMargin, assetTurnover, equityMultiplier), // 17: 经典三因素杜邦ROE
                    mul(
                            div(netProfit, (Double) fields.get("SY28")),
                            div((Double) fields.get("SY28"), ebit),
                            div(ebit, sy02),
                            assetTurnover,
                            equityMultiplier
                    ),                                      // 18: 五因素杜邦ROE
                    div(minus((Double) fields.get("XJ25"), (Double) fields.get("XJ32")), (Double) fields.get("ANNEX07")), // 19: DSCR
                    div(interestDebt, sum(ebit, (Double) fields.get("CF34"), (Double) fields.get("CF35"), (Double) fields.get("CF36"))), // 20: 有息负债/EBITDA
                    null                                    // 21: 关联资金占用率
            };

            var specs = arr(parse(resource("indicator-specs.json")));

            var indicators = map();

            for (int i = 0; i < specs.size(); i++) {
                var spec = obj(specs.get(i));
                Double v = values[i];

                String note = spec.get("note") != null
                        ? str(spec.get("note")).replace("${net_note}", netNote)
                                .replace("${roe_note}", netNote + "；映射表未提供扣非归母净利润字段，因此不是扣非ROE")
                        : null;

                indicators.put(str(spec.get("name")), map(
                        "value", v != null ? round(v, 6) : null,
                        "unit", spec.get("unit"),
                        "formula", spec.get("formula"),
                        "source_field_codes", spec.get("codes"),
                        "status", v != null ? "available" : "unavailable",
                        "missing_fields", v != null ? List.of() : arr(spec.get("codes")).stream()
                                .filter(code -> fields.get(str(code)) == null).toList(),
                        "note", note
                ));
            }

            result.put(entry.getKey(), map(
                    "report_period", entry.getKey(),
                    "raw_fields", fields,
                    "指标", indicators
            ));
        }

        return result;
    }

    public static double round(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }
}
