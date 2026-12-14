package com.credit;

import static com.credit.Support.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Read-only presentation of explicit D1-D7 findings in the existing due-diligence report. */
final class RedlineReview {
    private RedlineReview() {}
    record Rule(String code, String title, String condition, String basis) {}
    static final List<Rule> RULES = List.of(
        new Rule("D1", "逃废债 / 法院强制执行", "企业或实控人在征信系统有未结清逃废债、法院强制执行记录", "征信报告 + 法院被执行人名单"),
        new Rule("D2", "淘汰类 / 严格限制类产业", "企业属于《产业结构调整指导目录》淘汰类或严格限制类", "发改委现行产业目录"),
        new Rule("D3", "经营现金流与有息负债", "经营现金流连续3年为负，且有息负债持续增加", "现金流量表 + 负债明细"),
        new Rule("D4", "经营真实性重大异常", "生产经营真实性验证发现重大异常（如税负率严重偏低、流水与合同严重不匹配）", "步骤6交叉验证结果"),
        new Rule("D5", "关联方逾期与互保", "关联方存在大额未偿还逾期，且与申请企业有互保关系", "征信报告 + 担保链核查"),
        new Rule("D6", "存贷双高", "货币资金余额 > 总负债20%，同时持有大额短期借款", "资产负债表核查"),
        new Rule("D7", "实控人高比例股权质押", "实际控制人近1年内高比例股权质押（> 80%）且无补救措施", "工商股权质押登记")
    );
    record Finding(String status, String excerpt) {}

    static Map<String, Object> build(Map<String, String> reports, String mode) {
        String report = reports.getOrDefault("due_diligence", "");
        Map<String, List<Finding>> found = new LinkedHashMap<>();
        RULES.forEach(r -> found.put(r.code(), new ArrayList<>()));
        if (!"offline".equals(mode)) {
            // Status must come from an explicit result column, never the rule/condition column.
            for (var table : Reports.tables(report)) {
                if (table.isEmpty()) continue;
                var header = table.get(0);
                int statusColumn = -1;
                for (int i = 0; i < header.size(); i++) {
                    if (has("结果|结论|状态|是否触发|判定", header.get(i))) { statusColumn = i; break; }
                }
                if (statusColumn < 0) continue;
                for (var row : table.subList(1, table.size())) {
                    if (row.size() <= statusColumn) continue;
                    String result = row.get(statusColumn);
                    String text = String.join("；", row);
                    for (var rule : RULES) {
                        if (has("(?<![A-Za-z0-9])" + rule.code() + "(?![0-9])", text)) {
                            String status = has("缺失|无法|待核实|未取得|资料不足|未接入", text) ? "pending" : classify(result);
                            found.get(rule.code()).add(new Finding(status, excerpt(text)));
                        }
                    }
                }
            }
            // Reports without result tables may state an explicit D-code conclusion in prose.
            for (String line : report.split("\\R")) {
                if (line.strip().startsWith("|")) continue;
                for (var rule : RULES) {
                    var code = Pattern.compile("(?<![A-Za-z0-9])" + rule.code() + "(?![0-9])").matcher(line);
                    while (code.find()) {
                        String before = line.substring(Math.max(0, code.start() - 20), code.start());
                        String after = line.substring(code.end(), Math.min(line.length(), code.end() + 24));
                        if (has("触发|命中|待核实|待核查|无法判定|无法判断", before + after)) {
                            found.get(rule.code()).add(new Finding(classify(line), excerpt(line)));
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
            switch (status) { case "triggered" -> triggered++; case "clear" -> clear++; default -> pending++; }
            var evidence = findings.stream().map(Finding::excerpt).distinct().limit(3)
                    .map(text -> map("agent", "due_diligence", "source", "尽调主引擎报告", "excerpt", text)).toList();
            items.add(map("code", rule.code(), "title", rule.title(), "condition", rule.condition(),
                    "basis", rule.basis(), "status", status,
                    "status_label", switch (status) { case "triggered" -> "报告提示触发"; case "clear" -> "报告列示未触发"; default -> "待核实"; },
                    "reason", reason, "evidence", evidence));
        }
        return map("schema_version", 1, "display_only", true, "source", "existing_reports", "mode", mode,
                "notice", "仅汇总已有尽调报告中的 D1–D7 判断，不代表独立核验、人工复核或授信审批。当前业务数据含模拟数据。",
                "counts", map("triggered", triggered, "pending", pending, "clear", clear), "items", items);
    }

    static String classify(String text) {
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

    static Map<String, Object> fromArtifacts(Map<String, Path> artifacts, String mode) {
        try {
            Path saved = artifacts.get("redline_review");
            if (saved != null && Files.isRegularFile(saved)) return obj(parse(Files.readString(saved)));
            Path due = artifacts.get("due_diligence");
            return build(due != null && Files.isRegularFile(due) ? Map.of("due_diligence", Files.readString(due)) : Map.of(), mode);
        } catch (Exception unavailable) {
            return build(Map.of(), mode);
        }
    }
}
