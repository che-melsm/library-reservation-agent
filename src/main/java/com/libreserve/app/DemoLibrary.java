package com.libreserve.app;

import com.fasterxml.jackson.databind.*;
import com.libreserve.app.service.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.stream.*;

/** Single-process simulator. All users and inventory are fictitious. */
public final class DemoLibrary implements SmartReserveToolService, AdminAiDataToolService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter F = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);
    record Space(int id, String name, int floor, int type) {}
    record Slot(LocalDateTime from, LocalDateTime to) {
        boolean overlaps(Slot other) { return from.isBefore(other.to) && other.from.isBefore(to); }
    }
    record Order(String number, long owner, Space resource, Slot time, List<String> guests) {}
    private static final List<Space> STOCK = List.of(
        new Space(1,"A01",2,1),new Space(2,"A02",2,2),new Space(3,"B01",3,3),
        new Space(4,"R01",3,0),new Space(5,"R02",3,0));
    private static final Set<String> MEMBERS = Set.of("demo-a","demo-b");
    private static final class Pending {
        long owner;
        Slot time;
        List<Space> options;
        int index;
        List<String> guests = List.of();
        Space current() { return options.get(index); }
        Pending(long owner, Slot time, List<Space> spaces) {
            this.owner=owner; this.time=time; this.options=spaces;
        }
    }
    private final Map<String,Pending> pending = new HashMap<>();
    private final List<Order> orders = new ArrayList<>();
    public int count() { return orders.size(); }
    public boolean isSuperAdmin(Long id) { return Long.valueOf(1).equals(id); }
    public boolean hasPendingBooking(String id) { return pending.containsKey(id); }
    public void clearSession(String id) { pending.remove(id); }
    private static String json(Object o) {
        try { return JSON.writeValueAsString(o); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static String result(boolean ok, String msg) {
        return json(Map.of("success",ok,"message",msg));
    }
    private boolean free(Space s, Slot t) {
        return orders.stream().noneMatch(o -> o.resource.equals(s) && t.overlaps(o.time));
    }
    private String offer(Pending p) {
        Space s=p.current();
        return json(Map.of("success",true,"recommended",Map.of("seatId",s.id,"seatNo",s.name,
                "areaName","演示馆","floor",s.floor,"seatTypeName",List.of("研讨室","普通","电源","靠窗").get(s.type)),
                "startTime",F.format(p.time.from),"endTime",F.format(p.time.to),
                "message","候选 "+s.name+"，请明确回复确认、换一个或取消。"));
    }
    public synchronized String executeTool(Long user, String id, String name, String args) {
        if (name.startsWith("admin_")) return executeAdminTool(user,name,args);
        if (!id.startsWith(user+":")) return result(false,"会话不匹配");
        try {
            JsonNode q=JSON.readTree(args);
            return switch(name) {
                case "search_available_seats","search_available_rooms" -> {
                    clearSession(id);
                    boolean room=name.endsWith("rooms");
                    Slot time=new Slot(LocalDateTime.parse(q.path("startTime").asText(),F),
                            LocalDateTime.parse(q.path("endTime").asText(),F));
                    if (!time.from.isBefore(time.to)) yield result(false,"结束时间须晚于开始时间");
                    int floor=q.path("floor").asInt(), type=q.path("seatType").asInt();
                    var options=STOCK.stream().filter(s -> (s.type==0)==room)
                        .filter(s -> floor==0 || floor==s.floor).filter(s -> room || type==0 || type==s.type)
                        .filter(s -> free(s,time)).toList();
                    if (options.isEmpty()) yield result(false,"没有符合条件的资源");
                    var p=new Pending(user,time,options);
                    pending.put(id,p);
                    yield offer(p);
                }
                case "validate_participants" -> {
                    Pending p=pending.get(id);
                    if (p==null || p.current().type!=0) yield result(false,"请先选择研讨室");
                    p.guests=List.of();
                    List<String> members=new ArrayList<>();
                    JsonNode names=q.path("participantUsernames");
                    if (names.isArray()) names.forEach(v -> members.add(v.asText()));
                    if (members.isEmpty() || !MEMBERS.containsAll(members)) yield result(false,"参会人无效");
                    p.guests=members.stream().distinct().toList();
                    yield result(true,"参会人已校验，请确认");
                }
                case "switch_to_next_option" -> trySwitchNext(id);
                case "cancel_booking_flow" -> tryCancelFlow(id);
                case "create_seat_reservation","create_room_reservation" -> result(false,"请在服务端确认候选");
                default -> result(false,"未知工具");
            };
        } catch (Exception e) { return result(false,"参数格式错误"); }
    }
    public synchronized String trySwitchNext(String id) {
        Pending p=pending.get(id);
        if (p==null) return result(false,"无待确认候选");
        if (p.index+1>=p.options.size()) return result(false,"没有更多候选，仍保留原选择");
        p.index++;
        return offer(p);
    }
    public synchronized String tryCancelFlow(String id) {
        clearSession(id);
        return result(true,"本次选择已取消");
    }
    public synchronized String tryConfirmPending(Long user,String id) {
        Pending p=pending.get(id);
        if (p==null || p.owner!=user) return result(false,"没有可确认的候选");
        if (p.current().type==0 && p.guests.isEmpty()) return result(false,"请先校验参会人");
        pending.remove(id);
        if (!free(p.current(),p.time)) return result(false,"时段已被占用，请重新查询");
        String number="DEMO-"+(orders.size()+1);
        orders.add(new Order(number,user,p.current(),p.time,p.guests));
        return json(Map.of("success",true,"reserveNo",number,"seatNo",p.current().name,
                "areaName","演示馆","startTime",F.format(p.time.from),"endTime",F.format(p.time.to),
                "participantUsernames",p.guests));
    }
    public synchronized String executeAdminTool(Long user,String name,String args) {
        if (!isSuperAdmin(user)) return result(false,"无管理权限");
        try {
            var q=JSON.readTree(args);
            LocalDate today=LocalDate.now();
            Object data=switch(name) {
                case "admin_get_dashboard_statistics" -> Map.of("spaces",STOCK.size(),"orders",count());
                case "admin_get_today_summary" -> orders.stream().filter(o->o.time.from.toLocalDate().equals(today)).count();
                case "admin_get_reservation_trend" -> orders.stream()
                        .filter(o->!o.time.from.toLocalDate().isBefore(today.minusDays(Math.min(30,Math.max(1,q.path("days").asInt(7)))-1)))
                        .filter(o->!o.time.from.toLocalDate().isAfter(today))
                        .collect(Collectors.groupingBy(o->o.time.from.toLocalDate().toString(),Collectors.counting()));
                case "admin_list_reservations" -> orders.stream().skip(Math.max(0,q.path("offset").asInt()))
                        .limit(Math.min(500,Math.max(1,q.path("limit").asInt(100))))
                        .map(o->Map.of("number",o.number,"space",o.resource.name,"start",F.format(o.time.from))).toList();
                case "admin_get_reservation_statistics" -> orders.stream()
                        .collect(Collectors.groupingBy(o->o.resource.name,Collectors.counting()));
                case "admin_get_user_overview" -> Map.of("activeReaders",orders.stream().map(Order::owner).distinct().count());
                case "admin_get_violation_summary" -> "演示库未接入违规记录";
                case "admin_get_ml_forecast" -> "演示库未加载预测模型";
                case "admin_get_areas_overview" -> STOCK;
                default -> null;
            };
            return data==null ? result(false,"未知工具") : json(Map.of("demo",true,"data",data));
        } catch (Exception e) { return result(false,"参数格式错误"); }
    }
}
