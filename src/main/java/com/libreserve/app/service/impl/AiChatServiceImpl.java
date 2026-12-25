package com.libreserve.app.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.libreserve.app.ai.AiCompletionResponse;
import com.libreserve.app.service.AiChatService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AiChatServiceImpl implements AiChatService {
    private final boolean aiEnabled = true;
    private final String apiKey = System.getenv("DASHSCOPE_API_KEY");
    private final String apiUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";
    private final String model = "qwen-plus";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private static final String SIMPLE_SYSTEM_PROMPT = """
            你是图书馆预约系统智能助手，由阿里云通义千问大模型驱动。
            仅回答座位/研讨室预约、签到退座、违规黑名单、空间开放时间、报修相关问题。
            用户问用什么模型时，如实说明是通义千问。用简洁中文回答，200字以内。无关问题请礼貌拒绝。""";

    @Override
    public boolean isEnabled() {
        return aiEnabled && apiUrl != null && !apiUrl.isBlank()
                && apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String chat(String question) {
        if (!isEnabled()) {
            return null;
        }
        try {
            List<Map<String, Object>> messages = List.of(
                    Map.of("role", "system", "content", SIMPLE_SYSTEM_PROMPT),
                    Map.of("role", "user", "content", question)
            );
            AiCompletionResponse resp = complete(messages, null);
            return resp.getContent();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public AiCompletionResponse complete(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        if (!isEnabled()) {
            throw new IllegalStateException("AI 未启用或未配置 API Key");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", messages);
            body.put("temperature", 0.3);
            if (tools != null && !tools.isEmpty()) {
                body.put("tools", tools);
                body.put("tool_choice", "auto");
            }
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .timeout(Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new RuntimeException("大模型 API 响应异常: HTTP " + response.statusCode());
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode message = root.path("choices").path(0).path("message");
            String content = message.path("content").asText(null);
            List<Map<String, Object>> toolCalls = parseToolCalls(message.path("tool_calls"));
            return new AiCompletionResponse(content, toolCalls);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("大模型调用失败: " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> parseToolCalls(JsonNode toolCallsNode) {
        if (toolCallsNode == null || !toolCallsNode.isArray() || toolCallsNode.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (JsonNode tc : toolCallsNode) {
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", tc.path("id").asText());
            call.put("type", tc.path("type").asText("function"));
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", tc.path("function").path("name").asText());
            fn.put("arguments", tc.path("function").path("arguments").asText("{}"));
            call.put("function", fn);
            result.add(call);
        }
        return result;
    }

}
