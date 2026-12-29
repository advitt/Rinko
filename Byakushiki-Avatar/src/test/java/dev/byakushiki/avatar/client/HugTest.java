package dev.byakushiki.avatar.client;

import java.util.List;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.Test;
import static org.junit.Assert.*;

public class HugTest {
    private static final Vec3d FORWARD=new Vec3d(0,0,1);
    private static final Vec3d RIGHT=HandMotion.right(0);
    private static HugMotion.Pose frame(double t,double cancel,HugMotion.Size m) {
        return HugMotion.sample(t,cancel,m,1.62,2.6,MotionProfile.BALANCED);
    }
    private static HugMotion.Pose frame(double t,double cancel,HugMotion.Size size,HugMotion.Variant variant) {
        return HugMotion.sample(t,cancel,size,1.62,2.6,MotionProfile.BALANCED,variant);
    }
    private static void atRest(HugMotion.Pose p) {
        for(double value:new double[]{p.weight(),p.near(),p.wrap(),p.follow(),p.squeeze(),p.blink(),p.pitch(),
                p.yaw(),p.roll(),p.lean(),p.breath(),p.first(),p.second(),p.give(),p.track(),p.eye(),p.rise(),
                p.fold(1),p.fold(-1),p.shoulder(1),p.shoulder(-1),p.bend(),p.turn(),p.pat(),p.sway()})
            assertEquals(0,value,1e-6);
    }
    @Test public void randomHugsUseAllThreePosesWithoutImmediateRepeats() {
        var random=new java.util.Random(42);
        var seen=java.util.EnumSet.noneOf(HugMotion.Variant.class);
        HugMotion.Variant last=null;
        for(int i=0;i<100;i++) {
            var next=HugMotion.Variant.next(last,random);
            assertNotEquals(last,next);
            seen.add(next);
            last=next;
        }
        assertEquals(java.util.EnumSet.allOf(HugMotion.Variant.class),seen);
    }

    @Test public void beatsAreStaggeredAndReturnToNeutral() {
        var m=HugMotion.Size.DEFAULT;
        atRest(frame(0,-1,m));
        assertTrue(frame(1,-1,m).arm(1)>frame(1,-1,m).arm(-1));
        assertTrue(frame(1,-1,m).wrap()>frame(1,-1,m).first());
        assertTrue(frame(1.45,-1,m).first()>frame(1.45,-1,m).second());
        assertEquals(0,frame(1.95,-1,m).blink(),0);
        assertEquals(1,frame(3.8,-1,m).squeeze(),0);
        assertEquals(1,frame(5.5,-1,m).lean(),0);
        assertEquals(0,frame(6.6,-1,m).blink(),0);
        assertTrue(frame(6.9,-1,m).first()>frame(6.9,-1,m).second());
        assertTrue(frame(7.5,-1,m).arm(1)>frame(7.5,-1,m).arm(-1));
        atRest(frame(HugMotion.END,-1,m));
    }

    @Test public void interruptionIsContinuousAtEveryBeat() {
        var m=HugMotion.Size.DEFAULT;
        for(var variant:HugMotion.Variant.values()) {
            atRest(frame(0,-1,m,variant));
            atRest(frame(HugMotion.END,-1,m,variant));
            for(double t=0;t<HugMotion.END;t+=.037) {
                assertEquals(frame(t,-1,m,variant),frame(t,t,m,variant));
                atRest(frame(t+HugMotion.CANCEL,t,m,variant));
            }
        }
        var leaving=frame(4.36,4,m);
        assertTrue(leaving.squeeze()<leaving.first());
        assertTrue(leaving.first()<leaving.weight());
    }

    @Test public void settleIntoTheEmbracePatTwiceAndNodOnRelease() {
        for (var variant:HugMotion.Variant.values()) {
            var m=HugMotion.Size.DEFAULT;
            assertTrue(frame(4.32,-1,m,variant).pat()>.96);
            assertTrue(frame(5.19,-1,m,variant).squeeze()>frame(4.71,-1,m,variant).squeeze());
            assertEquals(0,frame(4.62,-1,m,variant).pat(),.001);
            assertTrue(frame(4.91,-1,m,variant).pat()>.6);
            assertTrue(frame(3.42,-1,m,variant).sway()<0);
            assertTrue(frame(4.50,-1,m,variant).sway()>0);
            assertTrue(frame(7.26,-1,m,variant).pitch()<-4);
            assertEquals(0,frame(7.26,-1,m,variant).pat(),0);
        }
    }

    @Test public void shouldersLeadTheWrapAndRelaxAfterContact() {
        var m=HugMotion.Size.DEFAULT;
        for(var variant:HugMotion.Variant.values()) {
            var open=frame(1.7,-1,m,variant);
            var closing=frame(2,-1,m,variant);
            var hold=frame(4,-1,m,variant);
            assertTrue(open.shoulder(1)>0);
            assertTrue(closing.fold(1)>closing.fold(-1));
            assertTrue(hold.bend()>open.bend());
            assertTrue(hold.turn()>closing.turn());
            assertEquals(1,hold.fold(-1),1e-6);
            assertTrue(frame(4.48,4,m,variant).fold(1)<.25);
        }
    }

