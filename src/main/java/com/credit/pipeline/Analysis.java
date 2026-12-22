package com.credit.pipeline;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import com.credit.data.DataProvider;
import com.credit.agent.Agents;
import com.credit.report.Reports;
import com.credit.report.RedlineReview;
import static com.credit.support.Support.map;
import static com.credit.support.Support.str;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 调查分析与编排入口。按 NODES 依赖并行或串行执行全部技能 Agent，生成报告和合并 HTML */
public final class Analysis {

    /**
     * 执行完整调查流程：
     * 1. 验证报告期是否存在
     * 2. 按依赖顺序执行全部技能 Agent
     * 3. 校验财报模板
     * 4. 保存各技能 Markdown 报告及合并 HTML
     * 5. 输出 summary.json 和审计记录路径
     */
    public static Map<String, Path> run(Support.Request req, AuditTrail audit, Map<String, String> upstream)
            throws Exception {
        return run(req, audit, upstream, null);
    }

    public static Map<String, Path> run(Support.Request req, AuditTrail audit, Map<String,String> upstream,
                                        SingleAgentRun single) throws Exception {
        req.requireAgentScope();
        var startedAt = Support.now();                               // 记录开始时间
        try {
            audit.emit("system", "request", "running",
                    "核对企业和报告期");                               // 审计记录：开始核对企业信息

            audit.runtime = new ModelRuntime(upstream);
            var provider = DataProvider.configured(upstream);
            audit.emit("system", "request", "succeeded", "企业调查参数已接收，业务数据由各技能按需读取");

            var pipeline = new AgentTeamPipeline(provider);
            var results = single == null ? pipeline.run(req, audit, upstream)
                    : pipeline.runSingle(single, req, audit, upstream);

            String financialKey=profileKey(true);
            String relatedKey=profileKey(false);
            var financial = results.get(financialKey);
            Object inputData;
            if (financial == null) {
                // 未重跑财务时保留原报告口径，不重新取数或用新模板校验旧稿。
                inputData = single==null?map():single.inputData();
            } else {
                var records = financial.toolbox().rows;
                inputData = map("source_systems", records.stream()
                        .map(r -> str(Support.obj(r).get("source_system"))).distinct().sorted().toList(),
                        "record_count", records.size(), "periods", DataProvider.periods(records));
                if (financial.limited() && financial.report().contains(com.credit.report.ReportLimitations.SUMMARY)) {
                    if (!financial.report().startsWith("# ") || financial.toolbox().skillStepEvents.isEmpty())
                        throw new IllegalArgumentException("财务受限稿缺少步骤记录");
                    audit.emit("system", "validation", "limited", "财务报告为受限稿，须人工复核");
                }
            }

            audit.emit("system", "output", "running",
                    "保存报告并生成合并页面");                         // 审计记录：开始输出

            var ts = LocalDateTime.now(ZoneOffset.ofHours(8))        // 时间戳 yyyyMMdd_HHmmss
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            var subdir = req.companyId() + "_" + req.period() + "_" + ts;  // 输出子目录名

            var paths = new LinkedHashMap<String, Path>();           // key→文件路径映射
            var bodies = new LinkedHashMap<String, String>();        // key→Markdown 正文
            var agentsMeta = map();
            var limited = new java.util.ArrayList<String>();                                  // 各 Agent 元信息

            for (var n : Support.NODES) {                            // 遍历当前启用的技能节点
                var result = results.get(n.key());
                boolean reused = result == null;
                String body = reused ? single.reports().get(n.key()) : result.report();
                boolean restricted = reused ? single.limited().contains(n.key()) : result.limited();
                if (restricted) limited.add(n.key());
                var reportPath = audit.root.resolve("reports")       // 构造 Markdown 输出路径
                        .resolve(subdir + "/" + n.key() + ".md");
                Support.write(reportPath, body);          // 写入文件

                paths.put(n.key(), reportPath);                      // 记录路径
                bodies.put(n.key(), body);                // 记录正文

                agentsMeta.put(n.key(), map(                         // 记录 Agent 元信息
                        "skill", n.skill(),
                        "required_upstream", n.upstream(),
                        "report_path", audit.root.relativize(reportPath).toString(),
                        "status", restricted ? "limited" : "succeeded",
                        "reused", reused, "source_job", reused ? single.sourceId() : "",
                        "tool_call_count", reused ? 0 : result.toolbox().audit.size(),
                        "review_steps", reused ? Support.arr(Support.obj(Support.parse(single.handoffs().getOrDefault(n.key(),"{}"))).get("review_steps")) : result.toolbox().failedSteps(),
                        "report_attempts", reused ? 0 : result.toolbox().validations.size()
                ));
            }

            var redlinePath = audit.root.resolve("redline-review.json");
            var snapshot=financial!=null
                    ? com.credit.report.RiskLibrary.snapshot(financial.toolbox().facts(),req.period())
                    : single==null || financialKey.isEmpty()?map():Support.obj(Support.obj(Support.parse(single.handoffs().get(financialKey))).get("risk_snapshot"));
            String sourceKey=Support.NODES.stream().filter(n->n.strategy().riskReview()).findFirst().orElseThrow().key();
            var sourceSteps=results.containsKey(sourceKey)?results.get(sourceKey).toolbox().skillStepEvents
                    :Support.arr(Support.obj(Support.parse(single.handoffs().get(sourceKey))).get("steps"));
            var review=results.containsKey(sourceKey) && !results.get(sourceKey).toolbox().redlineReview.isEmpty()
                    ? results.get(sourceKey).toolbox().redlineReview : RedlineReview.build(bodies,req.mode(),snapshot,req.period(),limited.contains(sourceKey),sourceSteps);
            // 单项重跑保留其他智能体正文。财务快照变化时只重排新任务副本的系统红线区。
            if (single!=null && !results.containsKey(sourceKey) && Boolean.TRUE.equals(single.review().get("report_bound"))) {
                if (financial==null && com.credit.report.RiskLibrary.HASH.equals(single.review().get("policy_hash"))) {
                    review=single.review();
                } else {
                    String updated=RedlineReview.render(bodies.get(sourceKey),review);
                    bodies.put(sourceKey,updated);
                    Support.write(paths.get(sourceKey),updated);
                    Support.write(audit.root.resolve("reports/live/"+sourceKey+".md"),updated);
                    var handoff=new LinkedHashMap<>(Support.obj(Support.parse(single.handoffs().get(sourceKey))));
                    handoff.put("report_sha256",Support.sha(updated));
                    Support.write(audit.root.resolve("handoffs/"+sourceKey+".json"),Support.json(handoff));
                    review.put("report_bound",true);
                }
            }
            if (!provider.real() && !str(review.get("notice")).contains("模拟数据"))
                review.put("notice",review.get("notice")+"当前业务数据含模拟数据。");
            var htmlPath = audit.root.resolve("reports")             // 合并 HTML 路径
                    .resolve(subdir + ".html");
            Support.write(htmlPath, Reports.render(bodies, req));    // 渲染所有技能报告到单页 HTML

            paths.put("html", htmlPath);
            Support.write(redlinePath,Support.json(review));
            paths.put("redline_review", redlinePath);

            // 受限步骤不再阻断交付：全部技能完成即按成功交付，受限信息保留在 summary.limited_agents、
            // requires_manual_review、各智能体报告的步骤标记与报告末尾调查限制说明中。
            audit.outcome = "succeeded";
            var summary = map(                                       // 构建 summary.json
                    "run_id", audit.id,
                    "skill_name", "full-investigation-workflow",
                    "skill_version", "2.0.0",
                    "mode", req.mode(),
                    "model", results.values().iterator().next().toolbox().model,
                    "company_id", req.companyId(),
                    "company_name", req.name(),
                    "report_period", req.period(),
                    "analysis_scenario", req.scenario(),
                    "operator", req.operator(),
                    "started_at", startedAt,
                    "finished_at", Support.now(),
                    "input_data", inputData,
                    "single_agent", single == null ? "" : single.target(),
                    "parent_id", single == null ? "" : single.sourceId(),
                    "status", audit.outcome,
                    "model_usage",audit.runtime.snapshot(),
                    "model_capacity",audit.runtime.capacity(),
                    "limited_agents", limited,
                    "requires_manual_review", !limited.isEmpty(),
                    "audit", "audit.jsonl",
                    "diagnostics", "diagnostics/",
                    "redline_review_path", "redline-review.json",
                    "financial_report_path", relativePath(paths,audit,financialKey),
                    "related_party_report_path", relativePath(paths,audit,relatedKey),
                    "html_report_path", audit.root.relativize(htmlPath).toString(),
                    "agents", agentsMeta,
                    "data_provider_mode", provider.real() ? "real" : "mock",
                    "warnings", provider.real() ? List.of("数据来源、可用性和核验范围以各接口及报告实际记录为准。") : List.of(
                            "本 Demo 数据为 Mock 虚构数据。")
            );

            var summaryPath = audit.root.resolve("summary.json");
            Support.write(summaryPath, Support.json(summary));       // 写入 summary.json

            paths.put("summary", summaryPath);
            paths.put("audit", audit.root.resolve("audit.jsonl"));  // 审计日志路径

            audit.emit("system", "output", "succeeded",
                    "全部技能报告、合并页面和审计记录已保存");         // 审计记录：输出完成

            return paths;                                            // 返回所有生成的文件路径
        } catch (Exception e) {                                      // 出现异常：写入失败 summary.json
            if (!audit.partial.isEmpty() && !Thread.currentThread().isInterrupted())
                return partial(audit,startedAt);
            var summary = map(
                    "run_id", audit.id,
                    "model_usage",audit.runtime.snapshot(),
                    "status", "failed",
                    "mode", req.mode(),
                    "company_id", req.companyId(),
                    "report_period", req.period(),
                    "error", Support.redact(Support.str(e.getMessage())),
                    "diagnostics", "diagnostics/",
                    "redline_review_path", "redline-review.json",
                    "audit", "audit.jsonl"
            );
            Support.write(audit.root.resolve("summary.json"), Support.json(summary));
            throw e;
        }
    }

