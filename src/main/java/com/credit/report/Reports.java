package com.credit.report;
import com.credit.support.Support;
import com.credit.agent.Skills;
import static com.credit.support.Support.*;

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class Reports {

    public static final Parser PARSER = Parser.builder()
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .build();

    public static final HtmlRenderer HTML = HtmlRenderer.builder()
            .escapeHtml(true)
            .sanitizeUrls(true)
            .extensions(List.of(TablesExtension.create(), StrikethroughExtension.create()))
            .build();

    public record Section(String title, String body) {}

    public static String template() {
        return resource("skills/financial-report-analysis/assets/financial-report-template.md");
    }

    public static String relatedTemplate() {
        return Skills.delivery(resource("skills/credit-related-party-detection/assets/related-party-report-template.md"));
    }

    public static List<Section> sections(String markdown) {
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

    public static String plain(org.commonmark.node.Node node) {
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

    public static List<List<List<String>>> tables(String markdown) {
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

    public static String normalize(String text) {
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

    public static List<String> presentationErrors(String body, String required) {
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

    public static String key(String title) {
        var m = Pattern.compile("(?:\\d+\\.\\d+|[一二三四五六七八]+[、.．])").matcher(title);
        if (m.lookingAt()) {
            return m.group().replace("．", "、").replaceAll("\\.$", "");
        }
        return "";
    }

    public static String normalizeFinancial(String text) {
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
                    if (canonical == null) {
                        var qualified = Pattern.compile("^(净资产收益率|净利率|净现比|有息负债率|自由现金流)[（(]([^()（）]+)[）)]$").matcher(label);
                        if (qualified.matches()) {
                            String note = qualified.group(2).replaceAll("\\s+","").replace(',', '，');
                            boolean recognized = switch (qualified.group(1)) {
                                case "有息负债率" -> note.matches("中口径(?:说明见后)?");
                                case "自由现金流" -> note.matches("近似(?:估算)?");
                                default -> note.matches("归母口径(?:，非扣非)?");
                            };
                            if (recognized) canonical = qualified.group(1);
                        }
                    }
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
        return result.stripTrailing()+"\n";
    }

    private static void appendFinancialNotes(List<String> output, List<String> notes) {
        if (notes.isEmpty()) return;
        // A blank line is required: GFM otherwise parses prose as additional table rows.
        output.add("");
        output.addAll(notes);
        output.add("");
        notes.clear();
    }

    public static List<String> cells(String line) {
        var s = line.strip().replaceFirst("^\\|", "").replaceFirst("\\|$", "");
        return Arrays.stream(s.split("(?<!\\\\)\\|", -1))
                .map(String::strip)
                .toList();
    }

    public static List<String> fixed(List<String> row) {
        return row.stream()
                .filter(c -> !c.matches("(?:20[0-9]{2}|202X)年"))
                .toList();
    }

    public static List<String> validateFinancial(String text) {
        return policyErrors("financial",text);
    }

    private static List<String> policyErrors(String group,String text) {
        var decision=com.credit.guard.ReportRules.evaluate(List.of("base",group),group,text,"",false);
        return decision.findings().stream().map(com.credit.guard.ReportRules.Finding::message).distinct().toList();
    }

    public static List<String> financialLayoutErrors(String text) {
        var errors = new ArrayList<String>();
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
        return errors;
    }

    public static List<String> validateRelated(String text) {
        return policyErrors("related",text);
    }

    public static List<String> years(Map<String, Object> data, String target) {
        var keys = data.keySet().stream()
                .filter(k -> k.compareTo(target) <= 0)
                .sorted()
                .toList();
        int from = Math.max(0, keys.size() - 3);
        return keys.subList(from, keys.size());
    }

    public static String skeleton(List<String> yearsList) {
        yearsList = yearsList.stream().distinct().sorted().toList();
        yearsList = yearsList.subList(Math.max(0, yearsList.size() - 3), yearsList.size());
        var tpl = template();
        if (yearsList.isEmpty()) return tpl;
        tpl = tpl.replace("[202X年-202X年]", yearsList.get(0) + "-" + yearsList.get(yearsList.size() - 1));
        tpl = tpl.replaceAll("(?:\\|\\s*202X年\\s*)+\\|",
                " | " + yearsList.stream().map(y -> y + "年").collect(Collectors.joining(" | ")) + " |");
        return tpl;
    }

    /** Apply presentation-only fixes to generated reports, including existing HTML exports. */
    public static String reportLayout(String html) {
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

    public static String renderBody(String markdown, String category) {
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

    public static String renderSingle(String markdown) {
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
                "report_en", "ANALYSIS REPORT",
                "metadata", "",
                "navigation", headings.isEmpty() ? "" : "<aside class=\"sidebar\"><p class=\"toc-label\">报告目录</p><nav aria-label=\"报告章节\">"
                        + tocBuilder + "</nav></aside>",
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

    public static String investigationHeader(String name, String period, String scenario, String generatedAt) {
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

    public static String render(Map<String, String> reportData, Support.Request req) {
        return render(reportData,req,now());
    }

    public static String render(Map<String, String> reportData, Support.Request req, String generatedAt) {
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
                    .append("\" tabindex=\"0\" data-skill=\"").append(node.key())
                    .append("\" class=\"skill-report prose\"")
                    .append(tabIndex == 0 ? "" : " hidden").append(">")
                    .append(body).append("</section>");
            tabIndex++;
        }
        var metadata = ""; // 报告页顶部红色调查说明区已按需求移除，仅保留报告标签与正文。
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

    /** 运行中的单技能预览：复用合并报告的技能面板，保留主引擎在线编辑器与嵌入式紧凑布局。 */
    public static String renderSingleSkill(String key, String markdown, Support.Request req) {
        if (Support.node(key) == null) throw new IllegalArgumentException("未知技能: " + key);
        var html = render(Map.of(key, markdown), req);
        // 工作台外层已有同一组技能标签，iframe 内不再重复显示；单面板直接撑满正文区。
        return html.replace("</head>",
                "<style>.skill-tabs{display:none!important}"
                        + "html.embedded .skill-report:not([hidden]){height:100%;overflow:auto}</style></head>");
    }

    // 仅嵌入主引擎 HTML 视图，保留模型原稿及其他技能的交付路径。
    public static String editableDueReport(String body) {
        return dealerEditor() + "<details class=\"original-due-report\"><summary>查看主引擎原始报告 · 不含模拟编辑内容</summary>"
                + body + "</details>";
    }

    public static String dealerEditor() {
        String script = resource("templates/dealer-editor.js")
                .replace("/*DEALER_FIELDS*/{}", resource("templates/dealer-fields.json").replace("<", "\\u003c"));
        return resource("templates/dealer-editor.html")
                .replace("/*DEALER_CSS*/", resource("templates/dealer-editor.css"))
                .replace("/*DEALER_JS*/", script);
    }

    /** Remove the redundant report shell, including for previously generated reports. */
    public static String compactInvestigationView(String html) {
        var compact = html.replaceAll("(?s)<header class=\"masthead\">.*?</header>", "")
                .replaceAll("(?s)<header class=\"investigation-hero\">.*?</header>", "");
        // 归档报告内嵌的是生成时的旧样式；对外展示时统一换成当前 report.css，保证历史报告也用最新版式。
        compact = compact.replaceFirst("(?s)<style>.*?</style>",
                Matcher.quoteReplacement("<style>" + resource("templates/report.css") + "</style>"));
        if (!compact.contains(".investigation-layout{max-width:none")) {
            compact = compact.replace("</head>", "<style>.investigation-layout{max-width:none;margin:0;padding:0;gap:0}</style></head>");
        }
        // 嵌入工作台“报告产出”iframe 时标记自身，供样式切换到贴合视口的一屏布局；独立打开报告页不受影响。
        if (!compact.contains("data-embedded-report")) {
            compact = compact.replace("</head>", "<script data-embedded-report>if(window.self!==window.top)document.documentElement.classList.add('embedded');</script></head>");
        }
        return compact;
    }

    /** 用当前版本的在线编辑器替换归档报告里冻结的旧版编辑器（结构、样式、脚本一起刷新）。 */
    public static String refreshDealerEditor(String html) {
        int start = html.indexOf("<div data-dealer-editor>");
        if (start < 0) return html;
        int scriptEnd = html.indexOf("</script>", start);
        if (scriptEnd < 0) return html;
        int end = html.indexOf("</div>", scriptEnd);
        if (end < 0) return html;
        return html.substring(0, start) + dealerEditor() + html.substring(end + 7);
    }

    private Reports() {}
}