    @Test public void lowerArmsWaitForClearanceAndWithdrawEarlier() {
        var m=HugMotion.Size.DEFAULT;
        var low=HugMotion.Variant.WAIST;
        var high=HugMotion.Variant.SHOULDERS;
        for(double t:new double[]{1.2,7.36}) {
            var waist=frame(t,-1,m,low);
            var shoulders=frame(t,-1,m,high);
            assertTrue(waist.first()<shoulders.first());
            assertTrue(waist.second()<shoulders.second());
            assertTrue(waist.wrap()>shoulders.wrap());
            assertTrue(waist.follow()>shoulders.follow());
        }
    }

    @Test public void bothHandsLandOnTheChosenSideOfThePartnersArms() {
        for(float yaw:new float[]{0,48,-135}) for(double scale:new double[]{.65,1,1.28}) {
            var forward=Vec3d.fromPolar(0,yaw);
            var right=HandMotion.right(yaw);
            var center=forward.multiply(.58).add(0,-1.62,0);
            var rig=new HugRig();
            var stack=new MatrixStack();
            rig.begin(stack,frame(0,-1,HugMotion.Size.DEFAULT),center,forward,true);
            stack.push();
            var head=center.add(0,1.62*scale,0);
            stack.translate(head.x,head.y,head.z);
            stack.scale((float)scale/16,(float)scale/16,(float)scale/16);
            rig.bone(stack,"head",0,-3,0,null,null,0);
            stack.pop();
            var row=center.add(0,1.39*scale,0);
            for(int sign:new int[]{-1,1}) {
                stack.push();
                var joint=row.add(right.multiply(sign*.31*scale));
                stack.translate(joint.x,joint.y,joint.z);
                stack.scale((float)scale/16,(float)scale/16,(float)scale/16);
                rig.bone(stack,sign>0?"leftarm":"rightarm",0,0,0,null,null,0);
                stack.pop();
            }
            rig.finish();
            for(var variant:HugMotion.Variant.values()) {
                rig.begin(stack,frame(4,-1,rig.size(),variant),center,forward,false);
                for(int sign:new int[]{-1,1}) {
                    var palm=rig.hand(sign).subtract(row);
                    assertTrue(sign*palm.dotProduct(right)>0);
                    if(variant==HugMotion.Variant.WAIST) assertEquals(-.3*1.39*scale,palm.y,.06);
                    else if(variant==HugMotion.Variant.SHOULDERS) assertTrue(palm.y>.06);
                    else assertTrue(palm.y*sign<0);
                }
            }
        }
    }

    @Test public void closedEyesUseTheBlinkBeforeTheLongIdlePartOfTheLoop() {
        var open=new Rig.Point(0,0,0);
        var shut=new Rig.Point(0,0,-.2f);
        var blink=new PoseTrack("position",5.5f,PoseTrack.Clip.BLINK,List.of(
                new PoseTrack.Key(0,open,"linear",null,null,null,null),
                new PoseTrack.Key(.04f,shut,"linear",null,null,null,null),
                new PoseTrack.Key(.16f,shut,"linear",null,null,null,null),
                new PoseTrack.Key(.2f,open,"linear",null,null,null,null),
                new PoseTrack.Key(5.5f,open,"linear",null,null,null,null)),"blink","loop");
        assertEquals(shut,blink.sample(blink.closedTime()));
        assertEquals(open,blink.sample(blink.duration()/2));
    }

    @Test public void closePartnersDoNotBackUpOrMarchInPlace() {
        var size=HugMotion.Size.DEFAULT;
        var start=FORWARD.multiply(.72);
        for(var style:MotionProfile.PRESETS.values()) {
            double previous=start.z;
            for(int i=0;i<165;i++) {
                var p=HugMotion.sample(i/60d,-1,size,1.62,start.z,style);
                var gap=start.subtract(p.camera(Vec3d.ZERO,Vec3d.ZERO,start,FORWARD,RIGHT));
                assertTrue(gap.z<=previous+.0001);
                previous=gap.z;
            }
        }
    }

    @Test public void bentArmsReachDifferentHeightsWithoutStretchingOrCrossing() {
        for(var variant:HugMotion.Variant.values()) checkPartnerArms(variant);
    }

