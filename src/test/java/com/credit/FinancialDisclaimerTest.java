package com.credit;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.data.Indicators;
import com.credit.agent.SkillExecution;
import com.credit.agent.Skills;
import com.credit.report.Reports;

import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** 正常来源限制不能误判为技术泄露；用用户失败报告只读回放并保留全部数值与风险。 */
public final class FinancialDisclaimerTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static boolean technical(String report){return Reports.validateFinancial(report).stream().anyMatch(e->e.contains("技术细节"));}
    public static void main(String[] args)throws Exception {
        var r=new Request("DEMO001","免责声明验证企业","2025","贷前尽调","tester","agentscope",map());
        var rows=arr(DataProvider.get("financial",r).get("records"));
        String base=ReportFixtures.financial(r,Indicators.calculate(rows));
        check(Reports.validateFinancial(base).isEmpty(),"valid full template remains accepted");
        for(String disclosure:List.of(
                "全部为模拟数据，未查询实时权威数据库。2025年数据未审计。",
                "数据来源为公开财务数据库，报告期为2025年，财务报表未经审计。",
                "该商业数据库的资料仅供参考，仍需补充授权材料核实。")) {
            String report=base+"\n\n"+disclosure;
            check(Reports.validateFinancial(report).isEmpty(),"legitimate provenance statement accepted: "+disclosure);
            check(report.contains(disclosure),"validator does not delete provenance or audit qualification");
        }
        for(String forbidden:List.of("ANNEX07","SY02","ZCFZ01","MySQL","financial_statement_values",
                "query_financial_data","calculate_financial_indicators","get_data_quality_summary",
                "数据库表名为财务原始表","数据库连接配置","数据库查询语句","数据库字段",
                "source_record_id","company_id","SQL","JSON","API","available","unavailable","计算公式")) {
            String report=base+"\n\n"+forbidden;
            check(technical(report),"actual technical detail still blocked: "+forbidden);
            check(Reports.validateFinancial(report).stream().anyMatch(e->e.contains("命中：“")),"validation feedback identifies offending content");
        }
        check(!Reports.validateFinancial(base+"\n净利润=营业收入-成本").isEmpty(),"formula equality remains forbidden");
        check(!Reports.validateFinancial(base.replace("### 2.1 核心盈利指标","### 2.1 任意改名")).isEmpty(),"chapter contract not relaxed");
        String skill=Skills.text(node("financial"));
        check(!skill.contains("shared/disclaimer-template.md"),"dead shared disclaimer reference removed");
        check(skill.contains("免责声明由系统"),"Skill points at actual report template");
        var box=new com.credit.agent.Toolbox(node("financial"),r,DataProvider.configured(Map.of()));
        String generated=new com.credit.report.ReportSources(box).render(base);
        check(generated.contains("不构成投资建议或授信审批决定") && generated.contains("审计状态以报告披露为准"),"generated audit limitations");
        check(Reports.validateFinancial(generated).isEmpty(),"generated disclosure respects financial layout");
        check(SkillExecution.writerSystem("financial").contains("未查询实时权威数据库"),"writer receives explicit legitimate disclosure instruction");
        Path dir=Path.of("runs/ae4183262cc94d45996142a087d5ed31/diagnostics/financial");
        if(Files.isDirectory(dir)) {
            var before=InvestigationQaTest.fingerprints(dir);
            for(int round:List.of(2,3)) {
                Path path=dir.resolve("attempt_"+round+".normalized.md");if(!Files.isRegularFile(path))continue;
                String report=Files.readString(path);
                check(Reports.validateFinancial(report).isEmpty(),"actual round "+round+" passes unchanged: "+Reports.validateFinancial(report));
                check(report.contains("未查询实时权威数据库")&&report.contains("2025年数据未审计"),"actual disclaimer and audit qualifier retained");
                check(technical(report+"\n数据库表名为financial_statement_values"),"same real report still rejects injected engineering detail");
            }
            check(before.equals(InvestigationQaTest.fingerprints(dir)),"historical raw/normalized reports and failed audit artifacts never rewritten");
        } else System.out.println("SKIP screenshot-run replay: historical run not shipped; standalone regression checks completed");
        System.out.println("PASS "+checks+" financial disclaimer and technical-detail regression assertions");
    }
}
