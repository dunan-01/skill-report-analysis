package com.credit.guard;

import com.credit.report.Reports;
import com.credit.report.ReportSources;
import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** Rule severity describes the finding. Only its action controls the online writer. */
public final class ReportRules {
    private ReportRules() {}
    public record Finding(String id,String severity,String action,String message) {}
    public record Decision(List<Finding> findings) {
        public boolean has(String action){return findings.stream().anyMatch(f->action.equals(f.action()));}
        public List<String> revisions(){
            return findings.stream().filter(f->f.action().equals("revise")).map(Finding::message).distinct().toList();
        }
        public List<Map<String,Object>> details(){
            return findings.stream().map(f->map("id",f.id(),"severity",f.severity(),"action",f.action(),"message",f.message())).toList();
        }
    }
    private static final Map<String,Object> GROUPS=obj(parse(resource("rules/report-validation.json")));
    private static final Set<String> SPECIAL=Set.of("presentation","financial","provenance","metric_consistency","analysis_coverage");

    public static void check(List<Node> nodes){
        ReportSources.checkConfig();
        for (Node n:nodes) {
            var groups=n.strategy().validation();
            if (!groups.contains("base") || !groups.contains(n.strategy().financial()?"financial":n.strategy().related()?"related":"standard"))
                throw new IllegalArgumentException("缺少基础或专用报告校验组："+n.key());
            evaluate(groups,n.key(),"# 配置检查","",false);
        }
    }

    public static Decision evaluate(List<String> groups,String key,String text,String company,boolean mock){
        return evaluate(GROUPS,groups,key,text,company,mock);
    }

    static Decision evaluate(Map<String,Object> config,List<String> groups,String key,String text,String company,boolean mock){
        return evaluate(config,groups,key,text,company,mock,null);
    }

    public static Decision delivery(List<String> groups,String key,String text,String company,ReportSources sources){
        return evaluate(GROUPS,groups,key,text,company,sources.mode().equals("mock"),sources);
    }

    private static Decision evaluate(Map<String,Object> config,List<String> groups,String key,String text,String company,
                                     boolean mock,ReportSources sources){
        var findings=new ArrayList<Finding>();
        var ids=new HashSet<String>();
        for (String group:groups) {
            var rules=arr(config.get(group));
            if (rules.isEmpty()) throw new IllegalArgumentException("未知或空校验组："+group);
            for (Object item:rules) {
                var rule=obj(item);
                String id=group+"."+str(rule.get("id")),type=str(rule.get("type"));
                String severity=str(rule.get("severity")),action=str(rule.get("action")),message=str(rule.get("message"));
                String spec=str(rule.get("spec"));
                var values=spec.isEmpty()?arr(rule.get("values")):arr(obj(Validators.SPECS.get(key)).get(spec));
                if (!ids.add(id) || str(rule.get("id")).isBlank()
                        || !Set.of("info","warning","error","block").contains(severity)
                        || !Set.of("record","review","revise","block").contains(action)
                        || !Set.of("id","type","severity","action","message","values","spec","mock_only","when","scope","min").containsAll(rule.keySet())
                        || !(rule.getOrDefault("mock_only",false) instanceof Boolean)
                        || !(rule.getOrDefault("when","") instanceof String)
                        || !Set.of("body","disclaimer").contains(rule.getOrDefault("scope","body"))
                        || rule.containsKey("values") && rule.containsKey("spec")
                        || (Set.of("prefix","regex","forbidden_regex","min_count").contains(type) && values.size()!=1)
                        || (!SPECIAL.contains(type) && (values.isEmpty() || message.isBlank()))
                        || values.stream().anyMatch(x->!(x instanceof String s) || s.isBlank())
                        || (type.equals("min_count") && (!(rule.get("min") instanceof Integer n) || n<1)))
                    throw new IllegalArgumentException("报告校验规则无效："+id);
                var terms=values.stream().map(x->spec.isEmpty()?str(x):str(x).split("：",2)[0]).toList();
                String body=text;
                if ("disclaimer".equals(rule.get("scope"))) {
                    int i=text.indexOf("免责声明");
                    if(i<0)i=text.indexOf("重要声明");
                    if(i>=0)body=Validators.firstChars(text.substring(i),500);
                }
                var target=body;
                List<String> failures=switch(type){
                    case "analysis_coverage" -> sources==null?List.of():sources.contentIssues(text);
                    case "metric_consistency" -> sources==null?List.of():sources.metricIssues(text);
                    case "provenance" -> sources==null?List.of():sources.violations(text);
                    case "financial" -> Reports.financialLayoutErrors(text);
                    case "markdown_fields" -> terms.stream().filter(x->!has("\\*\\*"+Pattern.quote(x)+"\\*\\*[：:]\\s*\\S",target))
                            .map(x->message+x).toList();
                    case "forbidden_regex" -> Pattern.compile(terms.get(0)).matcher(target).find()?List.of(message):List.of();
                    case "presentation" -> Reports.presentationErrors(text,company);
                    case "any" -> terms.stream().anyMatch(x->target.toLowerCase(Locale.ROOT).contains(x.toLowerCase(Locale.ROOT)))?List.of():List.of(message);
                    case "all" -> terms.stream().filter(x->!target.contains(x)).map(x->message+x).toList();
                    case "prefix" -> target.startsWith(terms.get(0))?List.of():List.of(message);
                    case "forbidden" -> terms.stream().filter(target::contains).map(x->message+x).toList();
                    case "min_count" -> Validators.count(target,terms.get(0))>=(int)rule.get("min")?List.of():List.of(message);
                    case "regex" -> Pattern.compile(terms.get(0)).matcher(target).find()?List.of():List.of(message);
                    default -> throw new IllegalArgumentException("未知报告校验类型："+type);
                };
                if (Boolean.TRUE.equals(rule.get("mock_only"))&&!mock || !text.contains(str(rule.get("when")))) continue;
                for (String failure:failures) findings.add(new Finding(id,severity,action,failure));
            }
        }
        return new Decision(List.copyOf(findings));
    }
}
