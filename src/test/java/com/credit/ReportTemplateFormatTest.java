package com.credit;
import com.credit.support.Support;
import com.credit.agent.Skills;
import com.credit.report.Reports;
import static com.credit.support.Support.*;
import java.util.*;

/** 非主引擎技能报告模板：主标题一级且不带“模板”，末尾数据来源/免责声明格式统一。 */
public final class ReportTemplateFormatTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    static String firstLine(String s) {
        for (var line : s.split("\n")) if (!line.strip().isEmpty()) return line.strip();
        return "";
    }

    public static void main(String[] args) throws Exception {
        // 除主引擎 credit-due-diligence 外的 8 个技能，进入模型的交付模板。
        Map<String, String> templates = new LinkedHashMap<>();
        templates.put("industry", "skills/credit-industry-analysis/assets/industry-analysis-template.md");
        templates.put("risk_evidence", "skills/credit-risk-cot/assets/cot-report-template.md");
        templates.put("verification", "skills/vlm-verifier/assets/verification-report-template.md");
        templates.put("equity", "skills/equity-penetration-analysis/assets/equity-penetration-template.md");
        templates.put("financial", "skills/financial-report-analysis/assets/financial-report-template.md");
        templates.put("related_party", "skills/credit-related-party-detection/assets/related-party-report-template.md");
        templates.put("risk_extraction", "skills/credit-risk-extraction/assets/risk-extraction-report-template.md");

        String disclaimer = "本报告基于模拟企业数据及上游分析报告生成";
        String sourceLine = "- 企业工商信息：元素工商接口（模拟数据）";
        for (var entry : templates.entrySet()) {
            String key = entry.getKey();
            String delivered = Skills.delivery(Support.resource(entry.getValue()));
            String first = firstLine(delivered);
            check(first.startsWith("# "), key + " 主标题为一级标题：" + first);
            check(!first.contains("模板"), key + " 主标题不带模板二字：" + first);
            check(delivered.contains("## 数据来源"), key + " 含数据来源二级标题");
            check(delivered.contains("## 免责声明"), key + " 含免责声明二级标题");
            check(!delivered.contains(sourceLine), key + " 不预填工商来源");
            check(!delivered.contains(disclaimer), key + " 不预填模拟声明");
        }

        // 财报骨架与测试样稿同样使用新主标题、新末尾格式。
        check(firstLine(Reports.skeleton(List.of("2025"))).equals("# 财务分析报告"), "财报骨架主标题统一");
        var sampleReq = new Support.Request("TEST001", "测试企业", "2025", "贷前尽调", "tester", "agentscope", Map.of());
        var sampleData = map("2025", map("raw_fields", map(), "指标", map()));
        String sample = ReportFixtures.financial(sampleReq, sampleData);
        check(sample.contains("## 数据来源"), "财报测试样稿含统一数据来源标题");
        check(sample.contains("## 免责声明"), "财报测试样稿含统一免责声明标题");
        check(!sample.contains(sourceLine) && !sample.contains(disclaimer), "财报样稿不预设取数");
        check(Reports.validateFinancial(sample).isEmpty(), "财报测试样稿通过交付校验：" + Reports.validateFinancial(sample));
        check(Reports.normalizeFinancial(sample).contains("## 免责声明"), "财报规范化保留免责声明标题");
        // 企业风险预警模板（图三来源）同步为同一文案。
        String ew = Skills.enterpriseWarningTemplate();
        check(firstLine(ew).equals("# 企业风险预警报告"), "企业风险预警主标题统一");
        check(!ew.contains(sourceLine) && !ew.contains(disclaimer), "企业风险预警末尾格式统一");
        // 思维链独立免责声明模板同步为统一格式。
        String cotDisclaimer = Support.resource("skills/credit-risk-cot/assets/disclaimer-template.md");
        check(cotDisclaimer.contains("## 数据来源") && !cotDisclaimer.contains(disclaimer), "思维链免责声明模板同步");

        // 主引擎同样由系统生成来源。
        String due = Support.resource("skills/credit-due-diligence/assets/due-diligence-report-template.md");
        check(due.contains("## 数据来源") && !due.contains("## 数据声明"), "主引擎不预填数据声明");

        System.out.println("PASS " + checks + " report template format assertions");
    }
}
