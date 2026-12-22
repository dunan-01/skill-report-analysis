package com.credit;

import com.credit.agent.Skills;
import com.credit.data.DataProvider;
import com.credit.data.Indicators;
import com.credit.support.Support;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import static com.credit.report.Reports.*;
import static com.credit.support.Support.*;

/** Test-only writer responses for the local model stub and template validators. */
final class ReportFixtures {
    static String report(Node n, Request r) {
        if (n.key().equals("financial"))
            return financial(r, Indicators.calculate(arr(DataProvider.get(n.key(), r).get("records"))));
        String title = "# " + r.name() + " " + n.label() + "\n\n模拟数据，仅供测试。\n";
        if (n.key().equals("due_diligence")) return title+"""
                ## 核心结论
                经营现金流扣除资本开支后不足以覆盖本息。
                ## 一、企业基本情况
                登记经营范围包括机械设备制造。
                ## 二、公司治理与管理团队
                模拟股东甲为第一大股东，需核对表决权安排。
                ## 三、关联关系与集团架构
                对模拟关联企业甲的投资需核对交易明细。
                ## 四、行业与市场环境
                设备制造需求变化可能影响订单。
                ## 五、生产经营与业务真实性验证
                交叉验算需区分开票和回款期间。
                ## 六、财务状况分析
                经营活动产生净流入，仍需核对资本开支。
                ## 七、主体资信与融资状况
                需补充授信明细以确认到期压力。
                ## 八、风险评估与授信建议
                红线预警需逐项核查，建议额度缺少测算依据。
                """;
        if(n.strategy().direct() && !n.strategy().related()) return title+"## 核查发现\n\n模拟股东甲有限公司为第一大股东，需核对出资及表决权安排。\n\n## 建议\n\n建议核查交易明细，确认资金往来性质。";
        if (!n.key().equals("related_party")) return title;
        return title + """
                ### 一、报告基本信息
                ### 二、关联方清单
                ### 三、关联交易异常特征
                ### 四、关联风险评估
                ### 五、风险分级与处置建议
                ### 六、一票否决触发情况
                ### 七、数据缺失与降级处理
                关联交易资料不足，建议核对交易对手与实际回款明细。
                """;
    }