    public static Map<String,Path> partial(AuditTrail audit,String started) {
        var paths = new LinkedHashMap<String,Path>();
        var missing = new java.util.ArrayList<String>();
        var agents = map();
        for (var node : Support.NODES) {
            var result = audit.partial.get(node.key());
            if (result==null) { missing.add(node.key()); continue; }
            var path = audit.root.resolve("diagnostics").resolve(node.key()).resolve("partial.md");
            if (!java.nio.file.Files.isRegularFile(path)) Support.write(path,result.report());
            paths.put(node.key(),path);
            agents.put(node.key(),map("status",result.limited()?"limited":"succeeded",
                    "report_path",audit.root.relativize(path).toString()));
        }
        audit.outcome = "partial";
        var summary = audit.root.resolve("summary.json");
        Support.write(summary,Support.json(map("run_id",audit.id,"status","partial","requires_manual_review",true,
                "started_at",started,"finished_at",Support.now(),"agents",agents,"missing_agents",missing,
                "model_usage",audit.runtime.snapshot(),"audit","audit.jsonl")));
        paths.put("summary",summary);
        paths.put("audit",audit.root.resolve("audit.jsonl"));
        audit.emit("system","output","limited","保留已完成分支，仅供复核，未生成正式合并报告","missing_agents",missing);
        return paths;
    }

    private static String profileKey(boolean financial) {
        return Support.NODES.stream().filter(n->financial?n.strategy().financial():n.strategy().related())
                .map(Support.Node::key).findFirst().orElse("");
    }

    private static String relativePath(Map<String,Path> paths,AuditTrail audit,String key) {
        return paths.containsKey(key)?audit.root.relativize(paths.get(key)).toString():"";
    }

    /** 技能编排管道。当前通过 AgentTeamPipeline 按 NODES 依赖执行，可替换为自定义顺序执行 */
    public static Map<String, Agents.Result> pipeline(Support.Request req, AuditTrail audit,
            Map<String, String> upstream) throws Exception {
        return new AgentTeamPipeline(DataProvider.configured(upstream)).run(req, audit, upstream);
    }
}
