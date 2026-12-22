package com.credit.report;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Read-only presentation of explicit D1-D7 findings in the existing due-diligence report. */
public final class RedlineReview {
    private RedlineReview() {}
    public static final List<RiskLibrary.Rule> RULES=RiskLibrary.RULES;
    private static final Node SOURCE=NODES.stream().filter(n->n.strategy().riskReview()).findFirst().orElseThrow();
    public record Finding(String status, String excerpt) {}

    public static Map<String, Object> build(Map<String, String> reports, String mode) {
        // Historical report-only preview retains its original interpretation.
        return build(reports,mode,null,"",false,List.of());
    }

    public static Map<String,Object> build(Map<String,String> reports,String mode,Map<String,Object> snapshot,
                                           String period,boolean restricted,List<Object> steps) {
        String report = reports.getOrDefault(SOURCE.key(), "");
        boolean live=snapshot!=null && !"offline".equals(mode);
        Map<String, List<Finding>> found = new LinkedHashMap<>();
        RULES.forEach(r -> found.put(r.code(), new ArrayList<>()));
        if (!"offline".equals(mode)) {
            // Status must come from an explicit result column, never the rule/condition column.
            for (var table : Reports.tables(report)) {
                if (table.isEmpty()) continue;
                var header = table.get(0);
                int statusColumn = -1, basisColumn=-1;
                for (int i = 0; i < header.size(); i++) {
                    if (has("依据|佐证|证据|说明|原因", header.get(i))) basisColumn=i;
                    else if(statusColumn<0 && has("结果|结论|状态|是否触发|判定", header.get(i))) statusColumn=i;
                }
                if (statusColumn < 0) continue;
                for (var row : table.subList(1, table.size())) {
                    if (row.size() <= statusColumn) continue;
                    String result = row.get(statusColumn);
                    String text = String.join("；", row);
                    for (var rule : RULES) {
                        if (has("(?<![A-Za-z0-9_])" + rule.code() + "(?![A-Za-z0-9_])", row.get(0))) {
                            String status = has("缺失|无法|待核实|未取得|资料不足|未接入", text) ? "pending" : classify(result);
                            String basis=basisColumn<0 || basisColumn>=row.size()?"":row.get(basisColumn).strip();
                            if (basis.isBlank() || basis.equals(rule.basis()) || basis.equals(rule.condition())
                                    || basis.matches("[-—/无空\\s]+") || has("待补|未提供|未获取|无法|不足|缺失|待核|未核实|不详|未知|无依据|无证据",basis))
                                status="pending";
                            found.get(rule.code()).add(new Finding(status, excerpt(text)));
                        }
                    }
                }
            }
            // Reports without result tables may state an explicit D-code conclusion in prose.
            for (String line : report.split("\\R")) {
                if (line.strip().startsWith("|")) continue;
                for (var rule : RULES) {
                    var code = Pattern.compile("(?<![A-Za-z0-9_])" + rule.code() + "(?![A-Za-z0-9_])").matcher(line);
                    while (code.find()) {
                        String before = line.substring(Math.max(0, code.start() - 20), code.start());
                        String after = line.substring(code.end(), Math.min(line.length(), code.end() + 24));
                        if (has("触发|命中|待核实|待核查|无法判定|无法判断", before + after)) {
                            found.get(rule.code()).add(new Finding(live?"pending":classify(line), excerpt(line)));
                            break;
                        }
                    }
                }
            }
        }
        var items = new ArrayList<Object>();
        int triggered = 0, clear = 0, pending = 0;
        for (var rule : RULES) {
            var findings = found.get(rule.code());
            Set<String> statuses = new LinkedHashSet<>();
            findings.forEach(f -> statuses.add(f.status()));
            String status = statuses.size() == 1 ? statuses.iterator().next() : "pending";
            String reason;
            if ("offline".equals(mode)) reason = "离线预览未执行模型业务分析，本项未进行红线核查。";
            else if (findings.isEmpty()) reason = "尽调报告未给出该项明确判断；不能将未提及或未见异常视为未触发。";
            else if (statuses.size() > 1) reason = "报告中的判断存在差异或包含资料不足，请结合下方原文复核。";
            else reason = switch (status) {
                case "triggered" -> "已有报告提示触发；应在摘要中红色警示并建议暂停授信，待核实后重新评估。此处不代表人工确认。";
                case "clear" -> "已有报告列示未触发；仅展示原报告判断，不代表新增核验或人工审批。";
                default -> "已有报告包含待核实、资料缺口或无法判定的表述，当前不作通过判断。";
            };
            String semantic=status;
            var calculation=RiskLibrary.calculate(rule,live?snapshot:Map.of(),period);
            var missing=new ArrayList<String>();
            var evidence=new ArrayList<Object>();
            for(String value:calculation.evidence()) evidence.add(map("source","年度财务科目","excerpt",value));
            if(live){
                missing.addAll(calculation.missing());
                String computed=calculation.status();
                if(computed.equals("pending")){
                    status="pending";
                    reason=calculation.reason();
                } else if(!computed.equals("semantic")){
                    boolean conflict=statuses.stream().anyMatch(x->!x.equals("pending")&&!x.equals(computed));
                    status=conflict?"pending":computed;
                    reason=conflict?"规则计算与报告判断冲突，须人工复核。":calculation.reason();
                } else {
                    for(String id:rule.steps()) {
                        var refs=steps.stream().map(Support::obj)
                                .filter(step->id.equals(step.get("step")) && "completed".equals(step.get("result_status"))
                                        && arr(step.get("missing_sources")).isEmpty() && arr(step.get("unavailable_refs")).isEmpty())
                                .flatMap(step->arr(step.get("evidence_refs")).stream()).map(Object::toString)
                                .filter(ref->!ref.isBlank()).distinct().limit(5).toList();
                        if(refs.isEmpty()) missing.add(id);
                        else evidence.add(map("agent",SOURCE.key(),"source",SOURCE.label()+" "+id,"excerpt",excerpt(String.join("、",refs))));
                    }
                    if(restricted || !missing.isEmpty()) status="pending";
                    if(status.equals("pending")){
                        missing.add(rule.basis());
                        reason=calculation.reason()+"缺少一致且有具体依据的智能体判断，须人工核实。";
                    } else reason=calculation.reason()+reason;
                }
            }
            switch (status) { case "triggered" -> triggered++; case "clear" -> clear++; default -> pending++; }
            evidence.addAll(findings.stream().map(Finding::excerpt).distinct().limit(3)
                    .map(text -> map("agent", SOURCE.key(), "source", SOURCE.label()+"报告", "excerpt", text)).toList());
            items.add(map("code", rule.code(), "title", rule.title(), "condition", rule.condition(),
                    "basis", rule.basis(), "status", status, "method",live?rule.method():"report_only",
                    "severity",rule.severity(),"missing_evidence",missing,"semantic_status",semantic,
                    "calculation_status",live?calculation.status():"not_run",
                    "status_label", switch (status) { case "triggered" -> "提示触发"; case "clear" -> "未触发"; default -> "待核实"; },
                    "reason", reason, "evidence", evidence));
        }
        return map("schema_version", 1, "display_only", true, "policy_hash",RiskLibrary.HASH,"source", live?"rules_and_reports":"existing_reports", "mode", mode,
                "notice", live?"财务规则计算与智能体判断仅供复核，证据不足或冲突时保留待核实。":"仅展示原报告判断，未重新核验。",
                "counts", map("triggered", triggered, "pending", pending, "clear", clear), "items", items);
    }

