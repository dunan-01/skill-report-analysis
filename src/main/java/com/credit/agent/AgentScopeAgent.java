package com.credit.agent;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import com.credit.data.DataProvider;
import static com.credit.support.Support.json;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.str;
import static com.credit.support.Support.redact;
import static com.credit.support.Support.sha;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.OkHttpTransport;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** AgentScope SDK 的 ReActAgent 封装。创建 Agent 实例、注册工具、发送消息、处理响应。 */
public final class AgentScopeAgent {

    /** AgentScope ReActAgent 委托对象，负责思考-行动-观察循环 */
    public final ReActAgent delegate;

    /** OpenAI 兼容的聊天模型客户端 */
    public final OpenAIChatModel model;

    /** AgentScope 运行时上下文（用户 ID、会话 ID） */
    public final RuntimeContext context;
    private final ModelRuntime runtime;
    private final String agentKey;
    private final AuditTrail trail;
    private final Toolbox box;
    private final Settings settings;

    /** 模型连接与重试配置：地址、模型名、密钥、流式、原生结构化输出、SDK 重试参数 */
    public record Settings(String baseUrl, String model, String apiKey, boolean stream, boolean nativeSteps,
                           int maxAttempts, long initialBackoffMs, long maxBackoffMs, double backoffMultiplier) {
        public Settings(String baseUrl, String model, String apiKey, boolean stream, boolean nativeSteps) {
            this(baseUrl, model, apiKey, stream, nativeSteps, 3, 2_000L, 30_000L, 2.0d);
        }
        public Settings(String baseUrl,String model,String apiKey,boolean stream) {
            this(baseUrl,model,apiKey,stream,false);
        }
        @Override
        public String toString() {
            return model + " stream=" + stream + " native=" + nativeSteps + " maxAttempts=" + maxAttempts;
        }
    }

