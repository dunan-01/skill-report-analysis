package com.credit.agent;

import com.credit.report.Reports;
import com.credit.report.ReportSources;
import static com.credit.support.Support.*;

/** 财务报告的纯排版偏差应由 Java 兜底，不应触发模型反复修订。 */
public final class ReportFormatFallbackTest {
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }

    public static void main(String[] args) {
        String draft = """
                # 财务分析报告

                **企业名称**：测试公司

                ### 1.3 数据来源与质量评估

                - **审计意见类型**：未取得审计报告，无法核实类型，需要后续补充审计报告全文和附注资料才能完成判断。
                - **会计政策变更**：未取得附注，无法判断。
                - **合并报表范围变化**：未取得附注，无法判断。
                - **数据完整性**：核心科目完整，但审计报告全文、报表附注、行业均值、投资现金流明细、关联方明细等未提供，需要后续补充核对，且部分数据仅来源于模拟接口，需人工复核。
                  - 审计报告全文——未提供；
                  - 行业均值——未取得；

                ## 二、盈利能力分析

                ### 2.1 核心盈利指标

                | 项目 | 数值 |
                |------|------|
                | 毛利率 | 30% |

                ### 潜在风险：营运资金占用扩大

                这是一段有实质内容的分析文字，说明营运资金占用扩大的原因和影响。

                ### 6.1 净资产收益率三因素拆解

                | 因素 | 2023年 | 2024年 | 2025年 | 变动趋势 |
                |------|--------|--------|--------|----------|
                | 净利率（归母） | 12.11% | 12.26% | 12.41% | 微幅上升 |
                | 总资产周转率 | 0.70次 | 0.69次 | 0.68次 | 逐年下降 |

                ### 7.2 报表勾稽关系验证

                | 验证项目 | 结果 |
                |----------|------|
                | 资产与负债及所有者权益合计相等 | 一致 |
                | 净利润与权益变动匹配 | 无法验证 |

                ### 5.1 三大现金流概览与信号

                | 项目 | 2023年 | 2024年 | 2025年 |
                |------|--------|--------|--------|
                | 经营现金流 | 100万元 | 110万元 | 120万元 |
                | **现金流组合** | 经营为正 | — | — |

                ### 4.2 偿债能力指标

                未包含"一年内到期的非流动负债"（ZCFZ58），且关联资金占用率状态为unavailable。
                资产＝负债+权益。

                ## 数据来源

                ## 免责声明
                """;
        String norm = Reports.cleanExplanations(Reports.normalizeFinancial(draft));

        check(!norm.contains("### 潜在风险"), "extra heading demoted");
        check(norm.contains("**潜在风险：营运资金占用扩大**"), "heading text preserved");
        check(norm.contains("这是一段有实质内容的分析文字"), "demoted heading keeps body");
        check(norm.contains("| 贡献度 |") && !norm.contains("| 变动趋势 |"), "du pont header normalized");
        check(norm.contains("| 净利率 |"), "net margin alias normalized");
        check(norm.contains("| 典型解读 |"), "cash flow interpretation row filled");
        check(!norm.contains("ZCFZ58") && !norm.contains("unavailable"), "technical codes removed");
        check(!norm.contains("资产＝负债+权益"), "equation rewritten");
        check(norm.contains("**分析人**") && norm.contains("**复核人**") && norm.contains("**报告日期**"),
                "footer fields supplied");
        check(norm.contains("- 资产与负债及所有者权益合计相等：一致"), "extra table flattened into list");

        var quality = Reports.sections(norm).stream().filter(s -> s.title().contains("1.3")).findFirst().orElseThrow();
        check(quality.body().lines().filter(l -> l.strip().startsWith("- ")).count() == 4, "four quality notes");
        int qualityChars = quality.body().lines().map(String::strip)
                .filter(l -> !l.isEmpty()).mapToInt(String::length).sum();
        check(qualityChars <= 220, "quality notes within 220 chars: " + qualityChars);

        // 系统追加的数据来源/免责声明不应被算作模型稿件违规。
        String full = Reports.template();
        check(Reports.financialLayoutErrors(full).equals(Reports.financialLayoutErrors(ReportSources.body(full))),
                "system sections are not model violations");
        System.out.println("PASS financial format fallback and system-section tolerance");
    }
}
