package com.credit;

import static com.credit.Support.*;

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class Reports {

    static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .build();

    static final HtmlRenderer HTML = HtmlRenderer.builder()
            .escapeHtml(true)
            .sanitizeUrls(true)
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .build();

    record Section(String title, String body) {}

    static String template() {
        return resource("skills/financial-report-analysis/assets/financial-report-template.md");
    }

    static String relatedTemplate() {
        return Skills.delivery(resource("skills/credit-related-party-detection/assets/related-party-report-template.md"));
    }

    static List<Section> sections(String markdown) {
        var pattern = Pattern.compile("(?m)^(#{2,6}) (.+)$");
        var matcher = pattern.matcher(markdown);
        var matches = new ArrayList<String>();
        var starts = new ArrayList<Integer>();
        var ends = new ArrayList<Integer>();
        while (matcher.find()) {
            matches.add(matcher.group());
            starts.add(matcher.start());
            ends.add(matcher.end());
        }
        var result = new ArrayList<Section>();
        for (int i = 0; i < matches.size(); i++) {
            int end = i + 1 < matches.size() ? starts.get(i + 1) : markdown.length();
            result.add(new Section(matches.get(i), markdown.substring(ends.get(i), end)));
        }
        return result;
    }

    static String plain(org.commonmark.node.Node node) {
        var sb = new StringBuilder();
        var child = node.getFirstChild();
        while (child != null) {
            if (child instanceof Text t) {
                sb.append(t.getLiteral());
            } else if (child instanceof Code c) {
                sb.append(c.getLiteral());
            } else if (child instanceof SoftLineBreak) {
                sb.append(' ');
            } else {
                sb.append(plain(child));
            }
            child = child.getNext();
        }
        return sb.toString();
    }

    static List<List<List<String>>> tables(String markdown) {
        var out = new ArrayList<List<List<String>>>();
        var doc = PARSER.parse(markdown);
        doc.accept(new AbstractVisitor() {
            @Override
            public void visit(CustomBlock block) {
                if (block instanceof TableBlock) {
                    var table = new ArrayList<List<String>>();
                    block.accept(new AbstractVisitor() {
                        @Override
                        public void visit(CustomNode node) {
                            if (node instanceof TableRow) {
                                var row = new ArrayList<String>();
                                var cell = node.getFirstChild();
                                while (cell != null) {
                                    row.add(plain(cell).strip());
                                    cell = cell.getNext();
                                }
                                table.add(row);
                            } else {
                                visitChildren(node);
                            }
                        }
                    });
                    out.add(table);
                } else {
                    visitChildren(block);
                }
            }
        });
        return out;
    }

    static String normalize(String text) {
        var s = text.strip();
        var codeBlock = Pattern.compile("(?is)```(?:markdown|md)?\\s*\\n(.*?)\\n```").matcher(s);
        if (codeBlock.matches()) {
            s = codeBlock.group(1);
        }
        var titleMatcher = Pattern.compile("(?m)^#{1,2}\\s+[^\\n]*(?:分析报告|排查报告|风险报告)[^\\n]*$").matcher(s);
        if (titleMatcher.find()) {
            var before = s.substring(0, titleMatcher.start());
            if (Support.has(Skills.rule("CHATTER"), before)) {
                var lines = before.split("\\n\\s*\\n");
                var filtered = Arrays.stream(lines)
                        .filter(line -> !Support.has(Skills.rule("CHATTER"), line))
                        .reduce((a, b) -> a + "\n\n" + b)
                        .orElse("")
                        .replaceAll("(?m)^\\s*---+\\s*$", "")
                        .strip();
                var prefix = filtered.isEmpty() ? "" : filtered + "\n\n";
                s = prefix + s.substring(titleMatcher.start());
            }
        }
        s = s.replaceAll("(?ms)^#{1,6}\\s+(?:(?:[一二三四五六七八九十]+|\\d+)[、.．]\\s*)?(?:审计日志|审计追踪)\\s*\\n.*?(?=^#{1,6}\\s|\\z)", "")
                .replaceAll("(?s)<!--.*?-->", "")
                .replaceAll("(?i)&lt;(/?(?:div|span|p|br|strong|b|em|i|section|aside)\\b.*?)&gt;", "<$1>")
                .replaceAll("(?i)</?(?:div|p|section|aside|br)\\b[^>]*>", "\n")
                .replaceAll("(?i)</?(?:span|strong|b|em|i)\\b[^>]*>", "")
                .replaceAll("\n{3,}", "\n\n")
                .strip();
        return s;
    }

    static List<String> presentationErrors(String body, String required) {
        var errors = new ArrayList<String>();
        if (Support.has(Skills.rule("CHATTER"), body)) {
            errors.add("正文含对话或修正说明，只能交付报告正文。");
        }
        var tagRule = Skills.rule("TAG");
        if (!tagRule.isEmpty() && Support.has("(?s)" + tagRule, body)) {
            errors.add("正文含HTML标签、样式或代码，须使用纯Markdown并保留业务警示。");
        }
        if (Support.has("(?:[XxＸ]{2,}|某某)[^\\s|，。；：\\n]{0,24}(?:公司|集团)|\\[(?:客户名称|企业名称|关联方名称)\\]", body)) {
            errors.add("企业名称含占位符，须使用数据源全称；全称缺失时明确说明，不得猜测。");
        }
        if (!required.isEmpty() && !body.contains(required)) {
            errors.add("缺少必要内容" + required);
        }
        return errors;
    }

    static String key(String title) {
        var m = Pattern.compile("(?:\\d+\\.\\d+|[一二三四五六七八]+[、.．])").matcher(title);
        if (m.lookingAt()) {
            return m.group().replace("．", "、").replaceAll("\\.$", "");
        }
        return "";
    }

    static String normalizeFinancial(String text) {
        var s = normalize(text);
        var alias = new HashMap<String, String>();
        for (var sec : sections(template())) {
            var k = key(sec.title().replaceFirst("^#+\\s*", ""));
            if (!k.isEmpty()) alias.put(k, sec.title());
        }
        var output = new ArrayList<String>();
        var collected = new ArrayList<String>();
        List<String> header = List.of();
        String currentTitle = "";
        boolean inTable = false;
        // Only explicit presentation aliases are accepted. Accounting qualifications remain visible.
        var renames = Map.ofEntries(
                Map.entry("净资产收益率(ROE)", "净资产收益率"), Map.entry("净资产收益率（ROE）", "净资产收益率"),
                Map.entry("投入资本回报率(ROIC)", "投入资本回报率"), Map.entry("投入资本回报率（ROIC）", "投入资本回报率"),
                Map.entry("偿债备付率(DSCR)", "偿债备付率"), Map.entry("偿债备付率（DSCR）", "偿债备付率"),
                Map.entry("有息负债/EBITDA", "有息负债/息税折旧摊销前利润"),
                Map.entry("净利率（归母口径）", "净利率"), Map.entry("净利率(归母口径)", "净利率"),
                Map.entry("净资产收益率（归母口径）", "净资产收益率"), Map.entry("净资产收益率(归母口径)", "净资产收益率"),
                Map.entry("净现比（归母口径）", "净现比"), Map.entry("净现比(归母口径)", "净现比"),
                Map.entry("偿债备付率（近似估算）", "偿债备付率"), Map.entry("偿债备付率(近似估算)", "偿债备付率"),
                Map.entry("短期债务占比（有息负债中）", "短期债务占比"), Map.entry("短期债务占比(有息负债中)", "短期债务占比"));
        var expectedLabels = new HashMap<String, Set<String>>();
        for (var section : sections(template())) {
            var labels = new HashSet<String>();
            for (var table : tables(section.body())) {
                for (var row : table.subList(1, table.size())) labels.add(row.get(0).replace("**", "").strip());
            }
            expectedLabels.put(section.title(), labels);
        }
        for (var original : s.split("\\n", -1)) {
            String line = original;
            var heading = Pattern.compile("^\\s*#{2,6}\\s*(.*?)\\s*#*\\s*$").matcher(line);
            if (heading.matches()) {
                String title = heading.group(1).replace("**", "").strip();
                String k = key(title);
                if (!k.isEmpty() && alias.containsKey(k)) line = alias.get(k);
                else if (title.equals("免责声明")) line = "**免责声明**";
            }
            if (line.startsWith("### ")) {
                appendFinancialNotes(output, collected);
                currentTitle = line;
                header = List.of();
                inTable = false;
            }
            if (line.strip().startsWith("|")) {
                var row = new ArrayList<>(cells(line));
                if (!inTable) {
                    for (int i=0; i<row.size(); i++) {
                        String value = row.get(i).replace("**", "").strip();
                        if (value.matches("20[0-9]{2}(?:年(?:度)?)?")) row.set(i, value.replaceAll("[^0-9]", "")+"年");
                    }
                    header = List.copyOf(row);
                    inTable = true;
                } else {
                    String label = row.get(0).replace("**", "").strip();
                    String canonical = renames.get(label);
                    if (canonical != null && expectedLabels.getOrDefault(currentTitle, Set.of()).contains(canonical)) {
                        row.set(0, canonical);
                        collected.add("指标口径说明：" + canonical + "原报告标注为“" + label + "”。");
                    }
                    if (currentTitle.equals("### 2.1 核心盈利指标") && label.equals("总资产收益率") && row.size()==header.size()) {
                        var values = new ArrayList<String>();
                        for (int i=1; i<row.size(); i++) values.add(header.get(i)+"："+row.get(i));
                        collected.add("补充指标——总资产收益率："+String.join("；",values)+"。");
                        continue;
                    }
                }
                line = "| "+String.join(" | ",row)+" |";
            } else {
                inTable = false;
                appendFinancialNotes(output, collected);
            }
            output.add(line);
        }
        appendFinancialNotes(output, collected);
        String result = String.join("\n", output)+"\n";
        for (var pair : List.of(
                Map.entry("审计意见字段未在本次数据接口中接入", "审计意见资料未提供"),
                Map.entry("审计意见字段未接入本次数据接口", "审计意见资料未提供"),
                Map.entry("未接入数据库", "未提供"),
                Map.entry("未在本次字段映射中提供", "未提供"),
                Map.entry("数据库中未提供", "现有资料未提供"),
                Map.entry("数据库未提供", "现有资料未提供"),
                Map.entry("数据库无此字段", "相关资料未提供")
        )) {
            result = result.replace(pair.getKey(), pair.getValue());
        }
        result = result.replaceAll("(?m)(?<=[\\u4e00-\\u9fffA-Z）)])\\s*=\\s*([+-]?\\d[\\d,]*(?:\\.\\d+)?(?:%|％|倍|天|次|万元|亿元|元)?)(?![ \\t]*[/+*×÷=−-])(?=$|[\\s，。；、,;）])", "为$1");
        result = result.replaceAll("\n{3,}", "\n\n");
        return result;
    }

    private static void appendFinancialNotes(List<String> output, List<String> notes) {
        if (notes.isEmpty()) return;
        // A blank line is required: GFM otherwise parses prose as additional table rows.
        output.add("");
        output.addAll(notes);
        output.add("");
        notes.clear();
    }

    static List<String> cells(String line) {
        var s = line.strip().replaceFirst("^\\|", "").replaceFirst("\\|$", "");
        return Arrays.stream(s.split("(?<!\\\\)\\|", -1))
                .map(String::strip)
                .toList();
    }

    static List<String> fixed(List<String> row) {
        return row.stream()
                .filter(c -> !c.matches("(?:20[0-9]{2}|202X)年"))
                .toList();
    }

    static List<String> validateFinancial(String text) {
        var errors = presentationErrors(text, "");
        var templateSections = sections(template());
        var reportSections = sections(text);
        if (!templateSections.stream().map(Section::title).toList()
                .equals(reportSections.stream().map(Section::title).toList())) {
            errors.add("章节或子章节不符合模板：须逐字保留全部编号标题、顺序，不得增删或合并。");
        }
        if (Pattern.compile("(?m)^# .+").matcher(text).results().count() != 1) {
            errors.add("须有且仅有一个报告主标题。");
        }
        var sectionMap = new LinkedHashMap<String, String>();
        reportSections.forEach(sec -> sectionMap.put(sec.title(), sec.body()));
        for (var templateSec : templateSections) {
            if (!sectionMap.containsKey(templateSec.title())) continue;
            var reportBody = sectionMap.get(templateSec.title());
            if (templateSec.title().startsWith("###") && reportBody.replace("---", "").isBlank()) {
                errors.add("缺少内容：" + templateSec.title());
            }
            var reportTables = tables(reportBody);
            var templateTables = tables(templateSec.body());
            if (reportTables.size() != templateTables.size()) {
                errors.add("表格数量不符：" + templateSec.title());
                continue;
            }
            for (int t = 0; t < reportTables.size(); t++) {
                var reportTable = reportTables.get(t);
                var templateTable = templateTables.get(t);
                var reportHeader = fixed(reportTable.get(0));
                var templateHeader = fixed(templateTable.get(0));
                if (!reportHeader.equals(templateHeader)) {
                    errors.add("表头不符：" + templateSec.title());
                }
                if (templateTable.get(0).contains("202X年")) {
                    var yearsList = reportTable.get(0).stream()
                            .filter(c -> c.matches("20[0-9]{2}年"))
                            .toList();
                    if (yearsList.size() < 1 || yearsList.size() > 3 || !yearsList.equals(yearsList.stream().distinct().sorted().toList())) {
                        errors.add("年份数量、顺序或重复不符合模板：" + templateSec.title());
                    }
                }
                if (reportTable.stream().skip(1).anyMatch(row -> row.size() != reportTable.get(0).size())) {
                    errors.add("列数不一致：" + templateSec.title());
                }
                var reportKeys = reportTable.stream().skip(1).map(r -> r.get(0)).toList();
                var templateKeys = templateTable.stream().skip(1).map(r -> r.get(0))
                        .filter(k -> !k.startsWith("[") && !k.equals("...")).toList();
                if (!templateKeys.isEmpty() && !reportKeys.equals(templateKeys)) {
                    var missing = templateKeys.stream().filter(k -> !reportKeys.contains(k)).toList();
                    var extra = reportKeys.stream().filter(k -> !templateKeys.contains(k)).distinct().toList();
                    var duplicates = reportKeys.stream().filter(k -> Collections.frequency(reportKeys, k) > 1).distinct().toList();
                    errors.add("指标缺失/多余或顺序不符：" + templateSec.title()
                            + "；缺少：" + String.join("、", missing) + "；多余：" + String.join("、", extra)
                            + "；重复：" + String.join("、", duplicates) + "；模板顺序：" + String.join("、", templateKeys));
                }
            }
        }
        var dataSection = sectionMap.getOrDefault("### 1.3 数据来源与质量评估", "");
        var dataLines = Arrays.stream(dataSection.split("\n"))
                .map(String::strip)
                .filter(l -> !l.isEmpty() && !l.equals("---"))
                .toList();
        var requiredFields = List.of("审计意见类型", "会计政策变更", "合并报表范围变化", "数据完整性");
        boolean valid = dataLines.size() == 4;
        if (valid) valid = String.join("", dataLines).length() <= 220;
        if (valid) {
            for (int i = 0; i < 4; i++) {
                if (!dataLines.get(i).contains(requiredFields.get(i))) {
                    valid = false;
                    break;
                }
            }
        }
        if (!valid) {
            errors.add("1.3须只包含审计意见、会计政策、合并范围和完整性四条简述，总计不超过220字。");
        }
        // 数据来源与核验限制属于业务披露，不能仅因“权威数据库”等普通表述拒收报告。
        // 仍禁止数据库实现细节、内部科目代码、工具名、公式及执行状态。
        var technical = Pattern.compile("(?i)MySQL|financial_statement_values|MOCK_CREDIT_SYSTEM_API|source_record|company_id|query_financial_data|calculate_financial_indicators|get_data_quality_summary|\\b(?:SY\\d+[\\w]*|ZCFZ\\d+[\\w]*|XJ\\d+|ANNEX\\d+|CF\\d+|INDEX\\d+|available|unavailable|SQL|JSON|API)\\b|数据库(?:表(?:名|结构|字段)?|字段|连接(?:串|配置|信息)?|查询(?:语句|脚本|日志|过程)|读写|执行状态)|字段代码|公式|计算过程|```").matcher(text);
        if (technical.find()) {
            errors.add("报告含公式/字段代码/数据库或执行状态等技术细节，须改为客户经理业务表述。命中：“" + technical.group() + "”。");
        }
        if (Support.has("(?<![<>!])=(?!=)|÷|\\\\frac|×\\s*[\\dA-Za-z\\u4e00-\\u9fff(（]", text)) {
            errors.add("报告含等式或算式，仅保留计算结果和业务解释。");
        }
        var placeholderPattern = Pattern.compile("\\[[^\\]\\n]+\\]");
        var placeholderMatcher = placeholderPattern.matcher(template());
        boolean hasPlaceholder = false;
        while (placeholderMatcher.find()) {
            if (text.contains(placeholderMatcher.group())) {
                hasPlaceholder = true;
                break;
            }
        }
        if (hasPlaceholder || text.contains("202X年") || text.contains("YYYY-MM-DD")) {
            errors.add("报告含未填写的模板占位符；资料未知时须填写未提供或待核实。");
        }
        for (var field : List.of("企业名称", "股票代码", "分析日期", "分析场景", "报告期间", "数据来源", "数据日期", "分析师")) {
            if (!Support.has("\\*\\*" + field + "\\*\\*[：:]\\s*\\S", text)) {
                errors.add("缺少字段：" + field);
            }
        }
        for (var field : List.of("核心结论", "财务健康评级", "红线警示", "免责声明", "分析人", "复核人", "报告日期")) {
            if (!text.contains(field)) {
                errors.add("缺少必备章节：" + field);
            }
        }
        return errors;
    }

    static List<String> validateRelated(String text) {
        var errors = presentationErrors(text, "");
        for (var section : List.of("一、报告基本信息", "二、关联方清单", "三、关联交易异常特征", "四、关联风险评估", "五、风险分级与处置建议", "六、一票否决触发情况", "七、数据缺失与降级处理")) {
            if (!text.contains(section)) {
                errors.add("缺少章节：" + section);
            }
        }
        if (Support.has("(?i)related_party_toolbox|company_id|source_system|字段代码|公式", text)) {
            errors.add("报告含技术细节，须改为客户经理业务表述。");
        }
        return errors;
    }

    static List<String> years(Map<String, Object> data, String target) {
        var keys = data.keySet().stream()
                .filter(k -> k.compareTo(target) <= 0)
                .sorted()
                .toList();
        int from = Math.max(0, keys.size() - 3);
        return keys.subList(from, keys.size());
    }

    static String skeleton(List<String> yearsList) {
        yearsList = yearsList.stream().distinct().sorted().toList();
        yearsList = yearsList.subList(Math.max(0, yearsList.size() - 3), yearsList.size());
        var tpl = template();
        if (yearsList.isEmpty()) return tpl;
        tpl = tpl.replace("[202X年-202X年]", yearsList.get(0) + "-" + yearsList.get(yearsList.size() - 1));
        tpl = tpl.replaceAll("(?:\\|\\s*202X年\\s*)+\\|",
                " | " + yearsList.stream().map(y -> y + "年").collect(Collectors.joining(" | ")) + " |");
        return tpl;
    }

    static String table(List<List<String>> data) {
        var header = data.get(0);
        var sb = new StringBuilder(" | " + String.join(" | ", header) + " |\n" + " | " + String.join(" | ", Collections.nCopies(header.size(), "---")) + " |");
        for (var row : data.subList(1, data.size())) {
            sb.append("\n| ").append(String.join(" | ", row)).append(" |");
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    static String value(String metric, String period, Map<String, Object> data) {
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

    static String offlineFinancial(Support.Request req, Map<String, Object> data) {
        if (!data.containsKey(req.period())) {
            throw new IllegalArgumentException("period not found: " + req.period());
        }
        var yearList = years(data, req.period());
        var today = LocalDate.now(ZoneOffset.ofHours(8)).toString();
        var header = template().split("## 一、", 2)[0];
        var subs = map(
                "# 财务分析报告模板", "# " + req.name() + " 财务分析报告",
                "[企业全称]", req.name(),
                "[如适用]", "未提供",
                "[贷前尽调 / 年度贷后检视 / 大额授信审批 / 重组/展期评估 / 投资决策参考]", req.scenario(),
                "[202X年-202X年]", yearList.get(0) + "-" + yearList.get(yearList.size() - 1),
                "[年报/季报/审计报告/附注]", "企业财务报表（模拟数据，仅供离线排版预览）",
                "[姓名（工号）]", req.operator(),
                "[用2-3句话概括最重要的发现]", "本报告为模拟数据的离线排版预览，展示已计算的财务指标。尚未开展完整财务分析，不能据此作出授信判断。",
                "[优秀/良好/一般/关注/警示]（基于综合评估）", "暂不评级（离线预览）",
                "（如触发8条红线之一，在此醒目标注）", "",
                "[如触发，列出红线编号及简要说明；如无则写\"本次分析未触发红线条件\"]", "红线尚未完成核查，不能认定未触发。"
        );
        for (var entry : subs.entrySet()) {
            header = header.replace(entry.getKey(), str(entry.getValue()));
        }
        header = header.replace("**数据日期**：YYYY-MM-DD", "**数据日期**：未提供")
                .replace("YYYY-MM-DD", today);
        var sectionDefaults = Map.<String, String>of(
                "### 1.2 本次分析重点", "关注盈利质量、偿债能力与现金流。当前仅为模拟数据的离线排版预览，各项风险判断待完整分析后补充。",
                "### 1.3 数据来源与质量评估", "- 审计意见类型：未提供，待核实。\n- 会计政策变更：未提供。\n- 合并报表范围变化：未提供。\n- 数据完整性：采用模拟数据，审计报告、附注和部分明细缺失。",
                "### 2.1 核心盈利指标", "金额单位为人民币元。净利润相关指标采用归母净利润口径，非扣非口径。行业均值未提供，暂不作同业比较。",
                "### 4.2 偿债能力指标", "偿债备付率为近似估算：尚未区分维持性与扩张性资本开支，年度应还本息口径待核实。",
                "### 7.2 报表勾稽关系验证", "- 资产负债表与现金流量表核对：明细不足，暂无法验证。\n- 净利润与权益变动核对：缺少权益变动明细，暂无法验证。",
                "### 8.1 财务健康度总结", "暂不评级。本报告为模拟数据的离线排版预览，不代表完整财务分析结论。"
        );
        var output = new ArrayList<>(List.of(header.stripTrailing()));
        var templateSections = sections(template());
        for (int i = 0; i < templateSections.size(); i++) {
            var sec = templateSections.get(i);
            output.add(sec.title());
            for (var tbl : tables(sec.body())) {
                var headerRow = tbl.get(0);
                var newRows = new ArrayList<List<String>>();
                var first202X = headerRow.indexOf("202X年");
                var last202X = headerRow.lastIndexOf("202X年");
                if (first202X < 0) {
                    newRows.add(headerRow);
                    if (headerRow.equals(List.of("项目", "内容"))) {
                        for (var row : tbl.subList(1, tbl.size())) {
                            var projectVal = row.get(0).equals("行业分类") ? "通用设备制造业" : "未提供";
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
            if (i == templateSections.size() - 1) {
                output.add("---\n\n**免责声明**：本报告基于模拟财务数据，仅供离线排版预览，不构成投资建议或授信审批决定。所有结论需经专业人士复核。"
                        + "\n\n**分析人**：" + req.operator() + "  \n**复核人**：待复核  \n**报告日期**：" + today);
            }
        }
        return String.join("\n\n", output) + "\n";
    }

    /** Apply presentation-only fixes to generated reports, including existing HTML exports. */
    static String reportLayout(String html) {
        if (!html.contains("class=\"skill-tabs\"")) {
            var buttons = Pattern.compile("(?s)(?:<button\\b[^>]*\\brole=\"tab\"[^>]*>.*?</button>\\s*)+").matcher(html);
            if (buttons.find()) {
                html = buttons.replaceFirst(Matcher.quoteReplacement(
                        "<nav class=\"skill-tabs\" role=\"tablist\" aria-label=\"分析报告\">" + buttons.group() + "</nav>"));
            }
        }
        var paragraphs = Pattern.compile("(?s)<p>(.*?)</p>").matcher(html);
        var result = new StringBuilder();
        while (paragraphs.find()) {
            String body = paragraphs.group(1);
            if (Pattern.compile("^\\s*<strong>[^<]+</strong>[ \\t]*[：:]").matcher(body).find()) {
                body = body.replaceAll("(?<!<br />)(?<!<br>)(?<!<br/>)\\n(?=[ \\t]*<strong>[^<\\n]+</strong>[ \\t]*[：:])", "<br />\n");
            }
            paragraphs.appendReplacement(result, Matcher.quoteReplacement("<p>" + body + "</p>"));
        }
        paragraphs.appendTail(result);
        return result.toString();
    }

    static String renderBody(String markdown, String category) {
        var doc = PARSER.parse(markdown);
        var idx = new int[]{0};
        doc.accept(new AbstractVisitor() {
            @Override
            public void visit(Heading h) {
                if (h.getLevel() == 2) idx[0]++;
                visitChildren(h);
            }
        });
        var html = HTML.render(doc);
        var h2Pattern = Pattern.compile("<h2>");
        var h2Matcher = h2Pattern.matcher(html);
        var sb = new StringBuilder();
        var counter = 0;
        while (h2Matcher.find()) {
            counter++;
            h2Matcher.appendReplacement(sb, "<h2 id=\"section-" + counter + "\">");
        }
        h2Matcher.appendTail(sb);
        html = sb.toString();
        var blockPattern = Pattern.compile("(?s)<blockquote>(.*?)</blockquote>");
        var blockMatcher = blockPattern.matcher(html);
        sb = new StringBuilder();
        while (blockMatcher.find()) {
            var content = blockMatcher.group(1);
            var isRisk = content.contains("一票否决") && Support.has("R[1-6].{0,8}已触发|一票否决触发|一票否决.{0,8}R[1-6]", content);
            var replacement = "<blockquote" + (isRisk ? " class=\"risk-warning\"" : "") + ">" + content + "</blockquote>";
            blockMatcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        blockMatcher.appendTail(sb);
        return reportLayout(sb.toString());
    }

    static String renderSingle(String markdown) {
        var doc = PARSER.parse(markdown);
        var titles = new ArrayList<String>();
        var headings = new ArrayList<String>();
        doc.accept(new AbstractVisitor() {
            @Override
            public void visit(Heading h) {
                if (h.getLevel() == 1 && titles.isEmpty()) {
                    titles.add(plain(h));
                }
                if (h.getLevel() == 2) {
                    headings.add(plain(h));
                }
                visitChildren(h);
            }
        });
        var tocBuilder = new StringBuilder();
        for (int i = 0; i < headings.size(); i++) {
            tocBuilder.append("<a href=\"#section-").append(i + 1).append("\"><span>")
                    .append(String.format("%02d", i + 1)).append("</span>")
                    .append(escape(headings.get(i))).append("</a>");
        }
        var body = renderBody(markdown, "");
        body = body.replace("<table>", "<div class=\"table-scroll\" tabindex=\"0\" role=\"region\" aria-label=\"财务数据表格，可横向滚动\"><table>");
        body = body.replace("</table>", "</table></div>");
        var templateVars = map(
                "title", escape(titles.isEmpty() ? "财务分析报告" : titles.get(0)),
                "css", resource("templates/report.css"),
                "brand_mark", "F",
                "brand_name", "财务分析",
                "brand_en", "FINANCIAL REVIEW",
                "report_label", "企业财务分析报告",
                "report_en", "FINANCIAL ANALYSIS REPORT",
                "metadata", "",
                "navigation", headings.isEmpty() ? "" : String.valueOf(tocBuilder),
                "layout_class", headings.isEmpty() ? "report-layout without-toc" : "report-layout",
                "body", body
        );
        var template = resource("templates/report.html");
        var varPattern = Pattern.compile("\\$([a-z_]+)");
        var varMatcher = varPattern.matcher(template);
        var result = new StringBuilder();
        while (varMatcher.find()) {
            varMatcher.appendReplacement(result, Matcher.quoteReplacement(str(templateVars.get(varMatcher.group(1)))));
        }
        varMatcher.appendTail(result);
        return result.toString();
    }

    static String investigationHeader(String name, String period, String scenario, String generatedAt) {
        String readable = generatedAt;
        try {
            readable = java.time.OffsetDateTime.parse(generatedAt)
                    .atZoneSameInstant(java.time.ZoneId.of("Asia/Shanghai"))
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) + "（北京时间）";
        } catch (java.time.format.DateTimeParseException ignored) { }
        return "<header class=\"investigation-hero\"><div class=\"hero-kicker\">企业调查 · 综合分析报告</div>"
                + "<h1>" + escape(name) + " · 企业尽调分析报告</h1>"
                + "<dl class=\"investigation-meta\">"
                + "<div><dt>报告年度</dt><dd>" + escape(period) + "年度</dd></div>"
                + "<div><dt>调查场景</dt><dd>" + escape(scenario) + "</dd></div>"
                + "<div><dt>生成时间</dt><dd><time datetime=\"" + escape(generatedAt) + "\">" + escape(readable) + "</time></dd></div>"
                + "</dl></header>";
    }

    static String render(Map<String, String> reportData, Support.Request req) {
        return render(reportData,req,now());
    }

    static String render(Map<String, String> reportData, Support.Request req, String generatedAt) {
        var tabs = new StringBuilder();
        var panels = new StringBuilder();
        var tabIndex = 0;
        for (var node : Support.NODES) {
            if (!reportData.containsKey(node.key())) continue;
            var panelId = "section-" + tabIndex;
            var tabId = "tab-" + tabIndex;
            tabs.append("<button type=\"button\" id=\"").append(tabId)
                    .append("\" role=\"tab\" aria-controls=\"").append(panelId)
                    .append("\" aria-selected=\"").append(tabIndex == 0)
                    .append("\" tabindex=\"").append(tabIndex == 0 ? 0 : -1)
                    .append("\" data-panel=\"").append(panelId)
                    .append("\"><span class=\"tab-number\">")
                    .append(String.format("%02d", tabIndex + 1))
                    .append("</span><span>")
                    .append(escape(node.label()))
                    .append("</span><span class=\"tab-arrow\" aria-hidden=\"true\">↗</span></button>");
            var body = renderBody(reportData.get(node.key()), panelId);
            body = body.replace("<table>", "<div class=\"table-scroll\" tabindex=\"0\" role=\"region\" aria-label=\"表格，可横向滚动\"><table>");
            body = body.replace("</table>", "</table></div>");
            if ("due_diligence".equals(node.key())) {
                body = editableDueReport(body);
            }
            panels.append("<section id=\"").append(panelId)
                    .append("\" role=\"tabpanel\" aria-labelledby=\"").append(tabId)
                    .append("\" tabindex=\"0\" class=\"skill-report prose\"")
                    .append(tabIndex == 0 ? "" : " hidden").append(">")
                    .append(body).append("</section>");
            tabIndex++;
        }
        var metadata = investigationHeader(req.name(), req.period(), req.scenario(), generatedAt);
        var script = "<script>const tabs=[...document.querySelectorAll('[data-panel]')];function selectReport(b,f=false){tabs.forEach(t=>{const a=t===b;t.setAttribute('aria-selected',String(a));t.tabIndex=a?0:-1;});document.querySelectorAll('.skill-report').forEach(p=>p.hidden=p.id!==b.dataset.panel);if(f)b.focus();}tabs.forEach((b,i)=>{b.addEventListener('click',()=>selectReport(b));b.addEventListener('keydown',e=>{let n;if(e.key==='ArrowRight')n=(i+1)%tabs.length;if(e.key==='ArrowLeft')n=(i-1+tabs.length)%tabs.length;if(e.key==='Home')n=0;if(e.key==='End')n=tabs.length-1;if(n!==undefined){e.preventDefault();selectReport(tabs[n],true);}});});</script>";
        var templateVars = map(
                "title", escape(req.name() + " 尽调分析报告"),
                "css", resource("templates/report.css"),
                "brand_mark", "D",
                "brand_name", "企业尽调分析",
                "brand_en", "CORPORATE DUE DILIGENCE",
                "report_label", "企业尽调分析报告",
                "report_en", "CORPORATE DUE DILIGENCE REPORT",
                "metadata", metadata,
                "navigation", "",
                "layout_class", "report-layout without-toc investigation-layout",
                "body", "<nav class=\"skill-tabs\" role=\"tablist\" aria-label=\"分析报告\">" + tabs + "</nav>" + panels + script
        );
        var template = resource("templates/report.html");
        var varPattern = Pattern.compile("\\$([a-z_]+)");
        var varMatcher = varPattern.matcher(template);
        var result = new StringBuilder();
        while (varMatcher.find()) {
            varMatcher.appendReplacement(result, Matcher.quoteReplacement(str(templateVars.get(varMatcher.group(1)))));
        }
        varMatcher.appendTail(result);
        return compactInvestigationView(result.toString());
    }

    // 仅嵌入主引擎 HTML 视图，保留模型原稿及其他技能的交付路径。
    static String editableDueReport(String body) {
        return dealerEditor() + "<details class=\"original-due-report\"><summary>查看主引擎原始报告 · 不含模拟编辑内容</summary>"
                + body + "</details>";
    }

    static String dealerEditor() {
        String script = resource("templates/dealer-editor.js")
                .replace("/*DEALER_FIELDS*/{}", resource("templates/dealer-fields.json").replace("<", "\\u003c"));
        return resource("templates/dealer-editor.html")
                .replace("/*DEALER_CSS*/", resource("templates/dealer-editor.css"))
                .replace("/*DEALER_JS*/", script);
    }

    /** Remove the redundant report shell, including for previously generated reports. */
    static String compactInvestigationView(String html) {
        return html.replaceAll("(?s)<header class=\"masthead\">.*?</header>", "")
                .replace("</head>", "<style>.investigation-layout{max-width:none;margin:0;padding:0;gap:0}</style></head>");
    }

    private Reports() {}
}
