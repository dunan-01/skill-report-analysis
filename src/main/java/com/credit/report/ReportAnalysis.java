package com.credit.report;

import com.credit.agent.Toolbox;
import com.credit.data.BusinessFacts;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** Independent observations from acquired fields, never from a rejected draft. */
final class ReportAnalysis {
    private static final Pattern GAP=Pattern.compile("待核实|待补充|无法(?:判断|确认|确定|分析|评估|核实)|资料不足|未提供|暂无数据");
    // 恢复稿中由系统插入的隔离占位说明不是模型留下的分析缺口，有效性统计时排除。
    private static final Pattern SALVAGE_NOTE=Pattern.compile(
            "^>\\h*(?:本段依据尚待核实，相关结论暂不采用。?|核查说明：已隔离\\h*\\d+\\h*处待复核内容.*)$");
    private static final Map<String,Object> QUALITY=obj(parse(resource("rules/report-quality.json")));
    static void checkConfig() {
        for (String key:obj(parse(resource("rules/analysis-phases.json"))).keySet()) {
            var rule=obj(QUALITY.get(key));
            for (String field:List.of("min_gaps","gaps_per_observation"))
                if (!(rule.get(field) instanceof Integer n) || n<1)
                    throw new IllegalArgumentException("report-quality.json "+key+"."+field+" 应为正整数");
        }
    }
    private final int minGaps,gapsPerObservation;
    private final List<String> rows=new ArrayList<>();
    private final boolean equity, available, due, verification, direct;
    private final List<String> owners, related;

