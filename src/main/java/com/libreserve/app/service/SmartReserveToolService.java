package com.libreserve.app.service;

/**
 * 智能预约 Function Calling 工具执行层（查座、提交等，不含大模型调用）
 */
public interface SmartReserveToolService {

    String executeTool(Long userId, String sessionId, String toolName, String argumentsJson);

    void clearSession(String sessionId);

    /** 是否存在待确认的查座/研讨室候选 */
    boolean hasPendingBooking(String sessionId);

    /** 用户确认后直接按当前候选提交；无待确认流程时返回 null */
    String tryConfirmPending(Long userId, String sessionId);

    /** 用户要求换选项时切换候选；无待确认流程时返回 null */
    String trySwitchNext(String sessionId);

    /** 用户取消预约流程 */
    String tryCancelFlow(String sessionId);
}
