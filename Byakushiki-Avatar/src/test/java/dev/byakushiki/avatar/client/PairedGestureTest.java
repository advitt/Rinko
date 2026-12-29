package dev.byakushiki.avatar.client;

import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class PairedGestureTest {
    private static HugMotion.Pose five(double seconds,double cancel,int side) {
        return HighFiveMotion.sample(seconds,cancel,HugMotion.Size.DEFAULT,1.62,2,side,MotionProfile.BALANCED);
    }

    @Test public void bothGesturesLeaveTheLegsAloneAndReturnToTheLiveCamera() {
        var feet=new Vec3d(6.1,77,-18.9);
        var source=feet.add(0,1.62,0);
        for (float yaw:new float[]{0,90,-165}) {
            var forward=Vec3d.fromPolar(0,yaw);
            var right=HandMotion.right(yaw);
            var partner=feet.add(forward.multiply(4)).add(0,.2,0);
            var rig=new HugRig();
            for (int i=0;i<=90;i++) {
                double t=i*.1;
                for (var p:new HugMotion.Pose[]{
                        HugMotion.sample(t,-1,HugMotion.Size.DEFAULT,1.62,4,MotionProfile.BALANCED),
                        HighFiveMotion.sample(t,-1,HugMotion.Size.DEFAULT,1.62,4,1,MotionProfile.BALANCED),
                        five(t,t>.75 ? .75 : -1,1)}) {
                    var camera=p.camera(source,feet,partner,forward,right);
                    if (i==0 || i==90) assertEquals(0,camera.distanceTo(source),1e-6);
                    if (i==40 && p.five()==null)
                        assertEquals(.51,partner.subtract(camera).dotProduct(forward),.05);
                    var m=new MatrixStack();
                    rig.begin(m,p,partner.subtract(camera),forward,false);
                    for (String leg:new String[]{"leftleg","rightleg"}) {
                        rig.bone(m,leg,0,12,0,null,null,0);
                        assertEquals(new org.joml.Matrix4f(),m.peek().getPositionMatrix());
                    }
                }
            }
        }
        assertEquals(HighFiveMotion.CONTACT,HighFiveMotion.clock(HighFiveMotion.CONTACT+.68,4),1e-6);
        assertEquals(HighFiveMotion.END,HighFiveMotion.clock(HighFiveMotion.END+1.36,4),1e-6);
    }

    @Test public void onePalmLeadsAndReboundsOnEitherSide() {
        for (int side:new int[]{1,-1}) {
            var raise=five(.45,-1,side);
            var hit=five(HighFiveMotion.CONTACT,-1,side);
            var back=five(1.15,-1,side);
            assertTrue(raise.arm(side)>raise.playerArm(side));
            assertEquals(1,hit.arm(side),0);
            assertEquals(1,hit.playerArm(side),0);
            assertEquals(0,hit.playerArm(-side),0);
            assertEquals(1,hit.five().strike(),0);
            assertTrue(back.five().strike()<.45 && back.five().recoil()>.95);
            assertEquals(0,five(HighFiveMotion.END,-1,side).track(),0);
        }
    }

    @Test public void cancellationDoesNotSkipAheadToTheClapOrLeaveACameraOffset() {
        for (int side:new int[]{1,-1}) for (double time=0;time<HighFiveMotion.END;time+=.027) {
            assertEquals(five(time,-1,side),five(time,time,side));
            var p=five(time+HighFiveMotion.CANCEL,time,side);
            for (double value:new double[]{p.track(),p.arm(side),p.playerArm(side),p.blink(),
                    p.turn(),p.eye(),p.rise(),p.weight(),p.five().strike(),p.five().recoil()})
                assertEquals(0,value,.00001);
        }
    }

    @Test public void renderedPalmMeetsPlayerAtDifferentAnglesAndSizes() {
        for (int sign:new int[]{1,-1}) for (float yaw:new float[]{0,79,-165})
            for (float length:new float[]{.42f,.63f,.83f}) for (boolean slim:new boolean[]{false,true}) {
                var pose=HighFiveMotion.sample(HighFiveMotion.CONTACT,-1,
                        new HugMotion.Size(1.62,.25,1.39,.27,length),1.62,2,sign,MotionProfile.BALANCED);
                var forward=Vec3d.fromPolar(0,yaw);
                var right=HandMotion.right(yaw);
                var partner=forward.multiply(2);
                var center=partner.subtract(pose.camera(new Vec3d(0,1.62,0),Vec3d.ZERO,partner,forward,right));
                var shoulder=center.add(right.multiply(.27*sign)).add(0,1.39,0);
                var rig=new HugRig();
                var m=new MatrixStack();
                rig.begin(m,pose,center,forward,false);
                m.translate(shoulder.x,shoulder.y,shoulder.z);
                m.scale(.0625f,.0625f,.0625f);
                rig.bone(m,sign>0?"leftarm":"rightarm",0,0,0,new Vector3f(0,-length*16,0),null,0);
                var actual=m.peek().getPositionMatrix().transformPosition(0,-length*16,0,new Vector3f());
                var tip=new Vec3d(actual.x,actual.y,actual.z);
                assertTrue(tip.dotProduct(right)*sign>.32);
                assertEquals(0,tip.distanceTo(rig.hand(sign)),.0001);
                var hand=new ContactHand().solve(rig.hand(sign),yaw,0,sign,.016f,new ContactSurface(),slim,pose);
                assertTrue(hand.rotation().isFinite());
                assertEquals(.003,hand.tip().distanceTo(tip),.0001);
            }
    }

    @Test public void aHeldItemMirrorsManualGesturesWithoutReplacingEquipment() throws Exception {
        var rig=AvatarTest.load("Aria");
        var torch=new FiguraLua.Item("minecraft:torch","NONE",false);
        for (boolean leftHanded:new boolean[]{false,true}) for (boolean off:new boolean[]{false,true}) {
            var equipment=new FiguraLua.Equipment(off ? FiguraLua.Equipment.EMPTY : torch,
                    off ? new FiguraLua.Item("minecraft:torch","NONE",true) : FiguraLua.Equipment.NONE.off(),
                    false,false,leftHanded);
            var state=new AvatarState(rig,12);
            for (int i=0;i<=9;i++) {
                float t=i*.1f;
                var frame=rig.lua().frame("STANDING",Map.of(),t,equipment);
                state.mixer.mix(state,frame,new AvatarRenderer.Motion(t,0,false,0,0,"STANDING",false,false));
                assertSame(equipment,frame.equipment);
                if (i==0) assertTrue(state.idle.control("wave").contains("wave"));
                if (i==9) {
                    boolean leftBusy=leftHanded!=off;
                    assertEquals(leftBusy,frame.leftBusy);
                    assertEquals(!leftBusy,frame.rightBusy);
                    var base=frame.idle.base();
                    var carrying=leftBusy ? base.left() : base.right();
                    assertTrue(carrying.pitch()>9 && carrying.pitch()<15);
                    assertTrue(leftBusy ? carrying.yaw()>9 : carrying.yaw()<-9);
                    var pose=frame.idle.gesture();
                    var free=leftBusy ? pose.right() : pose.left();
                    var grip=leftBusy ? pose.left() : pose.right();
                    assertTrue(Math.abs(free.roll())>110);
                    assertTrue(Math.abs(grip.roll())<6 && Math.abs(grip.pitch())<5);
                }
            }
        }
    }

    @Test public void bothHandsCanCarryDuringABowAndReturnToFreeGestures() {
        var player=new IdleClips.Player(50);
        var profile=MotionProfile.BALANCED;
        var full=IdleClips.Hands.FULL;
        player.sample(0,null,full,profile,1);
        assertTrue(player.request("wave").contains("заняты"));
        assertTrue(player.request("bow").contains("bow"));
        for(int i=1;i<=16;i++) {
            var pose=player.sample(i*.1,null,full,profile,1);
            assertEquals(pose.left().pitch(),pose.right().pitch(),0);
            assertEquals(pose.left().yaw(),pose.right().yaw(),0);
            assertEquals(pose.left().roll(),pose.right().roll(),0);
            if (i==13) {
                assertTrue(pose.waist().pitch()<-27);
                assertTrue(Math.abs(pose.waist().pitch()+pose.right().pitch())<12);
            }
        }
        player.sample(1.7,null,IdleClips.Hands.EMPTY,profile,1);
        assertTrue(player.request("wave").contains("wave"));
    }
}
