package dev.byakushiki.avatar.client;

import dev.byakushiki.client.BotLook;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import org.joml.Matrix4f;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class ExpressiveMotionTest {
    private static final MotionProfile NEUTRAL=MotionProfile.BALANCED;
    private static final IdleClips.Pose NONE=IdleClips.Pose.NONE;

    private static IdleClips.Player play(String name,MotionProfile profile) {
        var player=new IdleClips.Player(5);
        player.sample(0,null,false,profile,1);
        assertTrue(player.request(name).contains(name));
        player.sample(0,null,false,profile,1);
        return player;
    }

    @Test public void wavePassesThroughLiftWithoutStoppingAndStaysInRange() {
        for (var profile:MotionProfile.PRESETS.values()) {
            var player=play("wave",profile);
            float prev=0,peak=0;
            int swings=0;
            boolean above=false;
            for (int i=1;i<=360;i++) {
                var pose=player.sample(i*.01/profile.tempo(),null,false,profile,1);
                float roll=pose.right().roll();
                if (i==50 || i==51) assertTrue(roll-prev>1.6);
                if (roll>102 && !above) swings++;
                above=roll>102;
                peak=Math.max(peak,roll);
                assertTrue(Math.abs(roll-prev)<3.5);
                prev=roll;
            }
            assertTrue(peak>=109 && peak<=125);
            assertEquals(3,swings);
            assertEquals(0,prev,0);
        }
    }

    @Test public void eyesLeadTheNeckAndReturnToRest() {
        var player=play("listen",NEUTRAL);
        var pose=player.sample(.07,null,false,NEUTRAL,1);
        assertTrue(player.gaze.yaw()>pose.head().yaw()+5);
        player.sample(.3,"занят",false,NEUTRAL,1);
        assertEquals(IdleClips.Rotation.ZERO,player.gaze);
    }

    @Test public void waveFadesOnPickupAndBowKeepsDistance() {
        var wave=play("wave",NEUTRAL);
        wave.sample(.4,null,false,NEUTRAL,1);
        assertEquals(120,wave.sample(.8,null,false,NEUTRAL,1).right().roll(),.01);
        float half=wave.sample(.9,null,true,NEUTRAL,1).right().roll();
        assertTrue(half>40 && half<62);
        assertEquals(NONE,wave.sample(1.02,null,true,NEUTRAL,1));
        assertTrue(wave.request("wave").contains("заняты"));
        for (float room:new float[]{0,1}) {
            var bow=play("bow",NEUTRAL);
            bow.sample(.4,null,true,NEUTRAL,room);
            bow.sample(.8,null,true,NEUTRAL,room);
            var pitch=bow.sample(1.16,null,true,NEUTRAL,room).waist().pitch();
            assertEquals(room==1 ? -29 : -6.38,pitch,.01);
        }
    }

    @Test public void footfallsAlternateWithCounterRotationAndRespectHands() {
        var stride=new StrideMotion();
        stride.update(0,.9f,.7f,false,true,false);
        var a=stride.sample(NEUTRAL,false);
        stride.update(.35,.9f+(float)Math.PI/.6662f,.7f,false,true,false);
        var b=stride.sample(NEUTRAL,false);
        assertEquals(a.x(),-b.x(),.0001);
        assertEquals(a.rise(),b.rise(),.0001);
        assertEquals(a.pose().waist().yaw(),-b.pose().waist().yaw(),.0001);
        assertTrue(a.pose().waist().yaw()*a.pose().head().yaw()<0);
        assertEquals(IdleClips.Rotation.ZERO,b.pose().right());
        assertNotEquals(IdleClips.Rotation.ZERO,b.pose().left());
        assertEquals(.35*b.x(),stride.sample(NEUTRAL,true).x(),.0001);
        assertTrue(stride.legScale(1.2f)<stride.legScale(-1.2f));
        assertTrue(stride.legScale(-1.2f)<.5f);
        stride.update(30,0,0,false,true,true);
        assertSame(StrideMotion.Step.STILL,stride.sample(NEUTRAL,false));
        assertEquals(1,stride.legScale(1.2f),0);
    }

    @Test public void sameStrideAtDifferentRenderRatesAndNoMovementDuringActions() {
        var slow=new IdleMotion(42);
        var fast=new IdleMotion(42);
        for (int i=0;i<=240;i++) {
            double t=i/120.;
            fast.stride.update(t,(float)t*16,.82f,i>60,true,true);
            if (i%4!=0) continue;
            slow.stride.update(t,(float)t*16,.82f,i>60,true,true);
            var pose=slow.sample(t,0,false,null,false,true);
            assertEquals(pose,slow.sample(t,0,false,null,false,true));
            assertEquals(pose.base().waist().pitch(),fast.sample(t,0,false,null,false,true).base().waist().pitch(),.0001);
            if (i==240) assertTrue(pose.base().waist().pitch()<-7);
        }
        assertSame(IdleMotion.Pose.REST,slow.sample(2.01,0,false,"занят",false,false));
    }

    @Test public void longSpeechChangesHandsAndFollowsTheLineDeadline() {
        var reaction=new ReactionMotion();
        var line=new BotLook.Frame(0,0,0,0,0,false,0,120);
        for (int i=0;i<=120;i++) {
            double t=i*.05;
            reaction.update(t,i,line,1,0,true,true);
            var pose=reaction.apply(NONE,t,0,1);
            if (i==10) assertTrue(pose.left().pitch()>30 && pose.right().pitch()==0);
            if (i==50) assertTrue(pose.right().roll()>18 && pose.left().pitch()==0);
            if (i==87) assertTrue(pose.right().pitch()>30 && pose.left().pitch()==0);
            if (i==120) assertEquals(NONE,pose);
        }
    }

    @Test public void emotionAccentsSettleScaleAndLeaveTheOccupiedArmAlone() {
        for (String mood:new String[]{"fear","angry","happy"}) {
            float[] peaks=new float[2];
            for (int n=0;n<2;n++) {
                var style=new MovementStyle();
                for (int i=0;i<=40;i++) {
                    style.update(i*.05,NEUTRAL,mood,false,n==0?.1f:1);
                    var pose=style.apply(NONE,1,false,true);
                    assertEquals(NONE.left(),pose.left());
                    peaks[n]=Math.max(peaks[n],Math.abs(pose.waist().pitch()));
                    if (i==40) assertTrue(peaks[n]>1.4f*Math.abs(pose.waist().pitch()));
                }
            }
            assertEquals(peaks[0]*10,peaks[1],.0001);
        }
    }

    @Test public void bendOnlyTheFirstForearmUnderAnAnimatedShoulder() {
        var idle=new IdleMotion(5);
        idle.sample(0,1,false);
        idle.control("wave");
        idle.sample(0,1,false);
        idle.sample(.4,1,false);
        var pose=idle.sample(.8,1,false);
        var m=new MatrixStack();
        assertEquals(0,pose.apply(m,"rightforearm",0,0,0,0));
        int upper=pose.apply(m,"rightarm",0,0,0,0);
        var before=new Matrix4f(m.peek().getPositionMatrix());
        int lower=pose.apply(m,"rightforearm",upper,0,0,0);
        var after=new Matrix4f(m.peek().getPositionMatrix());
        assertNotEquals(before,after);
        pose.apply(m,"rightlowerarm",lower,0,0,0);
        assertEquals(after,m.peek().getPositionMatrix());
    }

    @Test public void waveRaisesTheRenderedHandAcrossModelPacks() throws Exception {
        var data=BipedEntityModel.getModelData(Dilation.NONE,0);
        var pose=new BipedEntityModel<>(data.getRoot().createPart(64,64));
        var stack=new MatrixStack();
        for (String name:new String[]{"Aria","AriaNeko","Yuki","Kagamine Rin","kasane_teto_v2","Typbon V2.0"}) {
            var rig=AvatarTest.load(name);
            var state=new AvatarState(rig,27);
            float rest=0;
            for (int i=0;i<=8;i++) {
                float t=i*.1f;
                var motion=new AvatarRenderer.Motion(t,0,false,0,0,"STANDING",false,false);
                var movement=new AvatarPhysics.Input(t,0,0,0,0,0,0,0,0,false,false);
                var out=new AvatarTest.Capture();
                AvatarRenderer.renderGeometry(rig,pose,stack,(index,glow)->out,0,0,-1,motion,state,movement);
                assertTrue(name,stack.isEmpty() && out.count>0);
                var hand=state.hands.get(Arm.RIGHT);
                assertNotNull(name,hand);
                float y=hand.getPositionMatrix().m31();
                if (i==0) {
                    rest=y;
                    assertTrue(state.idle.control("wave").contains("wave"));
                }
                if (i==8) assertTrue(name+" hand height "+(rest-y),rest-y>.25f);
            }
        }
    }

    @Test public void aBowDrivesHairWithoutTurningTheEntity() throws Exception {
        var state=new AvatarState(AvatarTest.load("AriaNeko"),5);
        float peak=0;
        for (int i=0;i<=180;i++) {
            float t=i/60f;
            if (i==1) state.idle.control("bow");
            var frame=state.rig.lua().frame("STANDING",Map.of(),t);
            state.mixer.mix(state,frame,new AvatarRenderer.Motion(t,0,false,0,0,"STANDING",false,false));
            var still=new AvatarPhysics.Input(t,0,0,0,0,0,0,0,0,false,false);
            state.applyPhysics(frame,still);
            for (var part:frame.parts.entrySet()) {
                if (part.getKey().endsWith(".back_hair") && part.getValue().offset!=null)
                    peak=Math.max(peak,Math.abs(part.getValue().offset.x()));
            }
        }
        assertTrue("hair displacement "+peak,peak>1);
    }
}
