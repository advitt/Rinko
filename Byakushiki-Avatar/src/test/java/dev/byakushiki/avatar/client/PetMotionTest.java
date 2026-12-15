package dev.byakushiki.avatar.client;

import org.junit.Test;
import static org.junit.Assert.*;

public class PetMotionTest {
    private static PetMotion ready(int fps) {
        var p=new PetMotion();
        for (int i=0;i<fps*.85;i++) p.advance(1f/fps,1,1);
        assertEquals(1,p.camera,.001f);
        assertEquals(0,p.x(),0);
        assertEquals(0,p.drop(),0);
        for (int i=0;i<fps*.5;i++) p.advance(1f/fps,0,0);
        assertTrue(p.touching());
        return p;
    }

    private static PetMotion stroke(int fps,double frequency) {
        var p=ready(fps);
        for (int i=0;i<fps*4;i++) {
            double a=frequency/fps;
            p.advance(1f/fps,(float)(.77*(Math.sin((i+1)*a)-Math.sin(i*a))),0);
            assertTrue(Math.abs(p.roll())<9);
            assertTrue(Float.isFinite(p.hair()));
        }
        return p;
    }

    @Test public void stableContactAcrossRefreshRates() {
        var slow=stroke(30,3.4);
        var fast=stroke(144,3.4);
        assertTrue(slow.comfort>.5f && !slow.leaving());
        assertEquals(slow.roll(),fast.roll(),.65);
        assertEquals(slow.yaw(),fast.yaw(),.65);
        assertEquals(slow.pitch(),fast.pitch(),.35);
        assertTrue(slow.sound());
        assertFalse(slow.sound());
    }

    @Test public void withdrawAndRelax() {
        var p=stroke(60,3);
        p.leave();
        for (int i=0;i<60;i++) p.advance(1/60f,.9f,.3f);
        assertTrue(p.done());
        assertEquals(0,p.camera,0);
        assertEquals(0,p.reach,0);
        assertEquals(0,p.drop(),.001);
        assertEquals(0,p.pitch(),.12);
        assertEquals(0,p.yaw(),.12);
        assertEquals(0,p.roll(),.12);
    }

    @Test public void sustainedFastMovementsRejectButSingleFlickDoesNot() {
        var p=ready(60);
        p.advance(1/60f,12,10);
        for (int i=0;i<60;i++) p.advance(1/60f,0,0);
        assertFalse(p.rejected);
        for(int fps:new int[]{30,60,144}) assertTrue(stroke(fps,29).rejected);
    }
}
