package com.libreserve.app;

import com.libreserve.app.service.impl.SmartReserveOrchestratorImpl;
import java.util.*;

public class Checks {
    static int count;
    static void check(boolean ok,String label) {
        if (!ok) throw new AssertionError(label);
        count++;
        System.out.println("PASS "+label);
    }
    public static void main(String[] args) {
        var db=new DemoLibrary();
        var agent=new SmartReserveOrchestratorImpl(new Main.Script(),db,db);
        check(agent.buildReservationTools().size()==7 && agent.buildAdminTools().size()==9,"7 + 9 contracts");
        check(agent.handle(2L,"s","查座").contains("A01") && db.count()==0,"preview only");
        agent.handle(2L,"s","确认？");
        check(db.count()==0 && db.hasPendingBooking("2:s"),"question is not consent");
        agent.handle(2L,"s","取消预约有什么影响？");
        check(db.hasPendingBooking("2:s"),"cancellation question keeps selection");
        agent.handle(2L,"s","yes?");
        check(db.count()==0 && db.hasPendingBooking("2:s"),"English question is not consent");
        agent.handle(2L,"s","不要确认预约");
        check(db.count()==0,"negative confirmation");
        agent.handle(2L,"s","查座");
        check(agent.handle(2L,"s","换一个").contains("A02"),"switch");
        agent.handle(3L,"s","确认");
        check(db.count()==0,"per-user session");
        check(agent.handle(2L,"s","确认！").contains("A02") && db.count()==1,"confirm selected seat");
        agent.handle(2L,"s","确认");
        check(db.count()==1,"repeated confirmation");
        agent.handle(2L,"s","研讨室");
        agent.handle(2L,"s","确认");
        check(db.count()==1,"missing participants");
        check(agent.handle(2L,"s","参会人").contains("已校验"),"validate participants");
        agent.handle(2L,"s","确认");
        check(db.count()==2,"room commit");
        check(agent.handle(2L,"s","看板").contains("无管理权限"),"reject reader stats");
        check(agent.handle(1L,"s","看板").contains("orders"),"admin stats");
        agent.handle(2L,"p","查座");
        agent.handle(3L,"p","查座");
        check(db.executeTool(2L,"2:p","create_seat_reservation","{}").contains("false"),"no direct model write");
        agent.handle(2L,"p","确认");
        check(agent.handle(3L,"p","确认").contains("占用") && db.count()==3,"check conflict on commit");
        agent.handle(2L,"x","查座");
        agent.handle(2L,"x","取消预约！");
        agent.handle(2L,"x","确认");
        check(db.count()==3,"cancel");
        check(db.executeTool(2L,"2:test","search_available_seats","{}").contains("false"),"invalid input");
        System.out.println(count+" checks passed");
    }
}
