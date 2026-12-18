package dev.byakushiki.avatar.client;

import org.junit.Test;
import static org.junit.Assert.*;

public class BodyTurnTest {
    @Test public void attentionChangesDoNotShakeTheTorsoNearFortyFiveDegrees() {
        for (int fps:new int[]{20,60,144}) for (int sign:new int[]{-1,1}) {
            var turn=new BodyTurn();
            for (int i=0;i<fps*5;i++) {
                double t=(double)i/fps;
                float raw=(int)(t*10)%2==0 ? 0 : 13*sign;
                float yaw=turn.sample(t,raw,45*sign,true);
                if (t>1) assertEquals(2*sign,yaw,.002);
                assertEquals(yaw,turn.sample(t,raw,45*sign,true),0);
            }
        }
    }

    @Test public void widerTurnsFollowTheHeadAndReleaseOnAlignment() {
        var turn=new BodyTurn();
        turn.sample(0,170,-145,true);
        float yaw=0;
        for (int i=1;i<=60;i++) yaw=turn.sample(i/60.,170,-110,true);
        assertEquals(207,yaw,.05);
        for (int i=61;i<=120;i++) yaw=turn.sample(i/60.,-110,-110,true);
        assertEquals(250,yaw,.05);
        assertEquals(-175,turn.sample(4,-175,-175,true),0);
    }

    @Test public void walkingReleasesAnchor() {
        var turn=new BodyTurn();
        turn.sample(0,0,45,true);
        for (int i=1;i<=20;i++) turn.sample(i*.05,32,45,false);
        assertEquals(32,turn.sample(1.05,32,45,false),.01);
    }
}
