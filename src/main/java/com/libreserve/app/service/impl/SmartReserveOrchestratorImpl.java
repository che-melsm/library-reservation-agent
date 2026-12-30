package com.libreserve.app.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.libreserve.app.ai.AiCompletionResponse;
import com.libreserve.app.service.AdminAiDataToolService;
import com.libreserve.app.service.AiChatService;
import com.libreserve.app.service.SmartReserveOrchestrator;
import com.libreserve.app.service.SmartReserveToolService;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SmartReserveOrchestratorImpl implements SmartReserveOrchestrator {

    private static final DateTimeFormatter NOW_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_HISTORY_MESSAGES = 60;
    private final int maxToolRounds = 6;

    private final AiChatService aiChatService;
    private final SmartReserveToolService smartReserveToolService;
    private final AdminAiDataToolService adminAiDataToolService;

    /** sessionId → 对话 messages（不含 system，system 每次动态注入） */
    private final Map<String, List<Map<String, Object>>> sessionHistories = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SmartReserveOrchestratorImpl(AiChatService chat, SmartReserveToolService reserve, AdminAiDataToolService admin) {
        this.aiChatService = chat;
        this.smartReserveToolService = reserve;
        this.adminAiDataToolService = admin;
    }

    @Override
    public synchronized String handle(Long userId, String sessionId, String question) {
        Objects.requireNonNull(userId);
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("sessionId");
        sessionId = userId + ":" + sessionId;
        List<Map<String, Object>> history = sessionHistories.computeIfAbsent(sessionId, k -> new ArrayList<>());
        trimHistory(history);

        String quickAnswer = tryHandleBookingIntent(userId, sessionId, question, history);
        if (quickAnswer != null) {
            return quickAnswer;
        }

        int historyStartIndex = history.size();

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", buildSystemPrompt(userId)));
        messages.addAll(history);
        messages.add(Map.of("role", "user", "content", question));

        List<Map<String, Object>> tools = buildTools(userId);
        String finalAnswer = null;

        for (int round = 0; round < maxToolRounds; round++) {
            AiCompletionResponse resp = aiChatService.complete(messages, tools);
            Map<String, Object> assistantMsg = resp.toAssistantMessage();
            messages.add(assistantMsg);

            if (!resp.hasToolCalls()) {
                finalAnswer = resp.getContent();
                if (finalAnswer == null || finalAnswer.isBlank()) {
                    finalAnswer = "抱歉，我暂时无法回答，请换个方式描述您的问题。";
                }
                break;
            }

            for (Map<String, Object> toolCall : resp.getToolCalls()) {
                String toolCallId = String.valueOf(toolCall.get("id"));
                @SuppressWarnings("unchecked")
                Map<String, Object> fn = (Map<String, Object>) toolCall.get("function");
                String name = String.valueOf(fn.get("name"));
                String args = String.valueOf(fn.get("arguments"));

                String toolResult = smartReserveToolService.executeTool(userId, sessionId, name, args);
                Map<String, Object> toolMsg = new LinkedHashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", toolCallId);
                toolMsg.put("content", toolResult);
                messages.add(toolMsg);
            }
        }

        if (finalAnswer == null) {
            finalAnswer = "处理您的请求时步骤较多，请简化描述或稍后重试。";
            messages.add(Map.of("role", "assistant", "content", finalAnswer));
        }

        // 持久化本轮完整对话链（含 tool 调用），供下轮「确认」等续接
        int newMsgStart = 1 + historyStartIndex;
        for (int i = newMsgStart; i < messages.size(); i++) {
            history.add(copyMessage(messages.get(i)));
        }
        trimHistory(history);

        return finalAnswer;
    }

    /**
     * 待确认预约流程中，服务端直接识别「确认/换一个/取消」，避免大模型误调 search 或 switch。
     */
    private String tryHandleBookingIntent(Long userId, String sessionId, String question,
                                          List<Map<String, Object>> history) {
        if (!smartReserveToolService.hasPendingBooking(sessionId)) {
            return null;
        }
        String q = question == null ? "" : question.trim();

        // Clarification must not commit or discard a pending choice, even in live mode.
        if (q.matches("(?i)^(确认|确定|是|同意|立即预约|yes|取消|不要了|算了|不预约了|中止|停止).*?[?？].*")) {
            String answer = "当前候选仍保留。要提交请回复「确认」，放弃请回复「取消」。";
            appendTurnToHistory(history, question, answer);
            return answer;
        }

        if (isCancelMessage(q)) {
            String result = smartReserveToolService.tryCancelFlow(sessionId);
            if (result == null) return null;
            String answer = "已取消当前预约流程。如需重新预约，请告诉我时间和偏好。";
            appendTurnToHistory(history, question, answer);
            return answer;
        }

        if (isSwitchMessage(q)) {
            String result = smartReserveToolService.trySwitchNext(sessionId);
            if (result == null) return null;
            String answer = formatSwitchResult(result);
            appendTurnToHistory(history, question, answer);
            return answer;
        }

        if (isConfirmationMessage(q)) {
            String result = smartReserveToolService.tryConfirmPending(userId, sessionId);
            if (result == null) return null;
            if (isToolSuccess(result)) {
                String answer = formatReservationSuccess(result);
                appendTurnToHistory(history, question, answer);
                return answer;
            }
            String msg = readToolMessage(result);
            if (msg != null && msg.contains("缺少参会人")) {
                return null;
            }
            String answer = "预约失败：" + (msg != null ? msg : "请稍后重试");
            appendTurnToHistory(history, question, answer);
            return answer;
        }

        return null;
    }

    private void appendTurnToHistory(List<Map<String, Object>> history, String question, String answer) {
        history.add(Map.of("role", "user", "content", question));
        history.add(Map.of("role", "assistant", "content", answer));
        trimHistory(history);
    }

    private boolean isConfirmationMessage(String q) {
        if (q.isBlank()) return false;
        String s = q.strip().toLowerCase(Locale.ROOT);
        return s.matches("(确认|确定|确认预约|是|是的|同意|立即预约|yes)[。！!]*");
    }

    private boolean isSwitchMessage(String q) {
        return q.matches("^(换一个|再换|换一间|下一个|下一间|其他选项|换个|换房间|换研讨室)[。！!]*$");
    }

    private boolean isCancelMessage(String q) {
        return q.strip().matches("(取消|取消预约|取消当前预约|取消本次预约|不要了|算了|不预约了|中止|停止)[。！!]*");
    }

    private boolean isToolSuccess(String json) {
        try {
            return objectMapper.readTree(json).path("success").asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    private String readToolMessage(String json) {
        try {
            JsonNode n = objectMapper.readTree(json);
            String msg = n.path("message").asText(null);
            return (msg == null || msg.isBlank()) ? null : msg;
        } catch (Exception e) {
            return null;
        }
    }

    private String formatReservationSuccess(String json) {
        try {
            JsonNode n = objectMapper.readTree(json);
            StringBuilder sb = new StringBuilder("预约成功！\n\n");
            sb.append("预约编号：**").append(n.path("reserveNo").asText("")).append("**\n");
            if (!n.path("seatNo").asText("").isBlank()) {
                sb.append("资源：**").append(n.path("seatNo").asText(""))
                        .append("**（").append(n.path("areaName").asText("")).append("）\n");
            }
            sb.append("时间：").append(n.path("startTime").asText(""))
                    .append(" 至 ").append(n.path("endTime").asText("")).append("\n");
            if (n.has("participantUsernames") && n.get("participantUsernames").isArray()) {
                sb.append("参会人：");
                n.get("participantUsernames").forEach(u -> sb.append(u.asText()).append(" "));
                sb.append("\n");
            }
            sb.append("\n演示记录仅保留在本次运行的内存中。");
            return sb.toString().trim();
        } catch (Exception e) {
            return "演示预约已创建。";
        }
    }

    private String formatSwitchResult(String json) {
        try {
            JsonNode n = objectMapper.readTree(json);
            JsonNode rec = n.path("recommended");
            if (rec.isMissingNode() || rec.isNull()) {
                return readToolMessage(json) != null ? readToolMessage(json) : "已切换选项，请确认是否预约。";
            }
            return String.format("""
                    已为您切换至下一个可用选项：

                    **%s**（%s）
                    楼层：%s｜类型：%s
                    时段：%s 至 %s

                    确认预约请回复 **「是」** 或 **「确认」**；换下一个请回复 **「换一个」**；取消请回复 **「取消」**。""",
                    rec.path("seatNo").asText(""),
                    rec.path("areaName").asText(""),
                    rec.path("floor").asText(""),
                    rec.path("seatTypeName").asText(""),
                    n.path("startTime").asText(""),
                    n.path("endTime").asText(""));
        } catch (Exception e) {
            return "已切换至下一个可用选项，请回复「确认」完成预约。";
        }
    }

    private Map<String, Object> copyMessage(Map<String, Object> msg) {
        return new LinkedHashMap<>(msg);
    }

    private void trimHistory(List<Map<String, Object>> history) {
        while (history.size() > MAX_HISTORY_MESSAGES) {
            history.remove(0);
            while (!history.isEmpty() && !"user".equals(history.get(0).get("role"))) history.remove(0);
        }
    }

    private String buildSystemPrompt(Long userId) {
        return "你是图书馆演示助手。当前时间 " + LocalDateTime.now().format(NOW_FMT)
            + "。使用虚构数据。查座位或研讨室后展示候选、时间并等待明确确认。"
            + "创建操作仅由服务端收到明确确认后执行。不要自行声称已经预订。"
            + "研讨室可用 validate_participants 校验示例成员 demo-a 或 demo-b。"
            + "管理统计只使用授权工具。不编造未返回的数据。";
    }

    private List<Map<String, Object>> buildTools(Long userId) {
        List<Map<String, Object>> tools = new ArrayList<>(buildReservationTools());
        if (adminAiDataToolService.isSuperAdmin(userId)) {
            tools.addAll(buildAdminTools());
        }
        // Creation contracts remain documented but are never given to the model.
        tools.removeIf(t -> ((Map<?,?>) t.get("function")).get("name").toString().startsWith("create_"));
        return tools;
    }

    public List<Map<String, Object>> buildReservationTools() {
        return new ArrayList<>(List.of(
                tool("search_available_seats", "查询指定时段可用座位（非研讨室）", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "startTime", Map.of("type", "string", "description", "开始时间 yyyy-MM-dd HH:mm:ss"),
                                "endTime", Map.of("type", "string", "description", "结束时间 yyyy-MM-dd HH:mm:ss"),
                                "floor", Map.of("type", "string", "description", "楼层偏好，如 3"),
                                "seatType", Map.of("type", "integer", "description", "1普通 2带电源 3靠窗")
                        ),
                        "required", List.of("startTime", "endTime")
                )),
                tool("search_available_rooms", "查询指定时段可用研讨室", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "startTime", Map.of("type", "string", "description", "开始时间 yyyy-MM-dd HH:mm:ss"),
                                "endTime", Map.of("type", "string", "description", "结束时间 yyyy-MM-dd HH:mm:ss"),
                                "floor", Map.of("type", "string", "description", "楼层偏好，如 3")
                        ),
                        "required", List.of("startTime", "endTime")
                )),
                tool("switch_to_next_option", "仅当用户明确说换一个/下一个/再换时，切换到下一个候选（禁止在用户说「是/确认」时调用）", Map.of(
                        "type", "object",
                        "properties", Map.of()
                )),
                tool("create_seat_reservation", "用户确认后创建座位预约", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "seatId", Map.of("type", "integer", "description", "座位ID，来自 search 结果"),
                                "startTime", Map.of("type", "string", "description", "开始时间"),
                                "endTime", Map.of("type", "string", "description", "结束时间")
                        ),
                        "required", List.of("seatId", "startTime", "endTime")
                )),
                tool("create_room_reservation", "用户明确确认（是/确认/好的）后创建研讨室预约，禁止在未确认前调用", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "seatId", Map.of("type", "integer", "description", "研讨室ID"),
                                "startTime", Map.of("type", "string", "description", "开始时间"),
                                "endTime", Map.of("type", "string", "description", "结束时间"),
                                "participantUsernames", Map.of(
                                        "type", "array",
                                        "items", Map.of("type", "string"),
                                        "description", "参会人学号列表，至少1个"
                                )
                        ),
                        "required", List.of("seatId", "startTime", "endTime", "participantUsernames")
                )),
                tool("validate_participants", "校验参会人学号是否存在", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "participantUsernames", Map.of(
                                        "type", "array",
                                        "items", Map.of("type", "string")
                                )
                        ),
                        "required", List.of("participantUsernames")
                )),
                tool("cancel_booking_flow", "取消当前预约对话流程", Map.of(
                        "type", "object",
                        "properties", Map.of()
                ))
        ));
    }

    public List<Map<String, Object>> buildAdminTools() {
        return List.of(
                tool("admin_get_dashboard_statistics", "获取演示资源总数和当前预约总数", Map.of(
                        "type", "object", "properties", Map.of()
                )),
                tool("admin_get_today_summary", "获取今日预约数", Map.of(
                        "type", "object", "properties", Map.of()
                )),
                tool("admin_get_reservation_trend", "获取近N日预约量趋势", Map.of(
                        "type", "object",
                        "properties", Map.of("days", Map.of("type", "integer", "description", "天数1-30，默认7")),
                        "required", List.of()
                )),
                tool("admin_list_reservations", "分页查询演示预约（仅支持 offset 和 limit）", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "limit", Map.of("type", "integer", "description", "每页条数，默认100，最大500"),
                                "offset", Map.of("type", "integer", "description", "分页偏移，默认0")
                        ),
                        "required", List.of()
                )),
                tool("admin_get_reservation_statistics", "按资源名称汇总本次运行的预约数量", Map.of(
                        "type", "object", "properties", Map.of()
                )),
                tool("admin_get_user_overview", "按预约统计活跃读者数", Map.of(
                        "type", "object", "properties", Map.of()
                )),
                tool("admin_get_violation_summary", "展示违规记录接口的可用性，演示不含违规数据", Map.of(
                        "type", "object",
                        "properties", Map.of("limit", Map.of("type", "integer", "description", "近期条数，默认10")),
                        "required", List.of()
                )),
                tool("admin_get_ml_forecast", "展示预测接口的可用性，本演示未加载模型", Map.of(
                        "type", "object", "properties", Map.of()
                )),
                tool("admin_get_areas_overview", "列出演示资源", Map.of(
                        "type", "object", "properties", Map.of()
                ))
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> tool(String name, String description, Map<String, Object> parameters) {
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", parameters);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("type", "function");
        t.put("function", fn);
        return t;
    }
}
