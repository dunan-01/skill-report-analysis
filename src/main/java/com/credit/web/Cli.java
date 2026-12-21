package com.credit.web;

import com.credit.agent.AgentScopeAgent;
import com.credit.guard.Validators;
import com.credit.pipeline.Analysis;
import com.credit.pipeline.NativeAb;
import com.credit.report.Reports;
import com.credit.support.AuditTrail;
import com.credit.support.Support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 命令行入口：参数解析与一次性命令（--validate / --render / --cli）。
 *  返回 null 表示命令已处理并退出；否则返回 HTTP 服务参数。 */
public final class Cli {
    /** 解析参数并执行一次性命令；需要启动 HTTP 服务时返回参数表。 */
    public static Map<String, String> parse(String[] args) throws Exception {
        var params = new HashMap<String, String>();
        var cli = false;
        var abNative = false;
        for (var i = 0; i < args.length; i++) {
            if ("--cli".equals(args[i])) {
                cli = true;
            } else if ("--ab-native".equals(args[i])) {
                abNative = true;
            } else if (args[i].startsWith("--mode=")) {
                params.put("mode", args[i].substring("--mode=".length()));
            } else if (args[i].startsWith("--")) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("参数格式：--名称 值");
                params.put(args[i].substring(2), args[++i]);
            }
        }
        if (!"agentscope".equals(params.getOrDefault("mode", "agentscope")))
            throw new IllegalArgumentException("调查仅支持 agentscope 模式，可省略 --mode。");
        // 开发模式：直接读取源码资源目录，改 CSS/JS/HTML 后刷新即可生效，无需重新打包。
        if (params.containsKey("resources-dir")) {
            Support.resourcesDir(Path.of(params.get("resources-dir")));
        }
        if (params.containsKey("validate")) {
            validate(params);
            return null;
        }
        if (params.containsKey("render")) {
            render(params);
            return null;
        }
        if (abNative) {
            abNative(params);
            return null;
        }
        if (cli) {
            investigate(params);
            return null;
        }
        return params;
    }

    private static void validate(Map<String, String> params) throws Exception {
        var type = params.get("validate");
        var input = Objects.requireNonNull(params.get("input"), "校验需要 --input 文件路径");
        var content = Files.readString(Path.of(input));
        var data = Set.of("financial", "industry", "equity", "due_diligence").contains(type)
                ? content : Support.parse(content);
        var result = Validators.validate(type, data);
        System.out.println(Support.json(result));
        if (!Boolean.TRUE.equals(result.get("passed"))) System.exit(1);
    }

    private static void render(Map<String, String> params) throws Exception {
        var mdPath = Path.of(params.get("render")).toAbsolutePath().normalize();
        var baseName = mdPath.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        var htmlPath = Path.of(params.getOrDefault("output", mdPath.resolveSibling(baseName + ".html").toString()))
                .toAbsolutePath().normalize();
        if (mdPath.equals(htmlPath)) throw new IllegalArgumentException("HTML输出路径不能与Markdown源文件相同");
        Support.write(htmlPath, Reports.renderSingle(Files.readString(mdPath)));
        System.out.println("HTML report: " + htmlPath);
    }

    private static Support.Request request(Map<String, String> params) {
        return Support.Request.validate(Support.map(
                "company_id", params.getOrDefault("company-id", ""),
                "company_name", params.getOrDefault("company-name", ""),
                "report_period", params.getOrDefault("report-period", ""),
                "scenario", params.getOrDefault("scenario", "贷前尽调"),
                "operator", params.getOrDefault("operator", "DEMO_OPERATOR"),
                "user_materials", params.getOrDefault("user-materials", "")));
    }

    private static void investigate(Map<String, String> params) throws Exception {
        var runsDir = Path.of(params.getOrDefault("runs-dir", "runs")).toAbsolutePath();
        var env = AgentScopeAgent.environment(Path.of(params.getOrDefault("env-file", ".env")));
        var req = request(params);
        var trail = new AuditTrail(runsDir.resolve(UUID.randomUUID().toString().replace("-", "")), req);
        try {
            var artifacts = Analysis.run(req, trail, env);
            trail.emit("system", "job", trail.outcome,
                    "succeeded".equals(trail.outcome) ? "调查完成" : "调查结果须人工复核");
            artifacts.forEach((k, v) -> System.out.println(k + ": " + v));
        } catch (Exception e) {
            trail.emit("system", "job", "failed", "调查失败，请查看当前任务诊断记录");
            throw e;
        }
    }

    private static void abNative(Map<String, String> params) throws Exception {
        var runsDir = Path.of(params.getOrDefault("runs-dir", "runs")).toAbsolutePath();
        var env = AgentScopeAgent.environment(Path.of(params.getOrDefault("env-file", ".env")));
        var req = request(params);
        var result = NativeAb.compare(req, env, runsDir.resolve("ab-native"));
        System.out.println(Support.json(result));
    }

    private Cli() {}
}