    public static String table(List<List<String>> data) {
        var header = data.get(0);
        var sb = new StringBuilder(" | " + String.join(" | ", header) + " |\n" + " | " + String.join(" | ", Collections.nCopies(header.size(), "---")) + " |");
        for (var row : data.subList(1, data.size())) {
            sb.append("\n| ").append(String.join(" | ", row)).append(" |");
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static String value(String metric, String period, Map<String, Object> data) {
        var raw = (Map<String, Object>) obj(data.get(period));
        var rawFields = (Map<String, Object>) obj(raw.get("raw_fields"));
        var contracts = (Map<String, Object>) obj(Skills.CONTRACTS.get("RAW_FIELDS"));
        var metrics = (Map<String, Object>) obj(Skills.CONTRACTS.get("METRICS"));
        if (contracts.containsKey(metric)) {
            var val = rawFields.get(str(contracts.get(metric)));
            if (val == null) return "未提供";
            return String.format(Locale.US, "%,.2f元", Indicators.num(val));
        }
        var indicator = str(metrics.getOrDefault(metric, metric));
        var metricData = (Map<String, Object>) obj(obj(raw.get("指标")).get(indicator));
        var numVal = Indicators.num(metricData.get("value"));
        if (numVal == null) return "未提供";
        var percentIndicators = (List<Object>) arr(Skills.CONTRACTS.get("PERCENT_INDICATORS"));
        if (percentIndicators.contains(indicator)) {
            return String.format(Locale.US, "%.2f%%", numVal * 100.0);
        }
        var unit = str(metricData.get("unit"));
        return String.format(Locale.US, "%.2f", numVal) + (Set.of("倍", "天", "次").contains(unit) ? unit : "");
    }

    public static String financial(Support.Request req, Map<String, Object> data) {
        if (!data.containsKey(req.period())) {
            throw new IllegalArgumentException("period not found: " + req.period());
        }
        var yearList = years(data, req.period());
        var today = LocalDate.now(ZoneOffset.ofHours(8)).toString();
        var header = template().split("## 一、", 2)[0];
        var subs = map(
                "# 财务分析报告", "# " + req.name() + " 财务分析报告",
                "[企业全称]", req.name(),
                "[如适用]", "未提供",
                "[贷前尽调 / 年度贷后检视 / 大额授信审批 / 重组/展期评估 / 投资决策参考]", req.scenario(),
                "[202X年-202X年]", yearList.get(0) + "-" + yearList.get(yearList.size() - 1),
                "[年报/季报/审计报告/附注]", "企业财务报表（模拟数据，仅供测试样稿）",
                "[姓名（工号）]", req.operator(),
                "[用2-3句话概括最重要的发现]", "本报告为模拟数据的测试样稿，展示已计算的财务指标。尚未开展完整财务分析，不能据此作出授信判断。",
                "[优秀/良好/一般/关注/警示]（基于综合评估）", "暂不评级（测试样稿）",
                "（如触发8条红线之一，在此醒目标注）", "",
                "[如触发，列出红线编号及简要说明；如无则写\"本次分析未触发红线条件\"]", "红线尚未完成核查，不能认定未触发。"
        );
        for (var entry : subs.entrySet()) {
            header = header.replace(entry.getKey(), str(entry.getValue()));
        }
        header = header.replace("**数据日期**：YYYY-MM-DD", "**数据日期**：未提供")
                .replace("YYYY-MM-DD", today);
        var sectionDefaults = Map.<String, String>of(
                "### 1.2 本次分析重点", "关注盈利质量、偿债能力与现金流。当前仅为模拟数据的测试样稿，各项风险判断待完整分析后补充。",
                "### 1.3 数据来源与质量评估", "- 审计意见类型：未提供，待核实。\n- 会计政策变更：未提供。\n- 合并报表范围变化：未提供。\n- 数据完整性：采用模拟数据，审计报告、附注和部分明细缺失。",
                "### 2.1 核心盈利指标", "金额单位为人民币元。净利润相关指标采用归母净利润口径，非扣非口径。行业均值未提供，暂不作同业比较。",
                "### 4.2 偿债能力指标", "偿债备付率为近似估算：尚未区分维持性与扩张性资本开支，年度应还本息口径待核实。",
                "### 7.2 报表勾稽关系验证", "- 资产负债表与现金流量表核对：明细不足，暂无法验证。\n- 净利润与权益变动核对：缺少权益变动明细，暂无法验证。",
                "### 8.1 财务健康度总结", "暂不评级。本报告为模拟数据的测试样稿，不代表完整财务分析结论。"
        );
        var output = new ArrayList<>(List.of(header.stripTrailing()));
        var templateSections = sections(template());
        for (int i = 0; i < templateSections.size(); i++) {
            var sec = templateSections.get(i);
            output.add(sec.title());
            if (sec.title().equals("## 数据来源") || sec.title().equals("## 免责声明")) {
                output.add(sec.body().strip());
            }
            for (var tbl : tables(sec.body())) {
                var headerRow = tbl.get(0);
                var newRows = new ArrayList<List<String>>();
                var first202X = headerRow.indexOf("202X年");
                var last202X = headerRow.lastIndexOf("202X年");
                if (first202X < 0) {
                    newRows.add(headerRow);
                    if (headerRow.equals(List.of("项目", "内容"))) {
                        for (var row : tbl.subList(1, tbl.size())) {
                            var projectVal = "未提供";
                            newRows.add(List.of(row.get(0), projectVal));
                        }
                    } else {
                        var placeholders = new ArrayList<>(Collections.nCopies(headerRow.size(), "待核实"));
                        placeholders.set(0, "待开展完整分析");
                        newRows.add(placeholders);
                    }
                } else {
                    var newHeader = new ArrayList<>(headerRow.subList(0, first202X));
                    for (var y : yearList) newHeader.add(y + "年");
                    newHeader.addAll(headerRow.subList(last202X + 1, headerRow.size()));
                    newRows.add(newHeader);
                    for (var row : tbl.subList(1, tbl.size())) {
                        var firstCell = row.get(0);
                        if (firstCell.startsWith("[") || firstCell.equals("...")) continue;
                        var newRow = new ArrayList<>(List.of(firstCell));
                        for (var yr : yearList) {
                            newRow.add(value(firstCell, yr, data));
                        }
                        for (int ci = last202X + 1; ci < headerRow.size(); ci++) {
                            var h = headerRow.get(ci);
                            var val = ci < row.size() ? row.get(ci) : "";
                            if (Set.of("安全阈值", "评价标准").contains(h) && !val.isEmpty() && !val.startsWith("[")) {
                                newRow.add(val);
                            } else if (h.equals("行业均值")) {
                                newRow.add("未提供");
                            } else {
                                newRow.add("暂无法评价");
                            }
                        }
                        newRows.add(newRow);
                    }
                }
                if (newRows.size() == 1) {
                    var placeholders = new ArrayList<>(Collections.nCopies(newRows.get(0).size(), "待核实"));
                    placeholders.set(0, "待开展完整分析");
                    newRows.add(placeholders);
                }
                output.add(table(newRows));
            }
            if (sec.title().startsWith("###")) {
                output.add(sectionDefaults.getOrDefault(sec.title(), "相关资料未提供或尚未完成分析，暂无法评价。"));
            }
        }
        output.add("---\n\n**分析人**：" + req.operator() + "  \n**复核人**：待复核  \n**报告日期**：" + today);
        return String.join("\n\n", output) + "\n";
    }
}
