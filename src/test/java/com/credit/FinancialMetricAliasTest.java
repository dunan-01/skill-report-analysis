package com.credit;
import com.credit.support.Support;
import com.credit.report.Reports;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** Replay actual failed reports; preserve every number and accounting qualification. */
public class FinancialMetricAliasTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static Map<String,List<List<List<String>>>> data(String md){var result=new LinkedHashMap<String,List<List<List<String>>>>();Reports.sections(md).forEach(s->result.put(s.title(),Reports.tables(s.body())));return result;}
    public static void main(String[]args)throws Exception{
        Path dir=Path.of("runs/f87fd9a0eada4ad1ac3941875d73778b/diagnostics/financial");
        Path out=Files.createTempDirectory("credit-alias-replay-");String recovered=null;
        for(int attempt=1;attempt<=3;attempt++){
            Path path=dir.resolve("attempt_"+attempt+".raw.md");if(!Files.exists(path))continue;
            String raw=Files.readString(path),normalized=Reports.normalizeFinancial(raw);
            var errors=Reports.validateFinancial(normalized);
            check(errors.isEmpty(),"real attempt "+attempt+" passes without relaxing contract: "+errors);
            var before=data(raw);var after=data(normalized);
            check(before.keySet().equals(after.keySet()),"all chapter headings retained");
            for(String section:before.keySet()){
                var tables=before.get(section);check(tables.size()==after.get(section).size(),"table count retained");
                for(int i=0;i<tables.size();i++){
                    var a=tables.get(i);var b=after.get(section).get(i);check(a.size()==b.size(),"row count retained");
                    for(int r=0;r<a.size();r++)check(a.get(r).subList(1,a.get(r).size()).equals(b.get(r).subList(1,b.get(r).size())),"all data and evaluation cells preserved: "+section);
                }
            }
            check(normalized.contains("归母口径")&&normalized.contains("近似估算")&&normalized.contains("有息负债中"),"accounting and denominator qualifications retained");
            check(normalized.equals(Reports.normalizeFinancial(normalized)),"repeat normalization adds no duplicate notes");
            write(out.resolve("attempt_"+attempt+".md"),normalized);write(out.resolve("attempt_"+attempt+".validation.json"),json(errors));
            recovered=normalized;
        }
        // Always run independent checks even if historical run files are not shipped.
        String sample="### 2.1 核心盈利指标\n\n| 指标 | 2025年 | 评价 |\n|---|---|---|\n| **净利率（归母口径）** | 12.41% | 稳定 |\n\n### 2.3 盈利质量评估\n\n| 指标 | 2025年 | 评价 |\n|---|---|---|\n| 净现比（归母口径） | 1.19 | 良好 |\n";
        String normalized=Reports.normalizeFinancial(sample);
        check(normalized.contains("| 净利率 | 12.41% | 稳定 |")&&normalized.contains("| 净现比 | 1.19 | 良好 |"),"explicit aliases canonicalized across sections");
        check(normalized.contains("净利率（归母口径）")&&normalized.contains("净现比（归母口径）"),"qualifications preserved as prose");
        String different=Reports.normalizeFinancial(sample.replace("净利率（归母口径）","净利率（扣非口径）"));
        check(Reports.tables(different).get(0).get(1).get(0).equals("净利率（扣非口径）"),"different accounting basis is not silently converted");
        check(!Reports.validateFinancial(normalized).isEmpty(),"incomplete sample still fails");
        if(recovered!=null){
            String removed=recovered.replaceFirst("(?m)^\\| 核心利润率 \\|[^\\n]*\\n","");
            check(Reports.validateFinancial(removed).stream().anyMatch(e->e.contains("缺少：核心利润率")),"genuinely missing metric still rejected with specific expected name");
            String duplicate=recovered.replaceFirst("(?m)^(\\| 核心利润率 \\|[^\\n]*)$","$1\n$1");
            check(Reports.validateFinancial(duplicate).stream().anyMatch(e->e.contains("重复：核心利润率")),"duplicate metric still rejected");
        }
        System.out.println("PASS "+checks+" financial alias and value-preservation assertions; recovered report copies: "+out);
    }
}
