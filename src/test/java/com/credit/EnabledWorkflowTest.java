package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.agent.Skills;
import com.credit.report.Reports;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** Disabling a skill updates the visible workflow without destroying historical evidence. */
public class EnabledWorkflowTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    public static void main(String[]args)throws Exception {
        var keys=NODES.stream().map(Node::key).toList();
        check(keys.equals(List.of("industry","risk_evidence","verification","due_diligence","equity","financial","related_party","risk_extraction","enterprise_warning")),"exact nine-skill registry");
        check(NODES.stream().mapToInt(n->Skills.checklist(n).size()).sum()==70,"sixty-four enabled business steps");
        check(NODES.stream().filter(n->n.upstream().isEmpty()).count()==5,"five independent roots");
        for(var node:NODES)check(keys.containsAll(node.upstream()),"every dependency exists: "+node.key());
        check(Skills.workflows().keySet().equals(new LinkedHashSet<>(keys)),"API and UI plans match registry");
        check(Main.enabledEvent(map("agent","system"))&&Main.enabledEvent(map("agent","industry")),"system and enabled skill events visible");
        check(!Main.enabledEvent(map("agent","retired_skill")),"disabled historical skill not reintroduced by SSE replay");
        var root=Files.createTempDirectory("credit-enabled-workflow-");var request=new Request("DEMO001","九技能验证企业","2025","贷前尽调","tester","agentscope",map());
        var job=new Job(request,root);var bodies=new LinkedHashMap<String,String>();var artifacts=new LinkedHashMap<String,Path>();
        for(var node:NODES){String body="# "+node.label()+"\n\n模拟报告正文："+node.key()+"。\n";bodies.put(node.key(),body);Path path=job.trail.root.resolve(node.key()+".md");write(path,body);artifacts.put(node.key(),path);}
        String clean=Reports.render(bodies,request);
        check(clean.split("<div data-dealer-editor>",-1).length==2 && clean.contains("车翼通项目借款人授信调查报告"),"only one editor in merged report");
        var editor=Reports.dealerEditor();
        int previous=-1;
        for(String chapter:List.of("企业基本信息","经营情况","与金融机构合作情况","担保人情况","项目级调研内容","授信额度测算","调查结论")){
            int pos=editor.indexOf("chapter('"+chapter+"')");
            check(pos>previous,"dealer chapter order: "+chapter);
            previous=pos;
        }
        check(editor.split("chapter\\('",-1).length==8 && !editor.contains("主要财务数据") && !editor.contains("公司治理情况"),"seven chapters after accepting Word revisions");
        for(String label:List.of("缴纳社保人数","盈利模式","非银负债金额","二网管控措施","经销商资金成本","发票分析","该业务经营主责任人"))
            check(editor.contains(label),"dealer field: "+label);
        check(!Reports.render(Map.of("industry","行业分析"),request).contains("data-dealer-editor"),"other reports are unchanged");
        String original=Reports.renderBody(bodies.get("due_diligence"),"section-3");
        String legacy=clean.replace(Reports.editableDueReport(original),original);
        check(!legacy.contains("data-dealer-editor") && Main.currentReportView(job,legacy).equals(clean),"upgrade only archived main report panel");
        String old=clean.replace("</nav>","<button role=\"tab\" data-panel=\"retired-section\">历史停用节点</button></nav>");
        Path html=job.trail.root.resolve("archive.html");write(html,old);artifacts.put("html",html);job.artifacts=artifacts;job.status="succeeded";
        var before=InvestigationQaTest.fingerprints(job.trail.root);String view=Main.currentReportView(job,Files.readString(html));
        check(Main.currentReportView(job,"<time datetime=\"2026-12-01T10:20:30+08:00\"></time>"+old).equals(view),"legacy timestamp has no effect on rebuilt report");
        check(!clean.contains("<header class=\"investigation-hero\"")&&!clean.contains("企业调查 · 综合分析报告"),"report header block removed, tabs only");
        check(clean.contains("data-embedded-report")&&clean.contains(":has(> div > template)")&&clean.contains("flex-wrap:nowrap"),"embedded report stage layout and single-row tabs styles injected");
        check(!view.contains("历史停用节点")&&!view.contains("<header class=\"investigation-hero\"")&&view.contains("class=\"skill-tabs\""),"historical report view uses active skills and starts at report tabs");
        check(java.util.regex.Pattern.compile("data-panel=\"").matcher(view).results().count()==9,"nine report tabs");
        check(Files.readString(html).equals(old)&&before.equals(InvestigationQaTest.fingerprints(job.trail.root)),"view projection never rewrites historical outputs");
        check(Main.currentReportView(job,clean).equals(clean),"current report remains byte-for-byte unchanged");
        System.out.println("PASS "+checks+" enabled-workflow and historical-view assertions");
    }
}
