package com.libreserve.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.libreserve.app.ai.AiCompletionResponse;
import com.libreserve.app.service.AiChatService;
import com.libreserve.app.service.impl.*;
import java.util.*;

public class Main {
    /** Predictable tool requests for exercising the real orchestration loop offline. */
    static class Script implements AiChatService {
        private int calls;
        public boolean isEnabled() { return true; }
        public String chat(String s) { return s; }
        public AiCompletionResponse complete(List<Map<String,Object>> messages,List<Map<String,Object>> tools) {
            var last=messages.get(messages.size()-1);
            String q=String.valueOf(last.get("content"));
            if ("tool".equals(last.get("role"))) {
                try {
                    var result=new ObjectMapper().readTree(q);
                    return new AiCompletionResponse(result.path("message").asText(q),List.of());
                } catch(Exception e) { throw new IllegalStateException(e); }
            }
            String name=switch(q) {
                case "查座" -> "search_available_seats";
                case "研讨室" -> "search_available_rooms";
                case "参会人" -> "validate_participants";
                case "看板" -> "admin_get_dashboard_statistics";
                default -> "";
            };
            if(name.isEmpty()) return new AiCompletionResponse("请使用演示指令，或输入 exit 退出。",List.of());
            String args=q.equals("参会人") ? "{\"participantUsernames\":[\"demo-a\"]}" :
                "{\"startTime\":\"2030-05-01 09:00:00\",\"endTime\":\"2030-05-01 11:00:00\"}";
            return new AiCompletionResponse(null,List.of(Map.of("id","c"+(++calls),"type","function",
                    "function",Map.of("name",name,"arguments",args))));
        }
    }
    public static void main(String[] args) {
        boolean live=Arrays.asList(args).contains("--live");
        boolean admin=Arrays.asList(args).contains("--admin");
        var inventory=new DemoLibrary();
        AiChatService model=live ? new AiChatServiceImpl() : new Script();
        if (!model.isEnabled()) throw new IllegalStateException("请先在环境变量中配置 DASHSCOPE_API_KEY");
        var agent=new SmartReserveOrchestratorImpl(model,inventory,inventory);
        System.out.println(live ? "在线模式。会话内容将发往通义千问，请仅使用模拟数据。" :
                "离线示例：查座 / 换一个 / 确认 / 研讨室 / 参会人 / 确认 / 取消 / 看板");
        System.out.println("虚构演示馆 | "+(admin?"管理员":"读者")+" | 输入 exit 退出");
        Scanner input=new Scanner(System.in,java.nio.charset.StandardCharsets.UTF_8);
        while(input.hasNextLine()) {
            String text=input.nextLine().strip();
            if(text.equals("exit")) break;
            if(text.isBlank()) continue;
            try {
                System.out.println(agent.handle(admin?1L:2L,"cli",text));
                System.out.println("演示库已提交预约数："+inventory.count());
            } catch (RuntimeException e) { System.err.println("未能完成请求。请检查服务配置和网络。"); }
        }
    }
}