    private static String clean(Object value) {
        return str(value).replaceAll("[\\p{Cntrl}|<>\\x60*\\[\\]\\\\]"," ").strip();
    }
    private static List<String> names(Map<String,Object> data,String field) {
        return arr(data.get(field)).stream().filter(String.class::isInstance).map(ReportAnalysis::clean)
                .filter(v->!v.isBlank()).distinct().toList();
    }
    private static String sample(List<String> names) {
        return String.join("、",names.stream().limit(8).toList())+(names.size()>8?"等"+names.size()+"个名称":"");
    }
    private void row(String subject,String fact,String implication) {
        rows.add("| "+subject+" | "+fact+" | "+implication+" |");
    }
    ReportAnalysis(Toolbox box,Set<String> endpoints) {
        var rule=obj(QUALITY.get(box.node.key()));
        minGaps=(int)rule.getOrDefault("min_gaps",12);
        gapsPerObservation=(int)rule.getOrDefault("gaps_per_observation",4);
        direct=box.node.strategy().direct();
        verification=box.node.key().equals("verification");
        due=box.node.strategy().riskReview();
        equity=box.node.strategy().validation().contains("check_equity");
        Map<String,Object> data=box.payload==null?map():box.payload;
        var business=endpoints.contains("element_business")?BusinessFacts.fields(data,"element_business"):map();
        var graph=endpoints.contains("element_graph")?BusinessFacts.fields(data,"element_graph"):map();
        owners=names(business,"all_sh_names");
        related=names(graph,"rel_ent_names");
        if (equity || box.node.strategy().related() || box.node.strategy().riskReview()) {
            if (!owners.isEmpty()) row("股东名单",sample(owners),"可逐户核对出资关系，不能单凭排列顺序推断持股比例。");
            if ("available".equals(BusinessFacts.status(business,"top1_sh_name"))) {
                String largest=clean(business.get("top1_sh_name"));
                boolean corporate=names(business,"sh_ent_names").contains(largest);
                row("最大股东",largest+(corporate?"（企业股东）":""),
                        (corporate?"应继续穿透该企业的出资人。":"")+"最大股东身份不能单独证明实际控制权，还需核对表决权和一致行动安排。");
            }
            graphRows(graph,"shareHoldLt20List","股东穿透","股东侧线索用于向上追查控制链。");
            graphRows(graph,"investLt20List","对外投资","投资侧线索不能反推该企业持有调查对象的股权。");
            if (!related.isEmpty()) row("关联企业线索",sample(related),"逐一与交易对手和担保清单交叉核对。名称关联不能证明已发生关联交易。");
            var pledge=business.get("rec_24mon_stock_pawn_counts");
            var freeze=business.get("rec_24mon_shares_frost_counts");
            if (pledge instanceof Number && freeze instanceof Number)
                row("近24个月股权记录","出质"+pledge+"次，冻结"+freeze+"次",
                        "记录次数反映期间内的登记情况，当前受限比例仍需核对存续登记及对应股数。");
        }
        if (box.hasFinancialData() && endpoints.contains("financial_info") && box.request.period().matches("\\d{4}")) {
            String year=box.request.period();
            var facts=box.facts();
            if (facts.growth(year,"SY02").get("值") instanceof BigDecimal growth)
                row("经营规模",year+"年营业收入同比变动"+growth.stripTrailingZeros().toPlainString()+"%",
                        growth.signum()>0?"销售规模扩大，需对照回款判断增长是否转化为现金。":
                        growth.signum()<0?"销售规模收缩，需核对固定成本和还款安排能否同步调整。":"收入与上年持平，盈利变化需结合成本和费用分析。");
            if (box.node.strategy().financial() || due) {
                var income=facts.growth(year,"SY02").get("值");
                var receivable=facts.growth(year,"ZCFZ06").get("值");
                var inventory=facts.growth(year,"ZCFZ15").get("值");
                if (income instanceof BigDecimal sales && receivable instanceof BigDecimal ar && inventory instanceof BigDecimal stock)
                    row("营运资金",year+"年应收账款同比变动"+ar.stripTrailingZeros().toPlainString()+"%，存货同比变动"
                                    +stock.stripTrailingZeros().toPlainString()+"%",
                            ar.compareTo(sales)>0 && stock.compareTo(sales)>0
                                    ?"应收账款和存货增速均高于收入增速，需关注回款周期及备货对现金的占用。"
                                    :"需结合账龄与库龄判断回款和库存变现压力。");
            }
            var cash=facts.amount(year,"XJ25");
            var capex=facts.amount(year,"XJ32");
            var service=facts.amount(year,"ANNEX07");
            if ((due || box.node.strategy().financial()) && cash!=null && capex!=null && service!=null && service.signum()>0) {
                var balance=cash.subtract(capex).subtract(service);
                row("本息覆盖",year+"年经营现金流扣除资本开支和本息后"+(balance.signum()<0?"缺口":"结余")
                        +balance.abs().stripTrailingZeros().toPlainString()+"元",
                        balance.signum()<0?"当年经营净流入扣除资本开支后不足以覆盖本息，需核对存量资金和续贷安排。":"年度合计可覆盖本息，仍需核对月度到期分布。");
            }
            if (cash!=null) row("现金流",year+"年经营活动现金流量净额"+(cash.signum()>0?"为正":cash.signum()<0?"为负":"为零"),
                    cash.signum()>0?"经营活动产生净流入，能否覆盖偿债支出还取决于资本开支和本息到期安排。":"经营活动未产生净流入，需核对资金储备与后续融资安排。");
        }
        if (due && endpoints.contains("invoice_original") && endpoints.contains("pboc_fund_flow")) {
            var invoices=BusinessFacts.fields(data,"invoice_original");
            var flows=BusinessFacts.fields(data,"pboc_fund_flow");
            if (invoices.get("last12MonSalesInvoiceAmountTaxSum") instanceof Number sales
                    && flows.get("last_12mths_in_amt") instanceof Number incoming)
                row("经营交叉验证","近12个月销售开票含税金额"+new BigDecimal(sales.toString()).toPlainString()
                        +"元，账户流入"+new BigDecimal(incoming.toString()).toPlainString()+"元",
                        "流入可能包含融资及账户互转，需按开票期间和交易对手匹配回款，不能据总额认定交易真实。");
            if (invoices.get("last12MonthTop1SaleRate") instanceof Number share && share.doubleValue()>=0 && share.doubleValue()<=1)
                row("客户集中度","近12个月第一大客户销售占比"+new BigDecimal(share.toString()).movePointRight(2).stripTrailingZeros().toPlainString()+"%",
                        "核对该客户账期、订单续签和应收账款余额，评估延迟付款对还本付息的影响。");
        }
        if (rows.isEmpty() && endpoints.contains("fahai_litigation")) {
            var litigation=BusinessFacts.fields(data,"fahai_litigation");
            if (litigation.get("executed_case_count") instanceof Number count)
                row("被执行记录","本次查询范围内记录"+count+"次","需按案号核对执行标的和结案情况，不能据次数判断全部债务履行情况。");
        }
        if (rows.isEmpty() && !owners.isEmpty())
            row("股东名单",sample(owners),"可用于核对交易对手与股东的重合关系，不能仅据名称认定交易性质。");
        available=!rows.isEmpty() || box.skillStepEvents.stream().map(x->obj(x))
                .anyMatch(step->"model_reported".equals(step.get("summary_origin")) && !arr(step.get("evidence_refs")).isEmpty());
    }
    private void graphRows(Map<String,Object> graph,String field,String label,String meaning) {
        for (Object raw:arr(graph.get(field)).stream().limit(8).toList()) {
            var edge=obj(raw);
            if (!(edge.get("entName") instanceof String name) || name.isBlank()) continue;
            String weight=edge.get("weight") instanceof Number value?"，图谱权重 "+value:"";
            row(label,clean(name)+weight,meaning+(weight.isEmpty()?"":"权重不能直接换算为持股比例。"));
        }
    }
    String table() {
        if (rows.isEmpty()) return "";
        return "\n\n## 已取得资料与分析\n\n| 核查事项 | 已知事实 | 分析及核查方向 |\n|---|---|---|\n"+String.join("\n",rows)+"\n";
    }
    String supplement(String body) {
        if (rows.isEmpty() || body.contains("## 已取得资料与分析")) return body;
        boolean shortBody=body.lines().filter(line->!line.isBlank() && !line.startsWith("#")).count()<3;
        boolean absent=equity && ((!owners.isEmpty() && owners.stream().noneMatch(body::contains))
                || (!related.isEmpty() && related.stream().noneMatch(body::contains)));
        return shortBody || absent || issues(body).stream().anyMatch(s->s.startsWith("已有资料未得到充分分析")) ? body+table() : body;
    }

