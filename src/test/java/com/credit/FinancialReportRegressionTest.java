package com.credit;
import com.credit.support.Support;
import com.credit.report.Reports;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** Real failed-run replay plus data-preservation invariants; no remote model calls. */
public class FinancialReportRegressionTest {
    static int checks;
    static void check(boolean condition,String message){checks++;if(!condition)throw new AssertionError(message);}
    public static void main(String[]args)throws Exception{
        Path dir=Path.of(args.length>0?args[0]:"runs/fbc5f56e46fb4640b684bee2fda8ef38/diagnostics/financial");
        if(!Files.isDirectory(dir))System.out.println("SKIP historical replay: raw run files unavailable; preservation invariants still run");
        Path out=Files.createTempDirectory("credit-financial-replay-");
        for(int i=1;i<=3;i++){
            Path input=dir.resolve("attempt_"+i+".raw.md");
            if(!Files.exists(input))continue;
            String raw=Files.readString(input),fixed=Reports.normalizeFinancial(raw);
            check(java.util.regex.Pattern.compile("(?m)^# .+").matcher(fixed).find(),"main title survives attempt "+i);
            for(String label:List.of("企业名称","股票代码","分析日期","核心结论","红线警示","免责声明"))check(fixed.contains(label),label+" survives attempt "+i);
            check(Reports.sections(raw).stream().map(x->Reports.key(x.title().replaceFirst("^#+\\s*",""))).filter(k->!k.isEmpty()).toList().equals(Reports.sections(fixed).stream().map(x->Reports.key(x.title().replaceFirst("^#+\\s*",""))).filter(k->!k.isEmpty()).toList()),"all chapters survive attempt "+i);
            var errors=Reports.validateFinancial(fixed);
            if(i==3)check(errors.isEmpty(),"real third-round report passes without losing content or weakening the template contract: "+errors);
            check(!errors.contains("须有且仅有一个报告主标题。"),"title no longer lost");
            check(errors.stream().noneMatch(e->e.startsWith("缺少字段：")),"formatted metadata is recognized");
            write(out.resolve("attempt_"+i+".md"),fixed);write(out.resolve("attempt_"+i+".json"),json(errors));
            System.out.println("Replay attempt "+i+" remaining genuine validation issues: "+json(errors));
        }
        String sample="# 测试财报\n\n**企业名称**：测试企业\n\n### 2.1 核心盈利指标\n\n| 指标 | 2025 |\n| --- | --- |\n| 净利率 | 2025 |\n| 总资产收益率 | 7.25% |\n\n### 8.4 投资/经营决策参考\n\n现金流风险须核实。\n\n**免责声明**：仅供参考。";
        String normalized=Reports.normalizeFinancial(sample);
        check(normalized.contains("# 测试财报"),"later subsections never clear prior output");
        check(normalized.contains("| 净利率 | 2025 |"),"a financial value equal to a year is not changed");
        check(normalized.contains("2025年：7.25%"),"supplemental ROA value and year are preserved");
        check(normalized.contains("现金流风险须核实。"),"risk facts are retained");
        check(!Reports.sections("## 一\n第一章内容\n## 二\n第二章内容").get(0).body().contains("## 二"),"chapter body stops before next heading");
        check(!Reports.validateFinancial("# 缺失章节\n\n**企业名称**：测试企业").isEmpty(),"incomplete report still rejected");
        System.out.println("PASS "+checks+" report preservation assertions; replay outputs: "+out);
    }
}
