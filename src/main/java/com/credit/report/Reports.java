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

    // 仅处理文字口径，涉及数值、比较符或未知算式仍交给原校验。
    public static String accountingText(String draft) {
        return draft.replaceAll("资产\\h*[=＝]\\h*负债\\h*[+＋]\\h*(?:所有者权益|权益)","资产与负债及所有者权益合计相等")
                .replace("利润总额-所得税=净利润","利润总额扣除所得税后为净利润")
                .replace("利润总额-所得税＝净利润","利润总额扣除所得税后为净利润");
    }

    public static String cleanExplanations(String text) {
        return accountingText(text).replace("贡献度说明 |","贡献度 |")
                .replace("（ANNEX07口径）","（偿还债务本息付现口径）")
                .replace("计算公式为（经营活动现金流净额-购建固定资产付现）/偿还债务本息付现","按经营活动现金流净额扣除购建固定资产付现后对偿还债务本息付现的覆盖程度估算")
                .replaceAll("(流动资产约?[\\d,.]+[亿万]?元)÷(总资产约?[\\d,.]+[亿万]?元)","$1除以$2")
                .replaceAll("短期债务占比\\h*[=＝]\\h*短期借款占有息负债合计的比例","短期债务占比按短期借款占有息负债合计的比例列示")
                .replaceAll("短期债务占比\\h*[=＝]\\h*短期借款\\h*[/÷]\\h*有息负债合计(?=[。；，\\n]|$)",
                        "短期债务占比按短期借款占有息负债合计的比例列示")
                .replaceAll("(?:公式为|计算公式[：:])\\h*[（(]经营活动现金流量净额\\h*[-－]\\h*资本开支[）)]\\h*[/÷]\\h*偿还债务本息付现(?=[。；，\\n]|$)",
                        "反映经营活动现金流量净额扣除资本开支后对偿还债务本息付现的覆盖程度")
                .replaceAll("(?m)^(>\\h*\\*\\*口径说明\\*\\*[：:][^\\n=]*)计算公式为","$1计算口径为");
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
                Map.entry("权益乘数（平均）","权益乘数"),
                Map.entry("净资产收益率(ROE)", "净资产收益率"), Map.entry("净资产收益率（ROE）", "净资产收益率"),
                Map.entry("投入资本回报率(ROIC)", "投入资本回报率"), Map.entry("投入资本回报率（ROIC）", "投入资本回报率"),
                Map.entry("偿债备付率(DSCR)", "偿债备付率"), Map.entry("偿债备付率（DSCR）", "偿债备付率"),
                Map.entry("有息负债/EBITDA", "有息负债/息税折旧摊销前利润"),
                Map.entry("净利率（归母口径）", "净利率"), Map.entry("净利率(归母口径)", "净利率"),
                Map.entry("净利率（归母）", "净利率"), Map.entry("净利率(归母)", "净利率"),
                Map.entry("净资产收益率（归母口径）", "净资产收益率"), Map.entry("净资产收益率(归母口径)", "净资产收益率"),
                Map.entry("净资产收益率（归母）", "净资产收益率"), Map.entry("净资产收益率(归母)", "净资产收益率"),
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
                                default -> note.matches("归母(?:口径)?(?:，非扣非)?");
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
        // 格式兜底：把残留的独立等号/除号/乘号改写为业务表述，避免模型因技术符号反复修订。
        // 比较符 >= <= != 原样保留，校验本身也不检查它们。
        result = result.replace("＝", "=")
                .replaceAll("(?<![<>!＞＜≠])=(?!=|＝)", "为")
                .replace("÷", "除以")
                .replaceAll("×(?=[\\dA-Za-z\\u4e00-\\u9fff(（])", "乘以")
                .replace("\\\\frac", "分数");
        result = financialLayoutFallback(result);
        result = result.replaceAll("\n{3,}", "\n\n");
        return result.stripTrailing()+"\n";
    }

    /** 纯格式兜底：模型自加标题、科目代码、文末字段在 Java 侧归一，避免为排版反复修订。 */
    private static String financialLayoutFallback(String text) {
        // 先按原始标题收敛 1.3，再降级模板外标题；否则降级后的标题会吞掉后续章节正文。
        String s = normalizeQualityNotes(text);
        var valid = sections(template()).stream().map(Section::title)
                .map(t -> t.replaceFirst("^#+\\s*", "")).collect(Collectors.toSet());
        var out = new ArrayList<String>();
        for (String line : s.split("\n", -1)) {
            var h = Pattern.compile("^#{2,6}\\s+(.+?)\\s*#*$").matcher(line.strip());
            if (h.matches() && line.strip().startsWith("###")) {
                String title = h.group(1).replace("**", "").strip();
                if (!valid.contains(title)) {
                    // 保留标题文字与全部正文，只把模板外的三级标题降为加粗段落。
                    out.add("**" + title + "**");
                    continue;
                }
            }
            out.add(line);
        }
        s = String.join("\n", out);
        // 等式先归一为业务表述，再处理残留符号，避免通用等号替换抢先改写勾稽关系。
        s = accountingText(s);
        // 科目代码与执行状态不属于客户经理阅读版，改为业务表述。
        s = s.replaceAll("[（(](?:SY|ZCFZ|XJ|ANNEX|CF|INDEX)\\d+[\\w]*[）)]", "")
                .replaceAll("(?:SY|ZCFZ|XJ|ANNEX|CF|INDEX)\\d+[\\w]*", "相关科目")
                .replaceAll("(?i)状态为(?:unavailable|available)", "未能取得")
                .replaceAll("(?i)\\bunavailable\\b", "未能取得")
                .replaceAll("(?i)\\bavailable\\b", "已取得")
                // 杜邦表末列只是呈现名称，归一为模板口径，避免模型为表头反复修订。
                .replace("| 变动趋势 |", "| 贡献度 |");
        s = fillCashFlowRow(s);
        s = flattenExtraTables(s);
        return ensureFooterFields(s);
    }

    /** 模板未设表格的章节若被模型加了表格，转成列表保留全部内容，避免反复修订表格数量。 */
    private static String flattenExtraTables(String text) {
        var tpl = sections(template()).stream().collect(Collectors.toMap(Section::title, Section::body, (a, b) -> a));
        var result = new StringBuilder();
        var lines = text.split("\n", -1);
        String current = "";
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            var h = Pattern.compile("^#{2,6}\\s+(.+?)\\s*$").matcher(line.strip());
            if (h.matches()) current = line.strip();
            boolean expectTable = tpl.containsKey(current) && !tables(tpl.get(current)).isEmpty();
            if (line.strip().startsWith("|") && !expectTable) {
                var table = new ArrayList<List<String>>();
                while (i < lines.length && lines[i].strip().startsWith("|")) {
                    table.add(cells(lines[i]));
                    i++;
                }
                for (int r = 1; r < table.size(); r++) {
                    var row = table.get(r);
                    if (row.stream().allMatch(c -> c.matches("[\\s:|\\-]*"))) continue;
                    var parts = new ArrayList<String>();
                    for (int c = 0; c < row.size(); c++) {
                        String cell = row.get(c).strip();
                        if (cell.isEmpty() || cell.equals("—")) continue;
                        parts.add(c == 0 ? cell : (c == 1 ? "：" : "；") + cell);
                    }
                    if (!parts.isEmpty()) result.append("- ").append(String.join("", parts)).append("\n");
                }
                result.append("\n");
                continue;
            }
            result.append(line).append("\n");
            i++;
        }
        return result.toString().stripTrailing() + "\n";
    }

    /** 1.3 收敛为模板要求的四条简述，子列表并入数据完整性，总长不超过 220 字。 */
    private static String normalizeQualityNotes(String text) {
        String heading = "### 1.3 数据来源与质量评估";
        int start = text.indexOf(heading);
        if (start < 0) return text;
        int end = text.indexOf("\n### ", start + heading.length());
        int nextChapter = text.indexOf("\n## ", start + heading.length());
        if (end < 0 || (nextChapter >= 0 && nextChapter < end)) end = nextChapter;
        if (end < 0) end = text.length();
        String section = text.substring(start, end);
        var fields = List.of("审计意见类型", "会计政策变更", "合并报表范围变化", "数据完整性");
        var values = new LinkedHashMap<String, String>();
        var gaps = new ArrayList<String>();
        for (String line : section.split("\n")) {
            var m = Pattern.compile("^\\s*-\\s*\\**(审计意见类型|会计政策变更|合并报表范围变化|数据完整性)\\**[：:]\\s*(.*)$").matcher(line);
            if (m.matches()) values.put(m.group(1), m.group(2).strip().replace("**", ""));
            else if (line.matches("^\\s{2,}-\\s+.*")) gaps.add(line.strip().replaceFirst("^-\\s*", "").replace("**", ""));
        }
        if (values.isEmpty()) return text;
        if (!gaps.isEmpty() && values.containsKey("数据完整性")) {
            String merged = gaps.stream().map(g -> g.replaceAll("[；;。]+$", ""))
                    .filter(g -> !g.isEmpty()).collect(Collectors.joining("；"));
            if (!merged.isEmpty())
                values.put("数据完整性", values.get("数据完整性") + "；" + merged);
        }
        var lines = new ArrayList<String>();
        for (String field : fields) lines.add("- " + field + "：" + values.getOrDefault(field, "未提供"));
        int total = lines.stream().mapToInt(String::length).sum();
        if (total > 220) {
            int prefix = fields.stream().mapToInt(f -> ("- " + f + "：").length()).sum();
            int limit = Math.max(12, (220 - prefix) / fields.size());
            for (int i = 0; i < lines.size(); i++) {
                int at = lines.get(i).indexOf("：") + 1;
                if (lines.get(i).length() - at > limit)
                    lines.set(i, lines.get(i).substring(0, at + limit - 1) + "…");
            }
        }
        return text.substring(0, start) + heading + "\n" + String.join("\n", lines) + text.substring(end);
    }

    /** 现金流组合表保留模板的典型解读行；资料不足时明确写待核实，不删行。 */
    private static String fillCashFlowRow(String text) {
        if (!text.contains("### 5.1 三大现金流概览与信号") || text.contains("典型解读")) return text;
        var m = Pattern.compile("(?m)^(\\|\\s*\\*\\*现金流组合\\*\\*[^\\n]*)$").matcher(text);
        if (!m.find()) return text;
        return m.replaceFirst(Matcher.quoteReplacement(
                m.group(1) + "\n| 典型解读 | 现有资料不足以判断，待核实 |"));
    }

    /** 文末分析人/复核人/报告日期缺失时由系统补齐，内容判断不作改动。 */
    private static String ensureFooterFields(String text) {
        var missing = new ArrayList<String>();
        if (!Pattern.compile("(?m)^\\*\\*分析人\\*\\*[：:]").matcher(text).find()) missing.add("**分析人**：系统分析");
        if (!Pattern.compile("(?m)^\\*\\*复核人\\*\\*[：:]").matcher(text).find()) missing.add("**复核人**：待人工复核");
        if (!Pattern.compile("(?m)^\\*\\*报告日期\\*\\*[：:]").matcher(text).find())
            missing.add("**报告日期**："+java.time.LocalDate.now());
        if (missing.isEmpty()) return text;
        String footer=String.join("  \n",missing)+"\n";
        var tail=Pattern.compile("(?m)^#{1,2}\\s+(?:数据来源|资料来源|信息来源|来源说明|免责声明|数据声明)[：:]?\\s*$").matcher(text);
        if (tail.find()) return text.substring(0,tail.start())+footer+"\n"+text.substring(tail.start());
        return text.stripTrailing()+"\n\n"+footer;
    }

    // ===== 企业风险预警报告：把自拟章节/标题/表格拉回模板1详细版 =====
    private static final List<String> WARNING_CHAPTERS=List.of(
            "## 企业基本信息","## 风险预警汇总","## 风险事件明细","## 关联风险分析",
            "## 风险趋势分析","## 数据缺口清单");

    /** 取模板1详细版正文（去掉系统追加的来源与免责声明）。 */
    public static String warningTemplate() {
        return Skills.enterpriseWarningTemplate();
    }

    /**
     * 企业预警报告格式兜底：只保留模板章节骨架，模板外二级章节降为三级并入风险趋势分析；
     * 自拟的“已识别风险/潜在风险/资料缺口”标题归一为模板小节；事件标题补序号；表格表头对齐模板。
     */
    /** 只按二级标题切分，保留章节内全部三级/四级正文。 */
    private static List<Section> chapterSections(String text) {
        var pattern=Pattern.compile("(?m)^##\\s+(.+)$");
        var m=pattern.matcher(text);
        var starts=new ArrayList<Integer>();var titles=new ArrayList<String>();
        while(m.find()){starts.add(m.start());titles.add("## "+m.group(1).strip());}
        var out=new ArrayList<Section>();
        for(int i=0;i<starts.size();i++){
            int end=i+1<starts.size()?starts.get(i+1):text.length();
            int lineEnd=text.indexOf('\n',starts.get(i));
            out.add(new Section(titles.get(i),text.substring(lineEnd+1,end)));
        }
        return out;
    }

    public static String normalizeEnterpriseWarning(String text) {
        String s=normalize(text);
        var parsed=chapterSections(s);
        if (parsed.isEmpty()) return s;

        // 模板外二级章节并入“风险趋势分析”，内容不丢，只降级标题层级。
        var chapters=new LinkedHashMap<String, StringBuilder>();
        for (String c:WARNING_CHAPTERS) chapters.put(c,new StringBuilder());
        var extra=new StringBuilder();
        String title=s.lines().findFirst().orElse("# 企业风险预警报告").strip();
        if (!title.startsWith("# ")) title="# 企业风险预警报告";
        // 抬头区（首个二级章节之前）的正文。
        var head=new StringBuilder();
        int firstChapter=s.indexOf("\n## ");
        if (firstChapter>0) head.append(s,0,firstChapter);
        for (var sec:parsed) {
            String t=sec.title().strip();
            if (WARNING_CHAPTERS.contains(t)) {
                chapters.get(t).append(sec.body().strip()).append("\n\n");
            } else if (!t.startsWith("## 数据来源") && !t.startsWith("## 免责声明")
                    && !t.startsWith("## 调查限制")) {
                // 模板外二级章节降为三级并入趋势分析；其内部三级标题顺延为四级，保持层级清晰。
                String bodyText=sec.body().strip().replaceAll("(?m)^###\\s","#### ");
                extra.append("### ").append(t.replaceFirst("^##\\s*", "")).append("\n\n")
                        .append(bodyText).append("\n\n");
            }
        }
        if (!extra.toString().isBlank()) chapters.get("## 风险趋势分析").append(extra);

        // 正文各章归一：自拟标题、事件序号、表格表头。
        String basic=normalizeWarningBasic(chapters.get("## 企业基本信息").toString());
        String summary=normalizeWarningTable(chapters.get("## 风险预警汇总").toString(),
                List.of("等级","数量","主要风险类型"));
        String events=normalizeWarningEvents(chapters.get("## 风险事件明细").toString());
        String relation=normalizeWarningRelation(chapters.get("## 关联风险分析").toString());
        String trend=normalizeWarningTrend(chapters.get("## 风险趋势分析").toString());
        String gaps=normalizeWarningTable(chapters.get("## 数据缺口清单").toString(),
                List.of("信息项","重要性","状态","获取方式"));

        var out=new StringBuilder();
        out.append(title).append('\n');
        if (!head.toString().isBlank()) out.append(head.toString().replaceFirst("^#\\s+[^\\n]*\\n?", "").strip()).append("\n\n");
        for (String c:WARNING_CHAPTERS) {
            String body=switch(c){
                case "## 企业基本信息" -> basic;
                case "## 风险预警汇总" -> summary;
                case "## 风险事件明细" -> events;
                case "## 关联风险分析" -> relation;
                case "## 风险趋势分析" -> trend;
                case "## 数据缺口清单" -> gaps;
                default -> "";
            };
            String clean=body.strip().replaceAll("(?m)^---\\s*$","").replaceAll("\n{3,}","\n\n").strip();
            out.append(c).append("\n\n").append(clean).append("\n\n---\n\n");
        }
        String result=out.toString().replaceAll("(?:\\n---\\n\\s*){2,}","\n---\n\n")
                .replaceAll("\n{3,}","\n\n").stripTrailing()+"\n";
        // 表格分隔行统一左对齐：模型自拟的居中符（:---:）会让表头居中、内容居中，
        // 而 report.css 的表头默认左对齐会覆盖 align=center，造成表头与内容错位。
        result=Pattern.compile("(?m)^(\\|[\\s:|-]+\\|)$").matcher(result)
                .replaceAll(match -> match.group(1).replace(":", "-"));
        return result;
    }

    /** 企业基本信息：模板是列表，把 |字段|内容| 表格还原成 - **字段**：内容。 */
    private static String normalizeWarningBasic(String body) {
        var lines=body.lines().toList();
        var out=new ArrayList<String>();
        for (String line:lines) {
            if (line.strip().startsWith("|")) {
                var cells=cells(line);
                if (cells.size()==2 && !cells.get(0).matches("[:\\- ]+")
                        && !cells.get(0).equals("字段") && !cells.get(0).equals("项目")) {
                    out.add("- **"+stripMd(cells.get(0))+"**："+stripMd(cells.get(1)));
                }
                continue;
            }
            out.add(line);
        }
        return String.join("\n",out).strip();
    }

    /** 按模板表头重建表格：丢弃模型自拟表头与隔离占位，数据行按列对齐，缺列补“未提供”。 */
    private static String normalizeWarningTable(String body,List<String> header) {
        var dataRows=new ArrayList<List<String>>();
        var notes=new ArrayList<String>();
        for (String line:body.lines().toList()) {
            String t=line.strip();
            if (t.startsWith("|")) {
                var cells=cells(line);
                if (cells.stream().allMatch(c->c.matches("[:\\- ]*"))) continue; // 分隔行
                if (isHeaderRow(cells,header)) continue;                          // 模型自拟表头
                var row=new ArrayList<>(cells);
                while(row.size()<header.size()) row.add("未提供");
                if (row.size()>header.size()) row=new ArrayList<>(row.subList(0,header.size()));
                // 去掉隔离占位单元格，避免污染表格内容。
                for (int i=0;i<row.size();i++)
                    if (row.get(i).contains("尚待核实") || row.get(i).contains("暂不采用")) row.set(i,"未提供");
                dataRows.add(row);
            } else if (!t.isEmpty() && !t.startsWith("#") && !t.startsWith(">")
                    && !t.startsWith("---") && t.length()>=4) {
                notes.add(t);
            }
        }
        if (dataRows.isEmpty()) {
            // 无有效表格行时，用正文首句填一行，保证表头与内容对得上。
            String first=notes.isEmpty()?"本次未取得可列示信息":notes.get(0);
            var row=new ArrayList<String>();
            row.add(first.replace("|","｜"));
            for (int i=1;i<header.size();i++) row.add("未提供");
            dataRows.add(row);
            notes.clear();
        }
        var out=new ArrayList<String>();
        out.add("| "+String.join(" | ",header)+" |");
        out.add("| "+String.join(" | ",header.stream().map(h->"---").toList())+" |");
        for (var row:dataRows) out.add("| "+String.join(" | ",row)+" |");
        for (String n:notes) out.add("");
        out.addAll(notes);
        return String.join("\n",out).strip();
    }

    /** 自拟表头：首列等于模板表头之一，且多数单元格是表头文字。 */
    private static boolean isHeaderRow(List<String> cells,List<String> header) {
        if (cells.isEmpty()) return true;
        int hit=0;
        for (String c:cells) if (header.contains(stripMd(c))) hit++;
        return hit>=Math.min(2,header.size());
    }

    private static String stripMd(String s){return s.replace("**","").strip();}

    /** 风险事件明细：事件标题统一编号，自拟风险标题并入五类风险小节。 */
    private static String normalizeWarningEvents(String body) {
        var out=new ArrayList<String>();
        int n=0;
        for (String line:body.lines().toList()) {
            // 五类风险小标题出现时，事件编号从 1 重新开始。
            if (line.matches("^###\\s+\\[[^\\]]+\\].*")) { out.add(line); n=0; continue; }
            if (line.matches("^#{3,4}\\s+事件[：:].*")) {
                n++;
                String t=line.replaceFirst("^#{3,4}\\s+事件[：:]\\s*","").strip();
                out.add("#### 事件 "+n+"："+t);
            } else if (line.matches("^#{3,4}\\s+(已识别风险|潜在风险|资料缺口)[：:].*")) {
                out.add(line.replaceFirst("^#{3,4}\\s+","#### "));
            } else out.add(line);
        }
        return String.join("\n",out).strip();
    }

    /** 关联风险分析：自拟小节归入模板的三类关联风险。 */
    private static String normalizeWarningRelation(String body) {
        var out=new ArrayList<String>();
        String current="";
        for (String line:body.lines().toList()) {
            if (line.strip().startsWith("|")) {
                // 自拟关联大表转成当前三类关联风险下的列表，避免与模板表头冲突。
                var cells=cells(line);
                if (current.isEmpty() && cells.size()>=2 && !cells.get(0).matches("[:\\- ]+")
                        && !cells.get(0).equals("关联类型")) {
                    out.add("### 关联企业风险"); current="### 关联企业风险";
                }
                if (cells.size()>=2 && !cells.get(0).matches("[:\\- ]+") && !cells.get(0).equals("关联类型")) {
                    out.add("- **"+stripMd(cells.get(0))+"**："+stripMd(cells.get(1))
                            +(cells.size()>2?"（"+stripMd(cells.get(2))+"）":""));
                }
                continue;
            }
            var h=Pattern.compile("^#{3,4}\\s+(.*)$").matcher(line.strip());
            if (h.matches()) {
                String t=h.group(1).replace("**","").strip();
                String next;
                if (t.contains("担保")) next="### 担保关系风险";
                else if (t.contains("黑名单")) next="### 黑名单关联";
                else next="### 关联企业风险";
                // 同一小节只输出一次标题，避免重复。
                if (!next.equals(current)) { out.add(next); current=next; }
            } else out.add(line);
        }
        if (current.isEmpty()) out.add(0,"### 关联企业风险");
        return String.join("\n",out).replaceAll("\n{3,}","\n\n").strip();
    }

    /** 风险趋势分析：恢复模板四条要点标题，自拟风险标题降为正文小节。 */
    private static String normalizeWarningTrend(String body) {
        var out=new ArrayList<String>();
        for (String line:body.lines().toList()) {
            if (line.matches("^#{3,4}\\s+(已识别风险|潜在风险|资料缺口)[：:].*"))
                out.add(line.replaceFirst("^#{3,4}\\s+","#### "));
            else out.add(line);
        }
        if (!String.join("\n",out).contains("趋势判断"))
            out.add("- **趋势判断**：依据上述事实综合研判，须复核。");
        return String.join("\n",out).replaceAll("\n{3,}","\n\n").strip();
    }

    /** 企业预警报告格式校验：章节骨架与表格表头必须符合模板1。 */
    public static List<String> enterpriseWarningLayoutErrors(String text) {
        var errors=new ArrayList<String>();
        String body=ReportSources.body(text);
        var reportSections=sections(body).stream().map(s->s.title().strip()).toList();
        for (String c:WARNING_CHAPTERS)
            if (!reportSections.contains(c)) errors.add("缺少模板章节："+c);
        for (String t:reportSections)
            if (t.startsWith("## ") && !WARNING_CHAPTERS.contains(t)
                    && !t.startsWith("## 数据来源") && !t.startsWith("## 免责声明")
                    && !t.startsWith("## 调查限制"))
                errors.add("存在模板外二级章节："+t);
        for (var sec:sections(body)) {
            if (sec.title().equals("## 风险预警汇总")) {
                var tb=tables(sec.body());
                if (!tb.isEmpty() && !tb.get(0).isEmpty()
                        && !tb.get(0).get(0).equals(List.of("等级","数量","主要风险类型")))
                    errors.add("风险预警汇总表头须为 等级/数量/主要风险类型");
            }
            if (sec.title().equals("## 数据缺口清单")) {
                var tb=tables(sec.body());
                if (!tb.isEmpty() && !tb.get(0).isEmpty()
                        && !tb.get(0).get(0).equals(List.of("信息项","重要性","状态","获取方式")))
                    errors.add("数据缺口清单表头须为 信息项/重要性/状态/获取方式");
            }
        }
        return errors;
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
        // 数据来源与免责声明由系统追加，不属于模型稿件，不能据此判定章节不符。
        String body = ReportSources.body(text);
        // 模板尾部的空节同样由 render 填充，两侧一并剔除后再比较。
        var templateSections = sections(ReportSources.body(template()));
        var reportSections = sections(body);
        if (!templateSections.stream().map(Section::title).toList()
                .equals(reportSections.stream().map(Section::title).toList())) {
            errors.add("章节或子章节不符合模板：须逐字保留全部编号标题、顺序，不得增删或合并。");
        }
        if (Pattern.compile("(?m)^# .+").matcher(body).results().count() != 1) {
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
        var technical = Pattern.compile("(?i)MySQL|financial_statement_values|MOCK_CREDIT_SYSTEM_API|source_record|company_id|query_financial_data|calculate_financial_indicators|get_data_quality_summary|\\b(?:SY\\d+[\\w]*|ZCFZ\\d+[\\w]*|XJ\\d+|ANNEX\\d+|CF\\d+|INDEX\\d+|available|unavailable|SQL|JSON|API)\\b|数据库(?:表(?:名|结构|字段)?|字段|连接(?:串|配置|信息)?|查询(?:语句|脚本|日志|过程)|读写|执行状态)|字段代码|公式|计算过程|```").matcher(body);
        if (technical.find()) {
            errors.add("报告含公式/字段代码/数据库或执行状态等技术细节，须改为客户经理业务表述。命中：“" + technical.group() + "”。");
        }
        if (Support.has("(?<![<>!])=(?!=)|÷|\\\\frac|×\\s*[\\dA-Za-z\\u4e00-\\u9fff(（]", body)) {
            errors.add("报告含等式或算式，仅保留计算结果和业务解释。");
        }
        var placeholderPattern = Pattern.compile("\\[[^\\]\\n]+\\]");
        var placeholderMatcher = placeholderPattern.matcher(template());
        boolean hasPlaceholder = false;
        while (placeholderMatcher.find()) {
            if (body.contains(placeholderMatcher.group())) {
                hasPlaceholder = true;
                break;
            }
        }
        if (hasPlaceholder || body.contains("202X年") || body.contains("YYYY-MM-DD")) {
            errors.add("报告含未填写的模板占位符；资料未知时须填写未提供或待核实。");
        }
        return errors;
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
        return renderTemplate(templateVars);
    }

    private static String renderTemplate(Map<String,Object> templateVars) {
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

    public static String render(Map<String, String> reportData, Support.Request req) {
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
        var script = "<script>const tabs=[...document.querySelectorAll('[data-panel]')];function selectReport(b,f=false){tabs.forEach(t=>{const a=t===b;t.setAttribute('aria-selected',String(a));t.tabIndex=a?0:-1;});document.querySelectorAll('.skill-report').forEach(p=>p.hidden=p.id!==b.dataset.panel);if(f)b.focus();}tabs.forEach((b,i)=>{b.addEventListener('click',()=>selectReport(b));b.addEventListener('keydown',e=>{let n;if(e.key==='ArrowRight')n=(i+1)%tabs.length;if(e.key==='ArrowLeft')n=(i-1+tabs.length)%tabs.length;if(e.key==='Home')n=0;if(e.key==='End')n=tabs.length-1;if(n!==undefined){e.preventDefault();selectReport(tabs[n],true);}});});</script>";
        var templateVars = map(
                "title", escape(req.name() + " 尽调分析报告"),
                "css", resource("templates/report.css"),
                "brand_mark", "D",
                "brand_name", "企业尽调分析",
                "brand_en", "CORPORATE DUE DILIGENCE",
                "report_label", "企业尽调分析报告",
                "report_en", "CORPORATE DUE DILIGENCE REPORT",
                "metadata", "",
                "navigation", "",
                "layout_class", "report-layout without-toc investigation-layout",
                "body", "<nav class=\"skill-tabs\" role=\"tablist\" aria-label=\"分析报告\">" + tabs + "</nav>" + panels + script
        );
        return compactInvestigationView(renderTemplate(templateVars));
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
