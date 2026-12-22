package com.credit.agent;

import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

/** 宽容合并与始终交付：模型返回完整报告或修订仍有问题时，都要保住正文。 */
public class ReportDraftRecoveryTest {
    static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        var full="# 财务报表深度分析\n\n"
                + "## 一、公司概况与分析框架\n\n"
                + "营业收入2025年同比增长4.17%，需结合回款判断现金转化。\n\n"
                + "## 二、盈利能力分析\n\n"
                + "毛利率由29.6%升至30.0%，盈利质量稳定。\n\n"
                + "## 三、现金流分析\n\n"
                + "经营现金流为正，扣除资本开支后不足以覆盖本息。\n";
        var section="## 二、盈利能力分析\n";
        var repair=new DirectReport.Repair(full,section,full.indexOf(section),full.indexOf("## 三"));

        check(TextDrafts.usable(full),"full report usable");
        check(TextDrafts.complete(full),"full report complete");
        check(TextDrafts.sections(full)==3,"section count");

        // A：模型在局部修订模式下返回完整报告，应被直接采纳为全文草稿。
        var merged=repair.merge(full);
        check(merged!=null && merged.strip().equals(full.strip()),"full draft adopted instead of rejected");

        // 局部稿仍按原位置合并。
        var patch="## 二、盈利能力分析\n\n毛利率提升，盈利能力改善。";
        var patched=repair.merge(patch);
        check(patched!=null && patched.contains("毛利率提升，盈利能力改善。"),"local patch merged");
        check(patched.contains("## 三、现金流分析"),"local patch keeps other sections");

        // 空稿或缺正文的修订仍被拒绝。
        check(repair.merge("")==null,"blank rejected");
        check(repair.merge("## 二、盈利能力分析\n")==null,"heading-only rejected");
        check(!TextDrafts.usable("## 一\n\n---\n"),"non-content rejected");

        // D：最优稿选择——错误更少、正文更完整的稿件优先。
        var limited="# 财报\n本次仅列示分项核查记录。请逐项复核，不能据此排除风险或作出授信决定。";
        var drafts=List.of(
                new TextDrafts.Candidate(limited,8),
                new TextDrafts.Candidate(full,2),
                new TextDrafts.Candidate("# 财报",0));
        var best=TextDrafts.best(drafts);
        check(best!=null && full.strip().equals(best.markdown().strip()),"best draft chosen by errors then sections");
        check(TextDrafts.usable(best.markdown()),"best draft has content");

        System.out.println("PASS tolerant merge and best-draft delivery");
    }
}
