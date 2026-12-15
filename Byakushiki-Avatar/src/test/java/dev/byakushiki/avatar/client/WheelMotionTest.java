package dev.byakushiki.avatar.client;

import org.junit.Test;
import static org.junit.Assert.*;

public class WheelMotionTest {
    @Test public void stableTargetsAndGaps() {
        var w=new WheelMotion();
        assertEquals(-1,w.hit(0,0));
        assertEquals(-1,w.hit(0,-110));
        assertEquals(-1,w.hit(220,0));
        for (int i=0;i<4;i++) {
            double a=WheelMotion.angle(i);
            assertEquals(i,w.hit(124*Math.cos(a),124*Math.sin(a)));
        }
        w.update(1,-60,120,164,.016f);
        assertEquals(1,w.hit(2,120));
        assertEquals(2,w.hit(12,120));
    }
    @Test public void longGiftNameClearsExpandedSector() {
        var w=new WheelMotion();
        for (int i=0;i<60;i++) w.update(3,60,30,390,.016f);
        assertTrue(w.x.value-w.width.value/2>195);
    }

    @Test public void staysClearOfFaceAndHotbar() {
        for (float dt:new float[]{.004f,.016f,.05f,2f}) {
            var w=new WheelMotion();
            for (int i:new int[]{0,3,1,2,-1,0}) for (int j=0;j<90;j++) {
                w.update(i,0,100,205,dt);
                assertTrue(w.tipY>=7 && w.tipY+24<262);
                if (Math.abs(w.x.value)<180) assertTrue(w.tipY>=219);
                assertTrue(Float.isFinite(w.width.value));
            }
        }
    }
}