    static boolean contradictsRedline(String text) { return has("(?:未触发红线|红线.{0,12}未触发|无红线风险)[^。\\n]{0,65}(?:无法|不能|未能|尚未)(?:执行|完成|进行)?(?:真实)?(?:红线)?(?:核查|核实|判断|评估)",text); }

    List<String> issues(String body) {
        var issues=new ArrayList<String>();
        String text=body.replace("**","");
        if (contradictsRedline(text))
            issues.add("无法核查的红线应列待核实，不能同时认定未触发。请保留有证据的独立风险发现。");
        if (direct) {
            String main=text.split("(?m)^## 已取得资料与分析",2)[0];
            boolean substantive=main.lines().map(String::strip).filter(l->!l.startsWith("#") && !l.startsWith(">"))
                    .anyMatch(l->l.length()>=12 && has("核对|核查|补充|建议|影响|增长|下降|风险|控制权|关联关系|穿透|偿债|回款|需取得|关注",l)
                            && !l.endsWith("：") && !l.endsWith("如下"));
            if (!substantive || has("所有判断待核实|全部(?:分析|判断|结论)均?待核实|仅因模拟数据无法分析",main))
                issues.add("报告缺少实质正文，请依据可用事实说明影响与核查方向；无资料时明确具体缺口与补查方法。");
        }
        if (!available) return issues;
        if (due) {
            String main=text.split("(?m)^## 已取得资料与分析",2)[0];
            var missing=new ArrayList<String>();
            for (String title:resource("skills/credit-due-diligence/assets/due-diligence-report-template.md").lines()
                    .filter(s->s.matches("^## (核心结论|[一二三四五六七八]、.*)")).toList()) {
                var section=Pattern.compile("(?ms)^"+Pattern.quote(title.strip())+"\\h*$"+"(.*?)(?=^## |\\z)").matcher(main);
                if (!section.find() || section.group(1).replaceAll("(?m)^#+.*$|[\\s|:-]|待核实|未提供","").length()<8)
                    missing.add(title.substring(3));
            }
            if (!missing.isEmpty()) issues.add("按正式模板补齐章节及分析正文："+String.join("、",missing)+"。缺证据时说明影响和所需凭证。");
        }
        // A missing peer benchmark does not invalidate a populated annual series.
        var numeric=Pattern.compile("\\|\\s*[-+]?\\d[\\d,.]*\\s*(?:%|％|倍|天|次|元|万元|亿元)?\\s*(?=\\|)");
        var lines=text.lines().map(String::strip).filter(line->!line.startsWith("#")).toList();
        long gaps=0,observations=0;
        for (String line:lines) {
            if (SALVAGE_NOTE.matcher(line).matches()) continue;
            if (numeric.matcher(line).results().limit(2).count()>=2) {
                observations++;
                continue;
            }
            if (verification && has("单一(?:模拟)?(?:工商)?数据源|仅有(?:模拟)?工商数据",line)
                    && has("需补充|需通过|应核对|无法进行交叉比对",line)) observations++;
            long pending=GAP.matcher(line).results().count();
            gaps+=pending;
            if ((pending==0 || has("\\d+(?:\\.\\d+)?(?:%|％|万元|亿元|笔|户|家)",line)) && line.length()>=12 && has("同比|环比|增[长速]|下降|表明|意味着|提示|影响|反映|高于|低于|占比|集中|支出|净流入|核对|风险点|控制链|穿透权重",line)) observations++;
        }
        if (!direct && (has("所有判断待核实|全部(?:分析|判断|结论)均?待核实|仅因模拟数据无法分析",text)
                || gaps>=3 && observations==0 || gaps>=minGaps && gaps>observations*gapsPerObservation))
            issues.add("已有资料未得到充分分析。请按已知事实、业务影响、未决条件分别撰写，合并重复缺口。模拟标记不影响本次演示分析。");
        if (equity && !owners.isEmpty()) {
            if (text.lines().noneMatch(l->l.contains("|") && owners.stream().anyMatch(l::contains)))
                issues.add("已有股东名单，请用关系表列明已知股东、关系方向与控制权边界。缺比例时不计算集中度。");
            if (!related.isEmpty() && related.stream().noneMatch(text::contains))
                issues.add("已取得关联企业名称，请区分投资、持股和一般关联线索，说明应核对哪些交易。");
        }
        return issues;
    }
}
