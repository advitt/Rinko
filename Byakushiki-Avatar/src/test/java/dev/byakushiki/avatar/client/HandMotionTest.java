package dev.byakushiki.avatar.client;

import net.minecraft.util.Arm;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.Test;
import static org.junit.Assert.*;

public class HandMotionTest {
    @Test public void helpingGestureFadesAfterLanding() {
        assertEquals(0,HandMotion.lift(0),0);
        assertEquals(.5,HandMotion.lift(.09),.001);
        assertEquals(1,HandMotion.lift(.25),0);
        assertEquals(.5,HandMotion.lift(.475),.001);
        assertEquals(0,HandMotion.lift(.65),0);
    }

    @Test public void highStepSharesReachAndRaisesGrip() {
        var a=new Vec3d(0,1.36,0);
        var b=a.add(.45,1.35,0);
        var forward=new Vec3d(0,0,1);
        var hand=HandMotion.meet(a,b,.62,.56,forward,.85);
        assertEquals(a.distanceTo(hand)/.62,b.distanceTo(hand)/.56,.0001);
        var stair=a.add(.48,.5,0);
        var raised=HandMotion.meet(a,stair,.62,.56,forward,.85);
        assertTrue(raised.y>HandMotion.meet(a,stair,.62,.56,forward,.19).y);
        assertEquals(.62,a.distanceTo(raised),.001);
        assertEquals(.56,stair.distanceTo(raised),.001);
    }

    @Test public void sleeveKeepsRollWhenPassingBelowShoulder() {
        for (float yaw:new float[]{0,90,179,-179}) {
            Vector3f last=null;
            for (int i=-25;i<=25;i++) {
                var reach=new Vec3d(i*.002,-.62,.0001);
                var rotation=HandMotion.sleeve(reach,yaw);
                var along=rotation.transform(new Vector3f(0,1,0));
                var edge=rotation.transform(new Vector3f(1,0,0));
                var n=reach.normalize();
                assertEquals(0,along.distance((float)n.x,(float)n.y,(float)n.z),.00001);
                if (last!=null) assertTrue(last.dot(edge)>.999);
                last=edge;
            }
        }
        var down=new Vec3d(0,-1,0);
        var before=HandMotion.sleeve(down,179).transform(new Vector3f(1,0,0));
        var after=HandMotion.sleeve(down,-179).transform(new Vector3f(1,0,0));
        assertTrue(before.dot(after)>.999);
    }

    @Test public void palmStaysNearContactAndSleeveEntersFromBelow() {
        var palm=new Vec3d(.35,.8,.25);
        var shoulder=new Vec3d(.22,1.36,0);
        var tip=HandMotion.gripPoint(shoulder,palm);
        assertEquals(.075,tip.distanceTo(palm),.00001);
        assertTrue(tip.distanceTo(shoulder)<palm.distanceTo(shoulder));
        for (Arm arm:Arm.values()) for (float yaw:new float[]{-180,-50,0,90,179})
            for (float pitch:new float[]{0,45,75,90}) {
                var origin=HandMotion.sleeveOrigin(yaw,pitch,arm);
                assertTrue(origin.dotProduct(Vec3d.fromPolar(pitch,yaw))<0);
                assertTrue(origin.dotProduct(Vec3d.fromPolar(pitch+90,yaw))>.4);
                assertTrue(origin.dotProduct(HandMotion.right(yaw))*(arm==Arm.RIGHT?1:-1)>.38);
            }
    }

    @Test public void adjacentAndFacingPartners() {
        var right=HandMotion.right(0);
        assertEquals(Arm.LEFT,HandMotion.partner(new Vec3d(0,0,1),0,Arm.RIGHT,180,null));
        assertEquals(Arm.RIGHT,HandMotion.partner(new Vec3d(0,0,1),0,Arm.LEFT,180,null));
        assertEquals(Arm.LEFT,HandMotion.partner(right,0,Arm.RIGHT,0,Arm.LEFT));
        assertEquals(Arm.RIGHT,HandMotion.nearest(right,0,Arm.LEFT));
        assertEquals(Arm.LEFT,HandMotion.nearest(right.negate(),0,Arm.RIGHT));
        assertEquals(Arm.RIGHT,HandMotion.nearest(right.negate(),180,Arm.LEFT));
        assertEquals(Arm.LEFT,HandMotion.nearest(new Vec3d(-.08,0,1),0,Arm.LEFT));
    }