    /** 将已复核的状态写回摘要与明细，不将模型原判当作规则结果。 */
    public static String render(String report,Map<String,Object> review) {
        var table=new StringBuilder("### 红线核查表\n\n| 编号 | 核查事项 | 结果 | 依据及限制 |\n|---|---|---|---|\n");
        var groups=new LinkedHashMap<String,List<String>>();
        for (var raw:arr(review.get("items"))) {
            var item=obj(raw);
            String code=str(item.get("code")),label=str(item.get("status_label"));
            groups.computeIfAbsent(label,k->new ArrayList<>()).add(code);
            table.append("| ").append(code).append(" | ").append(item.get("title")).append(" | ").append(label)
                    .append(" | ").append(str(item.get("reason")).replace("|","／")).append(" |\n");
        }
        String summary=String.join("，",groups.entrySet().stream().map(e->e.getKey()+e.getValue().size()+"项").toList())+"，详见红线核查表。";
        var lines=new ArrayList<String>();
        boolean inserted=false;
        var source=report.lines().toList();
        for (int i=0;i<source.size();i++) {
            String line=source.get(i),plain=line.replace("**","").strip();
            if (plain.startsWith("|") && i+1<source.size() && source.get(i+1).strip().matches("\\|[ :|\\-]+")) {
                int end=i+2;
                while (end<source.size() && source.get(end).strip().startsWith("|")) end++;
                if (has("结果|判定|结论|触发|状态",plain) && source.subList(i+2,end).stream()
                        .anyMatch(row->row.matches("\\h*\\|\\h*\\**D\\d+\\b.*"))) {
                    i=end-1;
                    continue;
                }
            }
            if (plain.matches("#{1,6}\\h*红线核查表.*")) continue;
            if (plain.matches(">?\\h*红线预警[：:].*")) {
                lines.add("> **红线预警**："+summary);
                continue;
            }
            if (has("D\\d+|红线",plain) && has("触发|命中|排除红线",plain)) {
                line=line.replaceAll("[^。；|]*(?:D\\d+|红线)[^。；|]*(?=[。；|]|$)","红线判断见红线核查表");
            }
            if (!inserted && plain.matches("## (调查信息|数据来源|免责声明).*")) {
                lines.add(table.toString());
                inserted=true;
            }
            lines.add(line);
        }
        if (!inserted) lines.add("\n"+table);
        return String.join("\n",lines);
    }

    public static String classify(String text) {
        if (has("待核实|待核查|无法|不能|未提供|未取得|未接入|缺失|不足|不完整|尚未|待补充|未确认|待确认|可能|疑似|未发现|未见|一旦|如果|如触发", text)) return "pending";
        boolean negative = has("未触发|不触发|未命中|不构成|无触发|不满足", text) || text.strip().equals("否");
        String positiveText = text.replaceAll("未触发|不触发|未命中|无触发", "");
        if (negative && has("触发|命中", positiveText)) return "pending";
        // A template choice such as [触发/未触发/待核实] is never a finding.
        if (text.contains("/") && has("触发", text)) return "pending";
        if (negative) return "clear";
        return has("触发|命中", text) || text.strip().equals("是") ? "triggered" : "pending";
    }

    private static String excerpt(String text) {
        text = redact(text.replaceAll("^[>\\s]+", "").replace("**", "").strip());
        return text.substring(0, text.offsetByCodePoints(0, Math.min(600, text.codePointCount(0, text.length()))));
    }

    public static Map<String, Object> fromArtifacts(Map<String, Path> artifacts, String mode) {
        try {
            Path saved = artifacts.get("redline_review");
            if (saved != null && Files.isRegularFile(saved)) return obj(parse(Files.readString(saved)));
            Path due = artifacts.get(SOURCE.key());
            return build(due != null && Files.isRegularFile(due) ? Map.of(SOURCE.key(), Files.readString(due)) : Map.of(), mode);
        } catch (Exception unavailable) {
            return build(Map.of(), mode);
        }
    }
}
