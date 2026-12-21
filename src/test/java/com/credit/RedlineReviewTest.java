package com.credit;
import com.credit.support.Support;
import com.credit.report.RedlineReview;
import static com.credit.support.Support.*;
import java.util.*;

public class RedlineReviewTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static Map<String,Object> item(Map<String,Object>review,String code){return arr(review.get("items")).stream().map(Support::obj).filter(v->v.get("code").equals(code)).findFirst().orElseThrow();}
    public static void main(String[]args){
        String report="# 尽调报告\n\n| 编号 | 红线信号 | 核查结果 | 依据 |\n| --- | --- | --- | --- |\n| D1 | 逃废债 | 待核实 | 征信缺失 |\n| D2 | 限制产业 | 未触发 | 报告所列产业分类 |\n| D3 | 现金流与负债 | 已触发 | 报告明确列示现金流和负债趋势 |\n| D4 | 经营真实性 | 资料不足 | 合同未取得 |\n";
        var review=RedlineReview.build(Map.of("due_diligence",report),"agentscope");
        check(arr(review.get("items")).size()==7,"all seven rules are always displayed");
        check(item(review,"D1").get("status").equals("pending"),"missing credit data is pending");
        check(item(review,"D2").get("status").equals("clear"),"explicit not-triggered report result");
        check(item(review,"D3").get("status").equals("triggered"),"explicit triggered report result");
        check(item(review,"D4").get("status").equals("pending"),"missing evidence is not a triggered fact");
        check(item(review,"D7").get("status").equals("pending"),"absence never implies clear");
        check(obj(review.get("counts")).equals(map("triggered",1,"pending",5,"clear",1)),"counts equal displayed statuses");
        check(!arr(item(review,"D3").get("evidence")).isEmpty()&&review.get("display_only").equals(true),"source evidence and display-only semantics");
        var definitions=RedlineReview.build(Map.of("due_diligence","| 编号 | 红线信号 | 判断依据 |\n| --- | --- | --- |\n| D1 | 一旦触发须暂停授信 | 征信报告 |\n"),"agentscope");
        check(obj(definitions.get("counts")).get("pending").equals(7),"definitions are not findings");
        var offline=RedlineReview.build(Map.of("due_diligence",report),"offline");
        check(obj(offline.get("counts")).get("pending").equals(7),"offline never claims risk checks passed");
        var conflict=RedlineReview.build(Map.of("due_diligence",report+"\n红线D3未触发。\n"),"agentscope");
        check(item(conflict,"D3").get("status").equals("pending"),"contradictory findings stay pending");
        var missing=RedlineReview.build(Map.of("due_diligence","> 红线预警：触发D4，核心材料全部缺失，无法完成交叉验证。\n"),"agentscope");
        check(item(missing,"D4").get("status").equals("pending"),"prose missing-material warning is not confirmed risk");
        var longMissing=RedlineReview.build(Map.of("due_diligence","> 红线预警：触发D4——生产经营真实性验证核心材料（上下游合同、水电发票、完税凭证、银行流水）全部缺失，无法完成交叉验证。"),"agentscope");
        check(item(longMissing,"D4").get("status").equals("pending"),"long material gaps cannot be hidden outside an extraction window");
        check(RedlineReview.classify("未见异常").equals("pending"),"absence of observed anomaly cannot clear a rule");
        check(RedlineReview.classify("未确认触发").equals("pending"),"negated confirmation is not a trigger");
        check(RedlineReview.classify("未触发D1，D2触发").equals("pending"),"mixed statements are not incorrectly attributed");
        check(item(review,"D3").get("condition").toString().contains("且")&&item(review,"D7").get("condition").toString().contains("无补救措施"),"compound rule conditions retained");
        System.out.println("PASS "+checks+" redline read-only extraction assertions");
    }
}
