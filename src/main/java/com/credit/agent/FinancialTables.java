package com.credit.agent;

import com.credit.data.FinancialFacts;
import com.credit.report.Reports;
import java.math.BigDecimal;
import java.util.*;
import static com.credit.support.Support.*;

/** 金额取自已消除冲突的科目，派生值直接使用指标引擎。 */
final class FinancialTables {
    private FinancialTables() {}

    static Map<String,Object> checks(Toolbox box) {
        var result=map();
        var facts=box.facts();
        for (String year:Reports.years(facts.calculated(),box.request.period())) {
            BigDecimal balance=difference(facts,year,"ZCFZ38","ZCFZ69","ZCFZ79");
            BigDecimal income=difference(facts,year,"SY28","SY29","SY30");
            BigDecimal cash=difference(facts,year,"XJ25","XJ32");
            BigDecimal surplus=difference(facts,year,"XJ25","XJ32","ANNEX07");
            result.put(year,map("资产减负债及权益差额（元）",balance,"利润总额减所得税及净利润差额（元）",income,
                    "自由现金流（元）",cash,"扣除资本开支及本息后的余额（元）",surplus));
        }
        return result;
    }

    static String reconcileCashFlow(Toolbox box,String draft) {
        String year=box.request.period();
        var cash=box.facts().amount(year,"XJ25");
        var capex=box.facts().amount(year,"XJ32");
        if (cash==null || capex==null) return draft;
        var lines=draft.split("\\n",-1);
        for (int i=0;i<lines.length;i++) {
            var line=lines[i].replace("**","").strip();
            if (!line.matches("^(?:[-*] )?自由现金流[：:].*") || has("预测|情景|假设|上年|去年|同比|前期",line)
                    || has("(?:19|20)\\d{2}年",line.replace(year+"年",""))) continue;
            var balance=difference(box.facts(),year,"XJ25","XJ32","ANNEX07");
            if (!has("复核[：:]|[？?]|=",line)) continue;
            lines[i]="- **自由现金流**："+year+"年经营现金流净额"+wan(cash)+"，资本开支"+wan(capex)
                    +"，自由现金流"+wan(cash.subtract(capex))+"。"
                    +(balance==null?"":"扣除偿还债务本息付现后"+(balance.signum()<0?"缺口":"结余")+wan(balance.abs())+"。");
        }
        return String.join("\n",lines);
    }
    private static String wan(BigDecimal value) {
        return value.movePointLeft(4).stripTrailingZeros().toPlainString()+"万元";
    }

    private static BigDecimal difference(FinancialFacts facts,String year,String first,String... rest) {
        BigDecimal value=facts.amount(year,first);
        for (String code:rest) {
            var item=facts.amount(year,code);
            if (value==null || item==null) return null;
            value=value.subtract(item);
        }
        return value;
    }

    private static String cell(Toolbox box,String year,String label) {
        var facts=box.facts();
        var raw=obj(Skills.CONTRACTS.get("RAW_FIELDS"));
        if (raw.containsKey(label) || label.equals("自由现金流")) {
            var value=raw.containsKey(label)?facts.amount(year,str(raw.get(label))):difference(facts,year,"XJ25","XJ32");
            return value==null?"未提供":String.format(Locale.ROOT,"%.2f元",value);
        }
        var name=str(obj(Skills.CONTRACTS.get("METRICS")).getOrDefault(label,label));
        var metrics=obj(obj(box.calculated.get(year)).get("指标"));
        if (!metrics.containsKey(name)) return "";
        var metric=obj(metrics.get(name));
        if (!(metric.get("value") instanceof Number n)) return "不可计算";
        var unit=str(metric.get("unit"));
        if (arr(Skills.CONTRACTS.get("PERCENT_INDICATORS")).contains(name))
            return String.format(Locale.ROOT,"%.2f%%",n.doubleValue()*100);
        return String.format(Locale.ROOT,"%.2f",n.doubleValue())+(Set.of("倍","天","次").contains(unit)?unit:"");
    }

    // Only backfill missing cells in explicitly dated annual tables. Keep contradictory numbers for validation.
    static String fill(Toolbox box,String draft) {
        if (!box.hasFinancialData()) return draft;
        var years=Reports.years(box.calculated,box.request.period());
        var lines=draft.split("\\n",-1);
        var columns=new HashMap<Integer,String>();
        for (int i=0;i<lines.length;i++) {
            if (!lines[i].strip().startsWith("|")) { columns.clear(); continue; }
            String[] cells=lines[i].split("\\|",-1);
            if (cells.length<4) continue;
            if (cells[2].strip().matches("\\d{4}年")) {
                columns.clear();
                for(int j=2;j<cells.length-1;j++)
                    if(years.contains(cells[j].strip().replace("年","")) && cells[j].strip().matches("\\d{4}年"))
                        columns.put(j,cells[j].strip().substring(0,4));
                continue;
            }
            String label=cells[1].replace("**","").strip();
            for(var col:columns.entrySet()) {
                int j=col.getKey();
                if (j>=cells.length-1 || !cells[j].strip().matches("|未提供|待核实|暂无数据")) continue;
                String value=cell(box,col.getValue(),label);
                if (!value.isBlank()) cells[j]=" "+value+" ";
            }
            lines[i]=String.join("|",cells);
        }
        return String.join("\n",lines);
    }

    static String template(Toolbox box,List<String> periods) {
        var years=Reports.years(box.calculated,box.request.period());
        String template=Reports.skeleton(periods);
        if (years.isEmpty() || !years.equals(periods.stream().distinct().sorted().skip(Math.max(0,periods.size()-3)).toList())) return template;
        var lines=template.split("\\n",-1);
        boolean annual=false;
        for (int i=0;i<lines.length;i++) {
            String line=lines[i].strip();
            if (!line.startsWith("|")) { annual=false; continue; }
            var cells=line.split("\\|",-1);
            if (cells.length<years.size()+3) continue;
            if (cells[2].strip().equals(years.get(0)+"年")) { annual=true; continue; }
            if (!annual) continue;
            String label=cells[1].replace("**","").strip();
            if (cell(box,years.get(0),label).isEmpty()) continue;
            var row=new ArrayList<>(Arrays.asList(cells));
            for (int j=0;j<years.size();j++) row.set(j+2," "+cell(box,years.get(j),label)+" ");
            for (int j=years.size();j<3 && row.get(years.size()+2).isBlank();j++) row.remove(years.size()+2);
            lines[i]=String.join("|",row);
        }
        return String.join("\n",lines);
    }
}
