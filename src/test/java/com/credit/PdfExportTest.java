package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.report.PdfReports;

import static com.credit.support.Support.*;
import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;

public class PdfExportTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    public static void main(String[]args)throws Exception {
        Path output=Files.createTempDirectory("credit-pdf-check-");
        var request=new Request("DEMO001","中文导出验证企业","2025","贷前尽调","pdf-test","agentscope",map());
        StringBuilder text=new StringBuilder("# 财务报表深度分析\n\n**企业名称**：中文导出验证企业\n\n> ⚠️ 模拟数据，资料不足，待核实。\n\n## 盈利能力\n\n毛利率30.0%，净利润1,234,567.89元，变化-3.50%，ROE不是扣非ROE。\n\n1. 银行流水未提供\n   - 征信报告缺失\n\n| 指标 | 2023 | 2024 | 2025 | 口径说明 |\n| --- | --- | --- | --- | --- |\n");
        for(int i=0;i<110;i++)text.append("| 指标").append(i).append(" | 123.45 | 234.56 | 345.67 | 模拟数据，保持原数值及财务口径。 |\n");
        text.append("\n## 最后一节\n\n尾部完整性标记：报告末尾内容必须保留。\n");
        byte[] bytes=PdfReports.render(request,Map.of("financial",text.toString()));
        Files.write(output.resolve("financial.pdf"),bytes);
        try(var pdf=Loader.loadPDF(bytes)) {
            String extracted=new PDFTextStripper().getText(pdf);
            check(new String(bytes,0,5,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"),"actual binary PDF");
            check(pdf.getNumberOfPages()>2,"long table paginates");
            check(extracted.contains("中文导出验证企业")&&extracted.contains("最后一节")&&extracted.contains("报告末尾内容必须保留"),"Chinese headings and final content extract correctly");
            check(extracted.contains("1,234,567.89")&&extracted.contains("-3.50%")&&extracted.contains("不是扣非ROE"),"numbers, signs, and qualifiers unchanged");
            for(int i=0;i<110;i++)check(extracted.contains("指标"+i+" ")||extracted.contains("指标"+i+"\n"),"all table rows retained: "+i);
            boolean embedded=false;for(var page:pdf.getPages())for(var name:page.getResources().getFontNames())embedded|=page.getResources().getFont(name).isEmbedded();
            check(embedded,"Chinese font embedded for offline readers");
        }
        var root=Files.createTempDirectory("credit-pdf-http-");var app=new Main(root,Map.of());
        var job=new Job(request,root);var artifacts=new LinkedHashMap<String,Path>();
        for(var n:NODES){Path file=job.trail.root.resolve(n.key()+".md");write(file,"# "+n.label()+"\n\n本节唯一标记："+n.key()+"。\n\n模拟数据，风险待核实。\n");artifacts.put(n.key(),file);}
        job.artifacts=artifacts;job.status="succeeded";app.jobs.put(job.id,job);
        var before=InvestigationQaTest.fingerprints(job.trail.root);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",app::handle);server.start();
        try {
            var client=HttpClient.newHttpClient();String base="http://127.0.0.1:"+server.getAddress().getPort()+"/api/jobs/"+job.id;
            var response=client.send(HttpRequest.newBuilder(URI.create(base+"/pdf/all")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
            check(response.statusCode()==200&&response.headers().firstValue("Content-Type").orElse("").equals("application/pdf"),"merged PDF HTTP response type");
            check(response.headers().firstValue("Content-Disposition").orElse("").contains("filename*=UTF-8''"),"download response supports Chinese filename");
            Files.write(output.resolve("combined.pdf"),response.body());
            try(var pdf=Loader.loadPDF(response.body())){String all=new PDFTextStripper().getText(pdf);for(var n:NODES)check(all.contains("本节唯一标记："+n.key()),"merged PDF includes "+n.key());check(pdf.getNumberOfPages()==NODES.size(),"each enabled section starts on a separate page");}
            var single=client.send(HttpRequest.newBuilder(URI.create(base+"/pdf/industry")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
            try(var pdf=Loader.loadPDF(single.body())){String report=new PDFTextStripper().getText(pdf);check(report.contains("本节唯一标记：industry")&&!report.contains("本节唯一标记：financial"),"single skill export isolated");}
            var missing=client.send(HttpRequest.newBuilder(URI.create(base+"/pdf/not_a_skill")).GET().build(),HttpResponse.BodyHandlers.ofString());check(missing.statusCode()==404,"unknown PDF key rejected");
            job.status="running";
            var pending=client.send(HttpRequest.newBuilder(URI.create(base+"/pdf/financial")).GET().build(),HttpResponse.BodyHandlers.ofString());check(pending.statusCode()==409,"unfinished report not exported");
            check(before.equals(InvestigationQaTest.fingerprints(job.trail.root)),"PDF export modifies no report or audit files");
        }finally{server.stop(0);app.runner.shutdownNow();}
        System.out.println("PASS "+checks+" Java PDF assertions; PDF fixtures: "+output);
    }
}