    @Test public void wristsReachSamePointAtDifferentHeights() {
        for (double gap:new double[]{.8,1,1.3,1.55}) {
            Vec3d a=HandMotion.shoulder(Vec3d.ZERO,0,Arm.RIGHT,1.36);
            Vec3d b=HandMotion.shoulder(new Vec3d(-gap,0,0),0,Arm.LEFT,1.74);
            var grip=HandMotion.meet(a,b,.62,.73,new Vec3d(0,0,1),.2);
            assertEquals(.62,a.distanceTo(grip),.002);
            assertEquals(.73,b.distanceTo(grip),.002);
            assertTrue(grip.y<a.y && grip.z>0);
        }
    }

    @Test public void palmFollowsSlopedHairBelowNominalCrown() {
        var h=new HairSurface();
        var view=new Matrix4f().translate(1,2,3).rotateX(.7f).rotateY(.6f);
        var center=view.transformPosition(new Vector3f());
        var inv=new Matrix4f(view).invert();
        for (var p:new float[][]{{-.2f,-.15f,-.2f},{.2f,-.05f,-.2f},{.2f,-.05f,.2f},{-.2f,-.15f,.2f}})
            h.vertex(view,p[0],p[1],p[2]);
        assertEquals(-.08f,h.support(inv,center,0,0,0,.08f,0),.0001f);
        assertEquals(-.105f,h.support(inv,center,-.1f,0,0,.08f,0),.0001f);
        assertEquals(-.07f,h.support(inv,center,0,0,0,.08f,.05f),.0001f);
        assertFalse(Float.isFinite(h.support(inv,center,.32f,0,0,.08f,0)));
        assertEquals(-.05f,h.support(inv,center,0,0,(float)Math.PI/2,.08f,0),.0001f);
        h.clear();
        assertFalse(Float.isFinite(h.support(inv,center,0,0,0,.08f,0)));
    }

    @Test public void raisedStrandDoesNotLiftPalmOutsideTriangle() {
        var h=new HairSurface();
        var m=new Matrix4f();
        var center=new Vector3f();
        h.vertex(m,0,.08f,0);
        h.vertex(m,.2f,.08f,0);
        h.vertex(m,0,.08f,.2f);
        h.vertex(m,0,.08f,.2f);
        assertFalse(Float.isFinite(h.support(m,center,.18f,.18f,0,.05f,0)));
        assertEquals(.08f,h.support(m,center,.04f,.04f,0,.05f,0),.0001f);
    }

    @Test public void hairCompressesGraduallyAcrossSteps() {
        var m=new Matrix4f();
        var crown=new Vector3f();
        for (int fps:new int[]{30,60,144}) {
            var h=new HairSurface();
            for (float[] p:new float[][]{{0,0},{.4f,0},{.4f,.3f},{0,.3f}})
                h.vertex(m,p[0],.1f,p[1]);
            float height=0;
            for (int i=0;i<fps;i++) {
                float next=h.cushion(m,crown,.15f,0,0,.1f,0,0,1f/fps);
                assertTrue(next>=height-.00001f && next-height<.026f);
                height=next;
            }
            assertEquals(.072f,height,.001f);
            assertEquals(.028f,h.depression(new Vector3f(.15f,.1f,.1f),crown),.001f);
            assertEquals(0,h.depression(new Vector3f(-.3f,.1f,.1f),crown),.001f);
            float down=h.cushion(m,crown,-.15f,0,0,.1f,0,0,1f/fps);
            assertTrue(down<height && down>height-.026f);
            h.release();
            assertEquals(0,h.depression(new Vector3f(.15f,.1f,.1f),crown),.001f);
        }
    }
}
