package com.credit;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.credit.support.Support.*;

/** Loopback-only model for end-to-end tests of the real AgentScope pipeline. */
final class ModelStub implements AutoCloseable {
    private final HttpServer server;

    ModelStub(Request request) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var body = obj(parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                var messages = arr(body.get("messages"));
                var system = json(messages.get(0));
                Map<String,Object> message;
                if (system.contains("最终客户报告撰写Agent")) {
                    String prompt = json(messages);
                    var node = NODES.stream().filter(n -> prompt.contains("开展" + switch (n.key()) {
                        case "financial" -> "财报分析";
                        case "related_party" -> "关联交易识别与关联风险排查";
                        default -> n.label();
                    } + "。")).findFirst().orElseThrow();
                    message = map("role", "assistant", "content", ReportFixtures.report(node, request));
                } else {
                    var result = map("status","completed","summary","已整理本步骤模拟材料。","evidence_refs",List.of("用户材料"));
                    boolean structured = json(body.get("tools")).contains("generate_response");
                    message = structured ? map("role","assistant","content",null,"tool_calls",List.of(
                            map("id","test-result","type","function","function",map("name","generate_response",
                                    "arguments",json(map("response",result)))))) : map("role","assistant","content",json(result));
                }
                byte[] data = json(map("choices",List.of(map("message",message,"finish_reason",
                        message.containsKey("tool_calls") ? "tool_calls" : "stop")))).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
    }

    Map<String,String> env() {
        return Map.of("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                "LLM_API_KEY","test","LLM_MODEL","test","LLM_STREAM","false","LLM_TIMEOUT_SECONDS","30");
    }

    public void close() { server.stop(0); }
}
