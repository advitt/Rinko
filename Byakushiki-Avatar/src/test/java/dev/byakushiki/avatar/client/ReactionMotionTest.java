package dev.byakushiki.avatar.client;

import dev.tungstenbot.client.BotLook;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReactionMotionTest {
    private static final IdleClips.Pose REST=IdleClips.Pose.NONE;
    private static BotLook.Frame look(float yaw,float gaze,int focus,long end) {
        return new BotLook.Frame(yaw,0,0,gaze,0,focus!=0,focus,end);
    }

    @Test public void eyesLeadTiltAndRepeatedObservationDoesNotRestartIt() {
        var r=new ReactionMotion();
        r.update(0,0,look(0,0,0,0),0,0,true,true);
        for(int i=1;i<=60;i++) {
            double t=i*.05;
            r.update(t,i,look(0,-1,1,0),0,0,true,true);
            var pose=r.apply(REST,t,1);
            if (i==1) {
                assertTrue(r.eyesX<-.5);
                assertEquals(0,pose.head().roll(),0);
            }
            if (i==14) assertTrue(pose.head().roll()<-4);
            if (i==60) {
                assertEquals(REST,pose);
                assertNull(r.priority(t));
            }
        }
    }

    @Test public void leanOnBrakingRelaxesAndProximityIsBounded() {
        var r=new ReactionMotion();
        r.update(0,0,look(179,0,0,0),1,0,true,true);
        r.update(.05,1,look(-179,0,0,0),0,0,true,true);
        var stop=r.apply(REST,.05,1);
        assertTrue(stop.waist().pitch()<-3);
        assertTrue(stop.waist().roll()<0 && stop.waist().roll()>-1);
        for(int i=2;i<=40;i++) r.update(i*.05,i,look(-179,0,0,0),0,1,true,true);
        assertEquals(10,r.apply(REST,2,1).waist().pitch(),.02);
        assertEquals(REST,r.apply(REST,2,0));
    }

    @Test public void speechOnlyUsesFreeHandAndEndsWithLine() {
        for (boolean freeLeft:new boolean[]{false,true}) {
            var r=new ReactionMotion();
            for(int i=0;i<=30;i++) {
                double t=i*.05;
                r.update(t,100+i,look(0,0,0,128),0,0,freeLeft,!freeLeft);
                var pose=r.apply(REST,t,1);
                if (i==6) assertTrue(pose.head().pitch()<-4);
                if (i==10) {
                    assertTrue((freeLeft?pose.left():pose.right()).pitch()>30);
                    assertEquals(0,(freeLeft?pose.right():pose.left()).pitch(),0);
                }
                if (i==30) assertEquals(REST,pose);
            }
        }
    }
}
