package com.libreserve.app.service;

/**
 * 超级管理员 AI 数据查询工具（由运行环境授予演示角色）
 */
public interface AdminAiDataToolService {

    boolean isSuperAdmin(Long userId);

    String executeAdminTool(Long userId, String toolName, String argumentsJson);
}
