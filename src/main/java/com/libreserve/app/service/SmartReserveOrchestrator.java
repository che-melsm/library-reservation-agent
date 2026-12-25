package com.libreserve.app.service;

/**
 * 通义大模型 + Function Calling 智能预约编排
 */
public interface SmartReserveOrchestrator {

    /**
     * 处理用户一轮输入，返回助手回复文本。
     */
    String handle(Long userId, String sessionId, String question);
}