    private static void checkPartnerArms(HugMotion.Variant variant) {
        var pose=frame(4,-1,HugMotion.Size.DEFAULT,variant);
        for(float yaw:new float[]{0,48,90,178,-135}) for(int sign:new int[]{-1,1}) {
            var forward=Vec3d.fromPolar(0,yaw);
            var outside=HandMotion.right(yaw).multiply(sign);
            var shoulder=forward.multiply(.49).add(outside.multiply(.25)).add(0,-.27,0);
            var stack=new MatrixStack();
            var rig=new HugRig();
            rig.begin(stack,pose,Vec3d.ZERO,forward,false);
            stack.translate(shoulder.x,shoulder.y,shoulder.z);
            stack.scale(.0625f,.0625f,.0625f);
            String side=sign>0?"left":"right";
            rig.bone(stack,side+"arm",0,0,0,new Vector3f(0,-12,0),null,5);
            shoulder=point(stack);
            stack.translate(0,-5,0);
            var elbow=point(stack);
            rig.bone(stack,side+"forearm",0,0,0,null,null,0);
            stack.translate(0,-7,0);
            var wrist=point(stack);
            assertEquals(5/16d,elbow.distanceTo(shoulder),1e-5);
            assertEquals(7/16d,elbow.distanceTo(wrist),1e-5);
            assertTrue(elbow.dotProduct(outside)>wrist.dotProduct(outside));
            assertTrue(elbow.y<shoulder.y);
            assertEquals(.33,wrist.dotProduct(outside),.001);
            assertEquals(-.04,wrist.dotProduct(forward),.001);
            switch(variant) {
                case CLASSIC -> assertEquals(sign>0?-.175:-.49,wrist.y,.01);
                case WAIST -> assertTrue(wrist.y>-.16);
                case SHOULDERS -> assertTrue(wrist.y<-.56);
            }
        }
    }

    private static Vec3d point(MatrixStack stack) {
        var p=stack.peek().getPositionMatrix().getTranslation(new Vector3f());
        return new Vec3d(p.x,p.y,p.z);
    }

    @Test public void firstPersonSleevesStayWithinReachDuringApproach() {
        for(var variant:HugMotion.Variant.values()) checkPlayerArms(variant);
    }

    private static void checkPlayerArms(HugMotion.Variant variant) {
        var surface=new ContactSurface();
        for(int sign:new int[]{-1,1}) for(float yaw:new float[]{0,90,-147}) {
            var hand=new ContactHand();
            var forward=Vec3d.fromPolar(0,yaw);
            var right=HandMotion.right(yaw);
            Vec3d previous=null;
            for(int i=0;i<=180;i++) {
                var p=frame(i/60d,-1,HugMotion.Size.DEFAULT,variant);
                var partner=forward.multiply(2.6);
                var body=partner.subtract(p.camera(Vec3d.ZERO,Vec3d.ZERO,partner,forward,right));
                var target=body.add(right.multiply(sign*.31)).add(0,-.34,0);
                var arm=hand.solve(target,yaw,0,sign,1f/60,surface,false,p);
                assertTrue(arm.length()<=1.15);
                assertTrue(arm.rotation().isFinite());
                if(previous!=null) assertTrue(previous.distanceTo(arm.tip())<.055);
                previous=arm.tip();
                if(i==180) assertTrue(target.distanceTo(arm.tip())<.012);
            }
        }
    }

    @Test public void stagedDistanceAndEyeAdaptToEachRig() {
        for(double h:new double[]{.83,1.3,1.6,2.1}) for(double radius:new double[]{.16,.22,.33,.41}) {
            var m=new HugMotion.Size(h,radius,h-.28,.24,.53);
            var prior=frame(0,-1,m);
            for(int i=1;i<=520;i++) {
                var p=frame(i/60d,-1,m);
                var bot=FORWARD.multiply(2.6);
                var eye=p.camera(Vec3d.ZERO,Vec3d.ZERO,bot,FORWARD,RIGHT);
                assertTrue(bot.z-eye.z>radius+.22);
                assertTrue(eye.distanceTo(prior.camera(Vec3d.ZERO,Vec3d.ZERO,bot,FORWARD,RIGHT))<.055);
                assertTrue(Math.abs(p.eye()-prior.eye())<.015);
                assertTrue(Math.abs(p.yaw()-prior.yaw())<1.6);
                prior=p;
            }
        }
        var tall=new HugMotion.Size(2,.31,1.65,.32,.71);
        var shortRig=new HugMotion.Size(1.15,.18,.94,.18,.44);
        assertTrue(frame(4,-1,tall).ahead()>frame(4,-1,shortRig).ahead());
        assertTrue(frame(4,-1,tall).eye()>frame(4,-1,shortRig).eye());
    }

    @Test public void rotatedClassicAndSlimSleevesStopBeforeTheMesh() {
        var surface=new ContactSurface();
        var m=new Matrix4f().translate(0,0,.7f);
        surface.vertex(m,0,-1,-1,0); surface.vertex(m,1,1,-1,0);
        surface.vertex(m,2,1,1,0); surface.vertex(m,3,-1,1,0);
        for(var variant:HugMotion.Variant.values()) for(int sign:new int[]{1,-1}) for(boolean slim:new boolean[]{false,true}) {
            var hand=new ContactHand();
            var touch=hand.solve(FORWARD,0,0,sign,.016f,surface,slim,frame(4,-1,HugMotion.Size.DEFAULT,variant));
            var x=touch.rotation().transform(new Vector3f((slim?1.64f:2.14f)*touch.width()/16,0,0));
            var z=touch.rotation().transform(new Vector3f(0,0,2.14f*touch.width()/16));
            assertEquals(.7,touch.tip().z+Math.abs(x.z)+Math.abs(z.z),.0031);
        }
    }
}
