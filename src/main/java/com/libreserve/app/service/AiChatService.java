package com.libreserve.app.service;

import com.libreserve.app.ai.AiCompletionResponse;

import java.util.List;
import java.util.Map;

public interface AiChatService {

    boolean isEnabled();

    /** 简单单轮问答（无工具） */
    String chat(String question);

    /**
     * 多轮对话，支持 Function Calling。
     *
     * @param messages OpenAI 兼容 messages（含 system/user/assistant/tool）
     * @param tools    工具定义列表，可为 null
     */
    AiCompletionResponse complete(List<Map<String, Object>> messages, List<Map<String, Object>> tools);
}
