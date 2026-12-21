package com.credit.report;

import com.credit.data.FinancialFacts;
import java.math.BigDecimal;
import java.util.*;
import static com.credit.support.Support.*;

/** Versioned policy. Calculations only consume reconciled annual data, never numbers from prose. */
public final class RiskLibrary {
    private RiskLibrary() {}
    private static final String SOURCE=resource("rules/risk-library.json");
    public static final String HASH=sha(SOURCE);
    public record Rule(String code,String title,String condition,String basis,String method,String severity,
                       int years,List<String> fields,BigDecimal percent,List<String> steps) {}
    public static final List<Rule> RULES=load(obj(parse(SOURCE)));
    public static List<Rule> load(Map<String,Object> config) {
        var catalog=obj(parse(resource("financial-field-catalog.json")));
        var ids=new HashSet<String>();
        var result=new ArrayList<Rule>();
        if (!Integer.valueOf(1).equals(config.get("version")) || arr(config.get("rules")).isEmpty())
            throw new IllegalArgumentException("风险规则版本无效或规则为空");
        for (Object item:arr(config.get("rules"))) {
            var r=obj(item);
            String code=str(r.get("code")),method=str(r.get("method")),condition=str(r.get("condition"));
            var keys=new HashSet<>(List.of("code","title","condition","basis","method","severity"));
            if (!code.matches("[A-Z][A-Z0-9_]*") || !ids.add(code) || keys.stream().anyMatch(k->!(r.get(k) instanceof String s)||s.isBlank()))
                throw new IllegalArgumentException("风险规则编号重复或缺少必要字段："+code);
            keys.add("evidence_steps");
            var steps=arr(r.get("evidence_steps")).stream().map(Object::toString).toList();
            if (!(r.get("evidence_steps") instanceof List<?>) || steps.isEmpty()!=method.equals("negative_and_rising")
                    || new HashSet<>(steps).size()!=steps.size())
                throw new IllegalArgumentException("风险规则须明确证据步骤："+code);
            var fields=new ArrayList<String>();
            int years=1;
            BigDecimal percent=BigDecimal.ZERO;
            switch(method) {
                case "semantic" -> {}
                case "negative_and_rising" -> {
                    keys.addAll(List.of("negative","sum","years"));
                    if (!(r.get("years") instanceof Integer n) || n<2 || n>20 || arr(r.get("sum")).isEmpty())
                        throw new IllegalArgumentException("风险规则期间或求和科目错误："+code);
                    years=n;
                    fields.add(str(r.get("negative")));
                    for(Object field:arr(r.get("sum"))) fields.add(str(field));
                    condition=condition.replace("{years}",Integer.toString(years));
                }
                case "ratio_and_semantic" -> {
                    keys.addAll(List.of("numerator","denominator","loan","threshold_percent"));
                    if (!(r.get("threshold_percent") instanceof Number num) || num.doubleValue()<0)
                        throw new IllegalArgumentException("风险比例阈值无效："+code);
                    percent=new BigDecimal(num.toString());
                    for(String field:List.of("numerator","denominator","loan"))fields.add(str(r.get(field)));
                    condition=condition.replace("{threshold_percent}",percent.toPlainString());
                }
                default -> throw new IllegalArgumentException("未知风险规则方法："+method);
            }
            if(!keys.equals(r.keySet()) || !catalog.keySet().containsAll(fields) || new HashSet<>(fields).size()!=fields.size()
                    || condition.contains("{")) throw new IllegalArgumentException("风险规则参数或科目无效："+code);
            result.add(new Rule(code,str(r.get("title")),condition,str(r.get("basis")),method,str(r.get("severity")),
                    years,List.copyOf(fields),percent,steps));
        }
        return List.copyOf(result);
    }

    public static void check(List<Node> nodes) {
        if(nodes.stream().filter(n->n.strategy().riskReview()).count()!=1)
            throw new IllegalArgumentException("工作流需指定一个 risk_review 来源");
        Node source=nodes.stream().filter(n->n.strategy().riskReview()).findFirst().orElseThrow();
        var ids=com.credit.agent.Skills.steps(source).stream().map(com.credit.agent.Skills.Step::id).toList();
        for(var rule:RULES) if(!ids.containsAll(rule.steps()))throw new IllegalArgumentException("风险规则证据步骤不存在："+rule.code());
        if(nodes.stream().filter(n->n.strategy().financial()).count()>1)
            throw new IllegalArgumentException("财务取数来源不唯一");
    }

