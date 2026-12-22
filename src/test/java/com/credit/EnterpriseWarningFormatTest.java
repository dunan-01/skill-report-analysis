package com.credit;

import com.credit.report.Reports;
import static com.credit.support.Support.*;

/** 企业预警报告按模板1详细版归一：章节骨架、表格表头、事件编号与自拟标题。 */
public final class EnterpriseWarningFormatTest {
    static int checks;
    static void check(boolean ok,String msg){checks++;if(!ok)throw new AssertionError(msg);}

    public static void main(String[] args) throws Exception {
        String sample="""
                # 企业风险预警报告

                ## 企业基本信息

                | 字段 | 内容 |
                |------|------|
                | 企业名称 | 测试公司 |
                | 经营状态 | 存续 |

                ## 风险预警汇总

                | 等级 | 数量 | 主要风险类型 |
                |------|------|-------------|
                | 🔴 重警 | 0 件 | — |
                | 🟠 中警 | 1 件 | 现金流缺口 |

                ## 风险事件明细

                ### [司法风险]
                #### 事件：司法诉讼记录
                事实与来源：无诉讼。

                ### [经营风险]
                #### 事件：行政处罚记录
                事实与来源：无处罚。

                ## 关联风险分析

                | 关联类型 | 关联方名称 | 穿透深度 |
                |---------|-----------|---------|
                | 股权关联 | 甲公司 | L1 |

                ### 担保关联与征信信息
                未取得征信报告。

                ## 风险趋势分析

                ### 已识别风险：偿债能力与现金流缺口风险
                事实与来源：经营现金流为正。

                ## 经营真实性交叉验证

                ### 发票收入与账户资金流入匹配
                匹配差异约3%。

                ## 财务健康初步评估

                | 财务指标 | 2025年 |
                |---------|-------|
                | 净利率 | 12.41% |

                ## 数据缺口清单

                | 信息项 | 重要性 | 状态 | 获取方式 |
                |--------|:-----:|:----:|---------|
                | 审计报告 | 必须 | 未获取 | 客户提供 |

                ## 数据来源

                ## 免责声明
                """;

        String norm=Reports.normalizeEnterpriseWarning(sample);

        // 章节骨架严格对齐模板1。
        var titles=Reports.sections(norm).stream().map(s->s.title()).toList();
        check(titles.contains("## 企业基本信息"),"企业基本信息保留");
        check(titles.contains("## 风险事件明细"),"风险事件明细保留");
        check(titles.contains("## 关联风险分析"),"关联风险分析保留");
        check(titles.contains("## 风险趋势分析"),"风险趋势分析保留");
        check(titles.contains("## 数据缺口清单"),"数据缺口清单保留");
        check(!titles.contains("## 经营真实性交叉验证"),"模板外二级章节降级");
        check(titles.stream().noneMatch(t->t.startsWith("## 已识别风险")),"自拟风险标题不占二级章节");
        check(Reports.enterpriseWarningLayoutErrors(norm).isEmpty(),"归一化后无格式错误："+Reports.enterpriseWarningLayoutErrors(norm));

        // 企业基本信息表格还原为列表。
        check(norm.contains("- **企业名称**：测试公司"),"基本信息表格转列表");
        check(!norm.contains("| 字段 | 内容 |"),"自拟基本信息表头移除");

        // 事件编号按五类风险重置。
        check(norm.contains("#### 事件 1：司法诉讼记录"),"司法风险事件1");
        check(norm.contains("#### 事件 1：行政处罚记录"),"经营风险事件重新从1开始");

        // 关联风险自拟表格转列表，小节归入模板三类。
        check(norm.contains("### 关联企业风险"),"关联企业风险小节");
        check(norm.contains("### 担保关系风险"),"担保信息归入担保小节");
        check(!norm.contains("| 关联类型 | 关联方名称 | 穿透深度 |"),"自拟关联表头移除");

        // 模板表格表头对齐。
        check(norm.contains("| 等级 | 数量 | 主要风险类型 |"),"风险预警汇总表头对齐");
        check(norm.contains("| 信息项 | 重要性 | 状态 | 获取方式 |"),"数据缺口清单表头对齐");
        check(norm.contains("| 审计报告 | 必须 | 未获取 | 客户提供 |"),"数据缺口内容保留");

        // 表格分隔行统一左对齐：去除居中/右对齐冒号，避免表头 left 与内容 center 错位。
        check(norm.lines().noneMatch(l -> l.matches("\\|[\\s:|-]*:[\\s:|-]*\\|")),
                "表格分隔行不含对齐冒号：" + norm.lines().filter(l -> l.strip().startsWith("|")).toList());
        check(norm.contains("|-----------|:-----:|:----:|---------|") == false, "样例居中分隔行已归一");

        // report.css 必须让 align 属性生效，作为历史报告渲染兜底。
        String css=resource("templates/report.css");
        check(css.contains(".prose th[align=\"center\"]") && css.contains("text-align: center"),
                "report.css 尊重表格居中对齐");

        System.out.println("PASS "+checks+" enterprise warning format assertions");
    }
}