    /** 从 .env 文件和环境变量读取配置 */
    public static Map<String, String> environment(Path dotenv) {
        var env = new HashMap<String, String>();            // 存放最终环境变量
        if (Files.exists(dotenv)) {                         // 如果 .env 文件存在才读取
            try {
                for (var line : Files.readAllLines(dotenv)) {    // 逐行读取 .env 文件
                    line = line.strip();                          // 去除首尾空格
                    if (line.isEmpty() || line.startsWith("#")) { // 跳过空行和注释
                        continue;
                    }
                    line = line.replaceFirst("^export\\s+", ""); // 去掉 export 前缀
                    int eq = line.indexOf('=');                   // 找到第一个 = 位置
                    if (eq < 1) {                                 // 如果没有 = 或 key 为空则跳过
                        continue;
                    }
                    var key = line.substring(0, eq).strip();      // key 部分
                    var val = line.substring(eq + 1).strip();     // value 部分
                    if (val.length() >= 2                          // 去掉引号包裹
                            && ((val.startsWith("\"") && val.endsWith("\""))
                            || (val.startsWith("'") && val.endsWith("'")))) {
                        val = val.substring(1, val.length() - 1);
                    } else {
                        val = val.replaceFirst("\\s+#.*$", "");  // 去掉行尾注释
                    }
                    env.put(key, val);                             // 存入 Map
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        env.putAll(System.getenv());                             // 系统环境变量覆盖 .env
        return env;
    }

    /** 校验并解析模型配置（LLM_BASE_URL / LLM_MODEL / LLM_API_KEY / LLM_STREAM） */
    public static Settings settings(Map<String, String> env) {
        var missing = List.of("LLM_BASE_URL", "LLM_MODEL", "LLM_API_KEY")  // 必填项
                .stream()
                .filter(k -> env.getOrDefault(k, "").isBlank())
                .toList();
        if (!missing.isEmpty()) {                                           // 缺项则报错
            throw new IllegalArgumentException("缺少必要环境变量：" + String.join("、", missing));
        }

        var baseUrl = env.get("LLM_BASE_URL").strip();                      // 模型 API 地址
        var model = env.get("LLM_MODEL").strip();                           // 模型名称
        var apiKey = env.get("LLM_API_KEY").strip();                        // API 密钥
        var streamStr = env.getOrDefault("LLM_STREAM", "false").strip()     // 是否流式输出
                .toLowerCase(Locale.ROOT);

        if (!Set.of("true", "false").contains(streamStr)) {                  // 校验流式开关
            throw new IllegalArgumentException("LLM_STREAM只能设置为true或false");
        }

        var uri = URI.create(baseUrl);                                      // 校验 URL 合法性
        if (!Set.of("http", "https").contains(str(uri.getScheme()))  // 只允许 http/https
                || uri.getHost() == null                             // 必须有 host
                || uri.getQuery() != null                            // 无查询参数
                || uri.getFragment() != null                         // 无片段
                || uri.getUserInfo() != null) {                      // 无用户信息
            throw new IllegalArgumentException("模型接口地址须为不含凭证、查询参数或片段的http/https地址");
        }

        baseUrl = baseUrl.replaceAll("/+$", "")                       // 去尾部斜杠
                .replaceFirst("/chat/completions$", "");              // 去 /chat/completions 后缀

        String nativeSteps=env.getOrDefault("LLM_NATIVE_STEPS","false").strip().toLowerCase(Locale.ROOT);
        if (!Set.of("true","false").contains(nativeSteps))
            throw new IllegalArgumentException("LLM_NATIVE_STEPS只能设置为true或false");
        int maxAttempts = integer(env, "LLM_MAX_ATTEMPTS", 3, 1, 10);
        long initialBackoffMs = integer(env, "LLM_RETRY_INITIAL_BACKOFF_SECONDS", 2, 0, 60) * 1000L;
        long maxBackoffMs = integer(env, "LLM_RETRY_MAX_BACKOFF_SECONDS", 30, 0, 300) * 1000L;
        double backoffMultiplier = decimal(env, "LLM_RETRY_BACKOFF_MULTIPLIER", 2.0d, 1.0d, 5.0d);
        return new Settings(baseUrl, model, apiKey, streamStr.equals("true"), Boolean.parseBoolean(nativeSteps),
                maxAttempts, initialBackoffMs, maxBackoffMs, backoffMultiplier);
    }

    private static int integer(Map<String,String> env, String key, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(env.getOrDefault(key, String.valueOf(fallback)).strip());
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key + " 须为 " + min + " 至 " + max + " 的整数");
    }

    private static double decimal(Map<String,String> env, String key, double fallback, double min, double max) {
        try {
            double value = Double.parseDouble(env.getOrDefault(key, String.valueOf(fallback)).strip());
            if (Double.isFinite(value) && value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key + " 须为 " + min + " 至 " + max + " 的数值");
    }

    /** 构造 AgentScopeAgent：注册工具、创建 HTTP 传输（连接上限 2 分钟，执行超时可配置）、构建 ReActAgent */
    public AgentScopeAgent(Settings settings, Toolbox toolbox, AuditTrail trail, String sysPrompt) {
        this(settings, toolbox, trail, sysPrompt, null, false);
    }

    private AgentScopeAgent(Settings settings, Toolbox toolbox, AuditTrail trail, String sysPrompt,
                            OpenAIChatModel sharedModel, boolean writer) {
        this.trail=trail;
        this.box=toolbox;
        this.settings=settings;
        runtime = trail.runtime;
        agentKey = toolbox.node.key();
        var toolkit = new Toolkit();                                         // 工具注册中心
        for (var schema : toolbox.schema()) {                                // 遍历当前技能的工具定义
            @SuppressWarnings("unchecked")
            var schemaMap = (Map<String, Object>) schema;
            var func = obj(schemaMap.get("function"));                       // 提取 function 描述
            toolkit.registerAgentTool(new AuditedTool(toolbox, trail, func));// 注册带审计的工具
        }

        var transportConfig = HttpTransportConfig.builder()                  // HTTP 传输超时配置
                .connectTimeout(Duration.ofSeconds(Math.min(120,runtime.timeoutSeconds)))                       // 连接超时 2 分钟
                .readTimeout(Duration.ofSeconds(runtime.timeoutSeconds))                         // 读取超时
                .responseTimeout(Duration.ofSeconds(runtime.timeoutSeconds))                     // 响应超时
                .build();
        var transport = new AuditingTransport(transportConfig, trail, runtime, agentKey, this::phase);

        model = sharedModel != null ? sharedModel : OpenAIChatModel.builder()                                    // 构建 OpenAI 兼容模型客户端
                .apiKey(settings.apiKey())                                   // API 密钥
                .baseUrl(settings.baseUrl())                                 // API 地址
                .endpointPath("/chat/completions")                           // 聊天补全端点
                .modelName(settings.model())                                 // 模型名称
                .httpTransport(transport)                                    // 自定义传输
                .stream(settings.stream())                                   // 是否流式
                .nativeStructuredOutput(settings.nativeSteps())
                .nativeStructuredOutputWithTools(settings.nativeSteps())
                .generateOptions(GenerateOptions.builder()                   // 生成选项
                        .executionConfig(ExecutionConfig.builder()
                                .timeout(Duration.ofSeconds(runtime.timeoutSeconds))             // 单次执行超时
                                .maxAttempts(settings.maxAttempts())                 // 可配置的 SDK 尝试次数
                                .initialBackoff(Duration.ofMillis(settings.initialBackoffMs()))
                                .maxBackoff(Duration.ofMillis(settings.maxBackoffMs()))
                                .backoffMultiplier(settings.backoffMultiplier())
                                .retryOn(RetryPolicy::retryable)
                                .build())
                        .build())
                .build();

        context = RuntimeContext.builder()                                   // 运行时上下文
                .userId(trail.id)                                            // 用户 ID = 审计 ID
                .sessionId(toolbox.node.key() + "_" + UUID.randomUUID())     // 会话 ID = 技能 key + UUID
                .build();

        delegate = ReActAgent.builder()                                      // 构建 ReActAgent
                .name(toolbox.node.skill().replace('-', '_') + (writer ? "_report_writer" : "_agent"))     // Agent 名称
                .sysPrompt(sysPrompt)                                        // 系统提示词
                .model(model)                                                // 绑定的模型
                .toolkit(toolkit)                                            // 可用工具
                .maxIters(50)                                                // 最大推理迭代次数
                .stateStore(new InMemoryAgentStateStore())                   // 内存状态存储
                .build();
    }

    /** 发送用户消息给 ReActAgent，等待返回文本响应。最多 50 次迭代，默认超时 30 分钟，最多尝试 10 次 */
    public AgentScopeAgent reportWriter(Settings settings, Toolbox toolbox, AuditTrail trail, String prompt) {
        return new AgentScopeAgent(settings, toolbox, trail, prompt, model, true);
    }

    public AgentScopeAgent stepAgent(Settings settings, Toolbox toolbox, AuditTrail trail, String prompt) {
        return new AgentScopeAgent(settings, toolbox, trail, prompt, model, false);
    }

    public record Response(String raw, Map<String, Object> structured, String parseMethod) {
        public Response(String raw, Map<String,Object> structured) { this(raw,structured,null); }
    }

    public String reply(String input) throws Exception {
        return invoke(input, null).raw();
    }

    public Response replyStep(String input) throws Exception {
        return invoke(input, SkillExecution.SCHEMA);
    }

    private String phase() {
        return box.activeStep == null ? "report" : box.activeStep;
    }

    Response invoke(String input, Map<String,Object> schema) throws Exception {
        if (Thread.currentThread().isInterrupted()) {                     // 检测中断信号
            throw new InterruptedException();
        }
        long waitStarted = System.nanoTime();
        runtime.slots.acquire();
        long waitMs = (System.nanoTime() - waitStarted) / 1_000_000;
        long started = System.nanoTime();
        String startedAt = Support.now();
        long httpBefore = runtime.httpCount(agentKey);
        io.agentscope.core.model.ChatUsage usage = null;
        boolean success = false;
        String failureType = "";
        String failureCategory = "";
        trail.emit(agentKey, "model:call", "running", "模型调用开始",
                "phase", phase(), "slot_wait_ms", waitMs, "model", settings.model(),
                "native_steps", settings.nativeSteps(), "max_attempts", settings.maxAttempts());
        try {
            var messages = List.<Msg>of(new UserMessage(input));          // 包装为 UserMessage
            var msg = (schema != null
                    ? delegate.call(messages, Support.JSON.valueToTree(schema), context)
                    : delegate.call(messages, context)).block();           // 调用 ReActAgent，阻塞等待
            if (msg == null) {                                            // 无返回消息
                failureType = "IOException"; failureCategory = "io";
                throw new IOException("AgentScope 未返回模型消息");
            }
            usage = msg.getChatUsage();
            var reason = msg.getGenerateReason();                         // 获取生成原因
            if (reason == GenerateReason.INTERRUPTED) {                   // 被中断
                failureType = "InterruptedException"; failureCategory = "cancelled";
                throw new InterruptedException();
            }
            if (reason == GenerateReason.MAX_ITERATIONS) {                // 达到最大迭代次数
                failureType = "IOException"; failureCategory = "max_iterations";
                throw new IOException("AgentScope 达到最大迭代次数: " + reason);
            }
            if (reason == GenerateReason.PERMISSION_ASKING                // 权限等待或工具挂起
                    || reason == GenerateReason.TOOL_SUSPENDED) {
                failureType = "IOException"; failureCategory = "state";
                throw new IOException("AgentScope 状态异常: " + reason);
            }
            success = true;
            return new Response(Objects.toString(msg.getTextContent(), ""), msg.hasStructuredData() ? msg.getStructuredData(false) : null);            // 提取文本内容
        } catch (RuntimeException e) {                                    // SDK 异常包装
            failureType = e.getClass().getSimpleName();
            failureCategory = RetryPolicy.category(e);
            var cause = findInterruptCause(e);                            // 检查是否是中断异常
            if (Thread.currentThread().isInterrupted() || cause) {        // 取消或中断则抛出 InterruptedException
                failureCategory = "cancelled";
                Thread.currentThread().interrupt();
                throw new InterruptedException("AgentScope 调用已取消");
            }
            String detail=modelFailureDetail(e);
            System.err.println(detail);
            var failure = Support.map("type",e.getClass().getName(),"diagnostic",detail,
                    "step",phase(),"time",Support.now());
            try {
                Support.write(trail.root.resolve("diagnostics").resolve(agentKey)
                        .resolve("model-failure-"+java.util.UUID.randomUUID()+".json"),Support.json(failure));
            } catch (RuntimeException ignored) { System.err.println("模型诊断写入失败"); }
            throw new IOException(                                         // 其他异常转为 IOException
                    "AgentScope 调用异常: "
                            + redact(Objects.toString(e.getMessage(), e.getClass().getSimpleName())),
                    e);
        } finally {
            long durationMs = (System.nanoTime() - started) / 1_000_000;
            long httpDelta = Math.max(0, runtime.httpCount(agentKey) - httpBefore);
            runtime.record(agentKey, durationMs, success, usage, waitMs, httpDelta);
            String status = success ? "succeeded" : failureCategory.equals("cancelled") ? "cancelled" : "failed";
            var record = Support.map(
                    "phase", phase(), "model", settings.model(), "native_steps", settings.nativeSteps(),
                    "max_attempts", settings.maxAttempts(), "slot_wait_ms", waitMs,
                    "duration_ms", durationMs, "http_requests", httpDelta,
                    "retries", Math.max(0, httpDelta - 1), "success", success,
                    "failure_type", failureType, "failure_category", failureCategory,
                    "started_at", startedAt, "finished_at", Support.now(),
                    "input_tokens", usage == null ? null : usage.getInputTokens(),
                    "output_tokens", usage == null ? null : usage.getOutputTokens());
            trail.diagnostic(agentKey, "model-calls.jsonl", record);
            trail.emit(agentKey, "model:call", status,
                    success ? "模型调用完成" : failureCategory.equals("cancelled") ? "模型调用已取消" : "模型调用失败",
                    "phase", record.get("phase"), "slot_wait_ms", waitMs, "duration", durationMs / 1000.0,
                    "duration_ms", durationMs, "http_requests", httpDelta, "retries", record.get("retries"),
                    "model", settings.model(), "native_steps", settings.nativeSteps(),
                    "max_attempts", settings.maxAttempts(), "failure_type", failureType,
                    "failure_category", failureCategory, "started_at", startedAt,
                    "finished_at", record.get("finished_at"), "input_tokens", record.get("input_tokens"),
                    "output_tokens", record.get("output_tokens"));
            runtime.slots.release();
        }
    }
 
    // SDK 异常可能包含请求、响应或凭证，仅提取诊断信息。
    public static String modelFailureDetail(Throwable root) {
        for (int i = 0; i < 32 && root.getCause() != null && root.getCause() != root; i++)
            root = root.getCause();
        String message = Objects.toString(root.getMessage(), "");
        var match = java.util.regex.Pattern.compile(
                "(?i)Model request timeout after PT[0-9HMS.]+|(?:HTTP(?:/\\d(?:[.]\\d)?)?|status(?: code)?)[: =]+[45]\\d{2}\\b"
                + "|connection refused|connection reset|read timed out|connect timed out|timeout|rate limit exceeded")
                .matcher(message);
        String detail = match.find() ? match.group() : root instanceof java.net.UnknownHostException
                ? "域名解析失败" : root instanceof javax.net.ssl.SSLException
                ? "TLS 连接失败" : "未识别的异常，原始消息已隐藏";
        return "模型调用异常类型：" + root.getClass().getName() + "\n模型调用异常原因：" + detail;
    }

    /** Program-guaranteed queries for generic agents; failures remain explicit input for analysis. */
    public static void prepareRequiredData(Toolbox box, AuditTrail trail) throws Exception {
        if (!Skills.onDemand(box.node.key())) return;
        String previousStep = box.activeStep;
        try {
            box.activeStep = "data";
            for (String tool : box.provider.requiredTools(box.node.key())) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("必要工具准备已取消");
                if (!box.requiredToolsAttempted.add(tool)) continue;
                if (box.preparedData.containsKey(tool)) continue;
                try {
                    var result = executeTool(box,trail,tool,Support.map(),"data","required_tool");
                    if (Set.of("error","not_found","failed","no_data").contains(str(result.get("status"))))
                        box.requiredToolFailures.put(tool,Support.map("status",str(result.get("status")),"reason","工具未取得可用结果"));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw interrupted;
                } catch (Exception failure) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException("必要工具准备已取消");
                    if (str(failure.getMessage()).startsWith("接口返回其他企业的数据")) throw failure;
                    box.requiredToolFailures.put(tool,Support.map("status","failed",
                            "reason",redact(Objects.toString(failure.getMessage(),"必要工具查询失败"))));
                }
            }
        } finally { box.activeStep = previousStep; }
    }

    /** Required data is obtained by real tool execution, before any model business step. */
    public static void prepareData(Toolbox box, AuditTrail trail) throws Exception {
        if (Skills.onDemand(box.node.key())) return;
        for (String tool : box.availableTools()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("前置数据准备已取消");
            Map<String, Object> args = box.node.strategy().financial()
                    ? Support.map("report_period", "") : Support.map("unused", "");
            var result = executeTool(box, trail, tool, args, "data", "preflight");
            if (Set.of("error", "not_found", "failed", "no_data").contains(str(result.get("status")))) {
                throw new IOException("前置数据准备失败：" + Skills.toolLabel(box.node.key(), tool));
            }
            box.preparedData.put(tool, result);
        }
        box.requirePreparedData();
    }

    /** Both SDK tool requests and preflight use the same audited business implementation. */
    public static Map<String, Object> executeTool(Toolbox box, AuditTrail trail, String name,
            Map<String, Object> args, String parent, String origin) throws Exception {
        String label = Skills.toolLabel(box.node.key(), name);
        long started = System.nanoTime();
        trail.emit(box.node.key(), "tool:" + name, "running", label,
                "parent_step", parent, "execution_origin", origin);
        var changes = new java.util.LinkedHashSet<String>();
        try {
            var result = box.call(name, args, changes);
            String status = str(result.getOrDefault("status", "returned"));
            boolean success = !Set.of("error", "not_found", "failed", "no_data").contains(status);
            if (success) box.successfulTools.add(name);
            else box.successfulTools.remove(name);
            boolean cached = !Support.arr(result.get("query_trace")).isEmpty() && Support.arr(result.get("query_trace")).stream()
                    .allMatch(v -> "cache".equals(obj(v).get("source")));
            trail.emit(box.node.key(), "tool:" + name, success ? "succeeded" : "failed",
                    (success ? (cached ? "完成（复用已有接口结果）" : "完成") : "返回异常，请核实数据") + " - " + label
                            + (changes.isEmpty() ? "" : "（参数已规范化）"),
                    "normalized_fields", List.copyOf(changes), "cache_hit", cached,
                    "failure_category",success ? "" : "business_status",
                    "duration", (System.nanoTime() - started) / 1e9, "tool_name", name,
                    "parent_step", parent, "execution_origin", origin,
                    "source_summary", DataProvider.summarize(result),
                    "query_trace", result.getOrDefault("query_trace", List.of()),
                    "tool_result_sha256", sha(json(result)), "business_status", status);
            return result;
        } catch (Exception failure) {
            boolean cancelled = failure instanceof InterruptedException || Thread.currentThread().isInterrupted();
            var invalid = failure instanceof QueryArguments.Invalid error ? error : null;
            boolean remote = failure instanceof com.credit.data.BusinessDataClient.InterfaceFailure;
            String category = cancelled ? "cancelled" : invalid != null ? "parameter_validation"
                    : remote ? "interface" : "processing";
            String reason = invalid != null || remote ? failure.getMessage()
                    : redact(Objects.toString(failure.getMessage(),"取数失败"));
            String action = switch (category) {
                case "cancelled" -> "已取消";
                case "parameter_validation" -> "参数校验未通过（"+reason+"）";
                case "interface" -> "接口调用失败（"+reason+"）";
                default -> "数据处理失败";
            };
            if (invalid == null && !box.preparedData.containsKey(name)) {
                box.successfulTools.remove(name);
                if (Skills.onDemand(box.node.key()) && box.availableTools().contains(name))
                    box.requiredToolFailures.put(name,Support.map("status","failed","reason","查询失败，未取得可用结果"));
            }
            trail.emit(box.node.key(), "tool:" + name, cancelled ? "cancelled" : "failed", label + " · " + action,
                    "duration", (System.nanoTime() - started) / 1e9, "parent_step", parent,
                    "execution_origin", origin, "failure_type", failure.getClass().getSimpleName(),
                    "tool_name",name, "failure_category",category, "normalized_fields",List.copyOf(changes),
                    "invalid_parameter",invalid == null ? Map.of() : Support.map("field",invalid.field,"shape",invalid.shape),
                    "errors", List.of(reason));
            throw failure;
        }
    }

    /** 递归查找异常链中是否包含 InterruptedException */
    private static boolean findInterruptCause(Throwable t) {
        while (t != null) {
            if (t instanceof InterruptedException) return true;
            t = t.getCause();
        }
        return false;
    }
 
    /** 带审计的工具封装。每次调用记录耗时、状态、结果摘要到审计日志 */
    final public class AuditedTool extends ToolBase {
        public final Toolbox box;              // 业务工具逻辑
        public final AuditTrail trail;         // 审计追踪

        public AuditedTool(Toolbox box, AuditTrail trail, Map<String, Object> schema) {
            super(ToolBase.builder()                                        // 调用 ToolBase 构造
                    .name(str(schema.get("name")))                          // 工具名称
                    .description(str(schema.get("description")))            // 工具描述
                    .inputSchema(obj(schema.get("parameters")))             // 输入参数 schema
                    .readOnly(true)                                         // 只读工具
                    .concurrencySafe(false));                                // 非线程安全
            this.box = box;
            this.trail = trail;
        }

        @Override
        public Mono<PermissionDecision> checkPermissions(                   // 权限检查：全部允许
                Map<String, Object> args, PermissionContextState state) {
            return Mono.just(PermissionDecision.allow("内部工具，允许自动执行。"));
        }

        @Override
        public Mono<ToolResultBlock> callAsync(ToolCallParam param) {       // 异步调用入口
            return Mono.fromCallable(() -> callImpl(param));                 // 转为同步调用
        }

        private ToolResultBlock callImpl(ToolCallParam param) throws Exception {
            var toolName = getName();
            Map<String,Object> result;
            try {
                result = executeTool(box, trail, toolName, param.getInput(),
                        box.activeStep == null ? "report" : box.activeStep, "agent_tool");
            } catch (QueryArguments.Invalid invalid) {
                // 让模型知道本次没有执行查询，校验提示不进入证据索引。
                String feedback = json(Support.map("status","parameter_validation","reason",invalid.getMessage(),
                        "hint","本次未取数。已有证据足够时请直接使用，否则按提示修正参数。"));
                return ToolResultBlock.builder().id(param.getToolUseBlock().getId()).name(toolName)
                        .output(List.of(TextBlock.builder().text(feedback).build())).state(ToolResultState.ERROR).build();
            }
            var view = ModelContext.business(box,result,false);
            box.evidence.annotate(box,toolName,view);
            box.evidence.shorten(view);
            var resultJson = json(view);
            return ToolResultBlock.builder()                                 // 构建 SDK 工具结果
                    .id(param.getToolUseBlock().getId())                     // 保持原始工具调用 ID
                    .name(toolName)
                    .output(List.of(TextBlock.builder()
                            .text(resultJson)                                // 结果以文本返回
                            .build()))
                    .state(Set.of("error", "not_found", "failed", "no_data").contains(str(result.get("status")))
                            ? ToolResultState.ERROR : ToolResultState.SUCCESS)
                    .build();
        }
    }
}