    public static String instructions(){
        var sb=new StringBuilder("\n本次红线口径以以下规则库为准。步骤仅检查本步涉及的事项。最终报告逐项输出表格：编号、核查结果、依据。"
                +"依据须写明本次取得的具体事实，缺资料写待核实，不得照抄规则作为依据。\n");
        for (var r:RULES) sb.append(r.code()).append(" ").append(r.condition()).append("，核查材料：").append(r.basis()).append("\n");
        return sb.toString();
    }

    /** Store only the policy inputs, so a single-agent rerun can reuse the original scope. */
    public static Map<String,Object> snapshot(FinancialFacts facts,String period) {
        var data=map();
        if(!period.matches("[0-9]{4}"))return data;
        int end=Integer.parseInt(period);
        for (Rule rule:RULES) {
            if(rule.fields().isEmpty())continue;
            int start=end-rule.years()+1;
            if(!facts.comparable(start,end)) continue;
            for(int y=start;y<=end;y++) for(String field:rule.fields()) {
                var value=facts.amount(""+y,field);
                if(value!=null)data.put(y+"/"+field,value.toPlainString());
            }
            data.put(rule.code()+"/comparable",true);
        }
        return map("period",period,"policy",HASH,"values",data);
    }

    public record Calculation(String status,String reason,List<String> evidence,List<String> missing) {}
    public static Calculation calculate(Rule rule,Map<String,Object> snapshot,String period) {
        var evidence=new ArrayList<String>();
        var missing=new ArrayList<String>();
        if(rule.fields().isEmpty())return new Calculation("semantic","",evidence,missing);
        if(!HASH.equals(snapshot.get("policy")) || !period.equals(snapshot.get("period")) || !period.matches("[0-9]{4}"))
            return new Calculation("pending","缺少本期可复核的财务快照",evidence,List.of(rule.basis()));
        var data=obj(snapshot.get("values"));
        int end=Integer.parseInt(period);
        if(!Boolean.TRUE.equals(data.get(rule.code()+"/comparable"))) missing.add("完整且口径一致的年度报表");
        var rows=new ArrayList<List<BigDecimal>>();
        for(int y=end-rule.years()+1;y<=end;y++) {
            var row=new ArrayList<BigDecimal>();
            for(String field:rule.fields()){
                String ref=y+"/"+field;
                try {
                    var value=new BigDecimal(str(data.get(ref)));
                    row.add(value);
                    evidence.add(ref+" = "+value.toPlainString());
                } catch(NumberFormatException invalid){missing.add(ref);}
            }
            rows.add(row);
        }
        if(!missing.isEmpty())return new Calculation("pending","缺少或冲突的证据："+String.join("、",missing),evidence,missing);
        if(rule.method().equals("negative_and_rising")) {
            BigDecimal previous=null;
            boolean hit=true;
            for(var row:rows){
                var sum=row.stream().skip(1).reduce(BigDecimal.ZERO,BigDecimal::add);
                hit &= row.get(0).signum()<0 && (previous==null || sum.compareTo(previous)>0);
                previous=sum;
            }
            return new Calculation(hit?"triggered":"clear","逐年核算经营现金流及有息负债合计，"+(hit?"满足":"未满足")+"连续年度条件。",evidence,missing);
        }
        var row=rows.get(0);
        if(row.get(1).signum()<=0 || row.get(0).signum()<0 || row.get(2).signum()<0)
            return new Calculation("pending","金额或分母异常，须核对报表。",evidence,List.of("有效金额"));
        boolean pass=row.get(0).movePointRight(2).compareTo(row.get(1).multiply(rule.percent()))>0 && row.get(2).signum()>0;
        return new Calculation(pass?"semantic":"clear",pass?"比例条件成立，仍须核实短期借款是否大额。":"未满足比例或短期借款条件。",evidence,missing);
    }
}
