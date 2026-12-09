package com.credit;

import static com.credit.Support.map;
import static com.credit.Support.str;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 调查分析与编排入口。按 NODES 依赖并行或串行执行全部技能 Agent，生成报告和合并 HTML */
final class Analysis {

    /**
     * 执行完整调查流程：
     * 1. 验证报告期是否存在
     * 2. 按依赖顺序执行全部技能 Agent
     * 3. 校验财报模板
     * 4. 保存各技能 Markdown 报告及合并 HTML
     * 5. 输出 summary.json 和审计记录路径
     */
    static Map<String, Path> run(Support.Request req, AuditTrail audit, Map<String, String> upstream)
            throws Exception {
        var startedAt = Support.now();                               // 记录开始时间
        try {
            audit.emit("system", "request", "running",
                    "核对企业和报告期");                               // 审计记录：开始核对企业信息

            var provider = DataProvider.configured(upstream);
            if (provider.real() && "offline".equals(req.mode()))
                throw new IllegalArgumentException("真实数据模式不支持模拟离线预览，请使用 agentscope 模式");
            var raw = provider.load("financial", req);           // 读取本任务财务数据快照
            var records = Support.arr(raw.get("records"));          // 取财务记录列表
            var periods = DataProvider.periods(records);            // 提取所有可用报告期

            if (!periods.contains(req.period())) {                  // 校验请求的报告期是否存在
                throw new IllegalArgumentException(
                        "报告期" + req.period() + "不存在，可用报告期：" + String.valueOf(periods));
            }

            audit.emit("system", "request", "succeeded",
                    "企业和报告期核对完成");                           // 审计记录：校验通过

            var results = new AgentTeamPipeline(provider).run(req, audit, upstream);            // 执行全部技能 Agent

            var errors = Reports.validateFinancial(                  // 校验财务报告的模板合规性
                    ((Agents.Result) results.get("financial")).report());
            if (!errors.isEmpty()) {                                 // 校验失败抛异常
                throw new IllegalArgumentException(
                        "客户经理报告未通过模板校验：" + String.join("；", errors));
            }

            audit.emit("system", "output", "running",
                    "保存报告并生成合并页面");                         // 审计记录：开始输出

            var ts = LocalDateTime.now(ZoneOffset.ofHours(8))        // 时间戳 yyyyMMdd_HHmmss
                    .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            var subdir = req.companyId() + "_" + req.period() + "_" + ts;  // 输出子目录名

            var paths = new LinkedHashMap<String, Path>();           // key→文件路径映射
            var bodies = new LinkedHashMap<String, String>();        // key→Markdown 正文
            var agentsMeta = map();                                  // 各 Agent 元信息

            for (var n : Support.NODES) {                            // 遍历当前启用的技能节点
                var result = (Agents.Result) results.get(n.key());   // 取该技能执行结果
                var reportPath = audit.root.resolve("reports")       // 构造 Markdown 输出路径
                        .resolve(subdir + "/" + n.key() + ".md");
                Support.write(reportPath, result.report());          // 写入文件

                paths.put(n.key(), reportPath);                      // 记录路径
                bodies.put(n.key(), result.report());                // 记录正文

                agentsMeta.put(n.key(), map(                         // 记录 Agent 元信息
                        "skill", n.skill(),
                        "required_upstream", n.upstream(),
                        "report_path", audit.root.relativize(reportPath).toString(),
                        "status", "succeeded",
                        "tool_call_count", result.toolbox().audit.size(),
                        "report_attempts", result.toolbox().validations.size()
                ));
            }

            var htmlPath = audit.root.resolve("reports")             // 合并 HTML 路径
                    .resolve(subdir + ".html");
            Support.write(htmlPath, Reports.render(bodies, req));    // 渲染所有技能报告到单页 HTML

            paths.put("html", htmlPath);
            var redlinePath = audit.root.resolve("redline-review.json");
            Support.write(redlinePath, Support.json(redlineReview(bodies, req.mode(), provider.real())));
            paths.put("redline_review", redlinePath);

            var summary = map(                                       // 构建 summary.json
                    "run_id", audit.id,
                    "skill_name", "full-investigation-workflow",
                    "skill_version", "2.0.0",
                    "mode", req.mode(),
                    "model", ((Agents.Result) results.get("financial")).toolbox().model,
                    "company_id", req.companyId(),
                    "company_name", req.name(),
                    "report_period", req.period(),
                    "analysis_scenario", req.scenario(),
                    "operator", req.operator(),
                    "started_at", startedAt,
                    "finished_at", Support.now(),
                    "input_data", map(
                            "source_systems", records.stream()        // 数据源系统列表去重
                                    .map(r -> str(Support.obj(r).get("source_system")))
                                    .distinct()
                                    .sorted()
                                    .toList(),
                            "record_count", records.size(),
                            "periods", periods
                    ),
                    "status", "succeeded",
                    "audit", "audit.jsonl",
                    "diagnostics", "diagnostics/",
                    "redline_review_path", "redline-review.json",
                    "financial_report_path", audit.root.relativize(
                            (Path) paths.get("financial")).toString(),
                    "related_party_report_path", audit.root.relativize(
                            (Path) paths.get("related_party")).toString(),
                    "html_report_path", audit.root.relativize(htmlPath).toString(),
                    "agents", agentsMeta,
                    "data_provider_mode", provider.real() ? "real" : "mock",
                    "warnings", provider.real() ? List.of("数据来源、可用性和核验范围以各接口及报告实际记录为准。") : List.of(
                            "本 Demo 数据为 Mock 虚构数据。", "征信系统当前未接入。")
            );

            var summaryPath = audit.root.resolve("summary.json");
            Support.write(summaryPath, Support.json(summary));       // 写入 summary.json

            paths.put("summary", summaryPath);
            paths.put("audit", audit.root.resolve("audit.jsonl"));  // 审计日志路径

            audit.emit("system", "output", "succeeded",
                    "全部技能报告、合并页面和审计记录已保存");         // 审计记录：输出完成

            return paths;                                            // 返回所有生成的文件路径
        } catch (Exception e) {                                      // 出现异常：写入失败 summary.json
            var summary = map(
                    "run_id", audit.id,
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

    static Map<String, Object> redlineReview(Map<String, String> bodies, String mode, boolean real) {
        var result = RedlineReview.build(bodies, mode);
        if (real) result.put("notice", "仅汇总已有尽调报告中的 D1–D7 判断，不代表独立核验、人工复核或授信审批。数据来源及核验范围以报告为准。");
        return result;
    }

    /** 技能编排管道。当前通过 AgentTeamPipeline 按 NODES 依赖执行，可替换为自定义顺序执行 */
    static Map<String, Agents.Result> pipeline(Support.Request req, AuditTrail audit,
            Map<String, String> upstream) throws Exception {
        return new AgentTeamPipeline(DataProvider.configured(upstream)).run(req, audit, upstream);
    }
}
