package com.libreserve.app.ai;



import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 大模型单次 completion 响应（含可选 tool_calls）
 */

public class AiCompletionResponse {

    private final String content;
    private final List<Map<String, Object>> toolCalls;

    public AiCompletionResponse(String content, List<Map<String, Object>> toolCalls) {
        this.content = content;
        this.toolCalls = toolCalls != null ? toolCalls : List.of();
    }

    public String getContent() { return content; }
    public List<Map<String,Object>> getToolCalls() { return toolCalls; }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    /** 构造可写入 messages 历史的 assistant 消息 */
    public Map<String, Object> toAssistantMessage() {
        var msg = new java.util.LinkedHashMap<String, Object>();
        msg.put("role", "assistant");
        msg.put("content", content == null || content.isBlank() ? null : content);
        if (hasToolCalls()) {
            msg.put("tool_calls", new ArrayList<>(toolCalls));
        }
        return msg;
    }
}
