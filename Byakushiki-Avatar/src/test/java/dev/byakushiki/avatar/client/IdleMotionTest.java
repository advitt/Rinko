package dev.byakushiki.avatar.client;

import net.minecraft.client.util.math.MatrixStack;
import dev.byakushiki.avatar.client.model.BedrockModelData;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.util.Arm;
import org.joml.Matrix4f;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class IdleMotionTest {
    @Test public void gesturesHaveDistinctPosesAndYieldToActions() {
        var idle=new IdleMotion(12);
        float turn=0,bend=0,stretch=0;
        for (int i=0;i<15*60;i++) {
            double t=i/60.;
            if (i==1) idle.control("look");
            if (i==300) idle.control("peek");
            if (i==600) idle.control("stretch");
            var pose=idle.sample(t,1,true,true).gesture();
            turn=Math.max(turn,Math.abs(pose.head().yaw()));
            bend=Math.max(bend,-pose.waist().pitch());
            stretch=Math.max(stretch,Math.max(-pose.left().roll(),pose.right().roll()));
            if (stretch>70) {
                var fading=idle.sample(t+.1,1,true,false).gesture();
                assertTrue(Math.max(-fading.left().roll(),fading.right().roll())<50);
                assertEquals(IdleClips.Pose.NONE,idle.sample(t+.22,1,true,false).gesture());
                assertEquals(IdleClips.Pose.NONE,idle.sample(t+.25,1,true,true).gesture());
                break;
            }
        }
        assertTrue(turn>16 && bend>12 && stretch>70);
    }

    @Test public void eightDifferentGesturesWithRealPauses() {
        var idle=new IdleMotion(15);
        var seen=new java.util.HashSet<String>();
        String previous="";
        double ended=-1;
        boolean playing=false;
        int starts=0;
        for (int i=0;i<300*30;i++) {
            double time=i/30.;
            var pose=idle.sample(time,1,false);
            boolean active=pose.gesture()!=IdleClips.Pose.NONE;
            if (active && !playing) {
                if (ended<0) assertTrue(time>=4 && time<8.04);
                else assertTrue(time-ended>=8.96 && time-ended<18.04);
                String name=idle.control(null);
                assertNotEquals(previous,name);
                assertTrue(seen.add(name));
                assertFalse(name.endsWith("wave") || name.endsWith("bow"));
                if (seen.size()==8) seen.clear();
                previous=name;
                starts++;
            }
            if (!active && playing) ended=time;
            playing=active;
        }
        assertTrue(starts>=12);
    }

    @Test public void quietPoseYieldsToTurningAndRecovers() {
        var still=new IdleMotion(27);
        var moving=new IdleMotion(27);
        for (int i=0;i<=180;i++) {
            double t=i/60.;
            float yaw=(float)Math.IEEEremainder(170+Math.min(i,60)*2,360);
            moving.turning(t,yaw,yaw);
            var a=still.sample(t,1,false);
            var b=moving.sample(t,1,false);
            assertEquals(0,b.base().head().yaw(),0);
            assertEquals(a.rise(),b.rise(),0);
            assertSame(IdleClips.Pose.NONE,b.gesture());
            if (i==60 || i==180) {
                float pitch=a.base().left().pitch();
                assertTrue(Math.abs(pitch)>.01);
                float ratio=b.base().left().pitch()/pitch;
                if (i==60) assertTrue(ratio<.15);
                else assertTrue(ratio>.95);
            }
        }
    }

    @Test public void activeActionSuppressesGesturesButKeepsBreathing() {
        var idle=new IdleMotion(12);
        for (int i=0;i<600;i++) {
            var pose=idle.sample(i*.05,1,true,false);
            assertNotSame(IdleMotion.Pose.REST,pose);
            assertSame(IdleClips.Pose.NONE,pose.gesture());
        }
    }

    @Test public void ariaWithItemAndResidualMovementStillPlays() throws Exception {
        var rig=AvatarTest.load("Aria");
        var state=new AvatarState(rig,12);
        var equipment=new FiguraLua.Equipment(new FiguraLua.Item("minecraft:torch","NONE",false),
                FiguraLua.Equipment.NONE.off(),false,false,false);
        int starts=0;
        boolean moving=false;
        for (int i=0;i<1800;i++) {
            float t=i/30f;
            var frame=rig.lua().frame("STANDING",Map.of(),t,equipment);
            state.mixer.mix(state,frame,new AvatarRenderer.Motion(t,i%3==0?.15f:0,true,0,0,"STANDING",false,false));
            boolean active=frame.idle.gesture()!=IdleClips.Pose.NONE;
            if (active && !moving) {
                if (starts==0) assertTrue(t>=4 && t<=8.04);
                // The torch remains in the right hand even during a mirrored stretch.
                var grip=frame.idle.gesture().right();
                assertEquals(-.65f*frame.idle.gesture().waist().pitch(),grip.pitch(),.0001);
                starts++;
            }
            moving=active;
        }
        assertTrue(state.idle.control(null),starts>=3);
    }

    @Test public void manualStretchAndStatusRespectBusyHands() {
        var idle=new IdleMotion(27);
        idle.sample(0,1,true,null,false);
        assertTrue(idle.control(null).contains("через"));
        assertTrue(idle.control("stretch").contains("stretch"));
        for (int i=1;i<=35;i++) idle.sample(i*.05,1,true,null,false);
        assertTrue(idle.sample(1.8,1,true,null,false).gesture().right().roll()>110);
        assertTrue(idle.control(null).contains("выполняется stretch"));
        idle.sample(1.85,0,true,"взаимодействие",false);
        assertTrue(idle.control("look").contains("взаимодействие"));
    }

    @Test public void smallMotionsAreContinuous() {
        var idle=new IdleMotion(27);
        var prev=idle.sample(0,1,true,false);
        for (int i=1;i<7200;i++) {
            var next=idle.sample(i/120.,1,true,false);
            assertTrue(Math.abs(next.yaw()-prev.yaw())<.015);
            assertTrue(Math.abs(next.pitch()-prev.pitch())<.016);
            assertTrue(Math.abs(next.x()-prev.x())<.0031);
            prev=next;
        }
    }

    @Test public void sameMinuteAtDifferentFrameRates() {
        var slow=new IdleMotion(47);
        var fast=new IdleMotion(47);
        var other=new IdleMotion(48);
        int different=0, pauses=0, shifts=0;
        float previous=0;
        for (int i=0;i<=60*120;i++) {
            double t=i/120.0;
            var pose=fast.sample(t,1,false);
            if (i%6!=0) continue;
            assertEquals(pose,slow.sample(t,1,false));
            assertEquals(pose,slow.sample(t,1,false));
            if (Math.abs(other.sample(t,1,false).rise()-pose.rise())>.025) different++;
            if (previous==pose.x()) pauses++; else shifts++;
            previous=pose.x();
            assertTrue(Math.abs(pose.x())<=.341 && Math.abs(pose.rise())<=.106);
        }
        assertTrue(different>300 && pauses>shifts && shifts>100);
    }

    @Test public void blendsOutThenRecoversAndResetsOnTimeJump() {
        var idle=new IdleMotion(91);
        var reference=new IdleMotion(91);
        idle.sample(0,1,false);
        var mid=idle.sample(.09,0,false);
        assertEquals(reference.sample(.09,1,false).rise()*.5,mid.rise(),1e-6);
        assertSame(IdleMotion.Pose.REST,idle.sample(.2,0,false));
        assertEquals(reference.sample(.7,1,false),idle.sample(.7,1,false));
        assertSame(IdleMotion.Pose.REST,idle.sample(20,0,false));
        assertEquals(reference.sample(0,1,false),idle.sample(0,1,false));
    }

    @Test public void shortBlinksSometimesRepeatAndLongSequencesFinish() {
        var idle=new IdleMotion(19);
        for (float length:new float[]{.25f,1.52f,5.5f}) {
            int doubles=0, starts=0, last=-9999;
            float previous=-1;
            for (int i=0;i<60000;i++) {
                float t=idle.blink(i*.01,length);
                if (t>=0 && previous<0) {
                    if (i-last<100) doubles++;
                    last=i;
                    starts++;
                }
                if (previous>=0 && t<0) assertTrue(previous>=length-.011);
                if (previous>=0 && t>=0) assertTrue(t>previous);
                previous=t;
            }
            assertTrue(starts>70);
            if (length<.4) assertTrue(doubles>0 && doubles<starts/4);
            else assertEquals(0,doubles);
        }
    }

    @Test public void nestedTorsoMovesOnceAndFeetRemainPlanted() {
        var m=new MatrixStack();
        var pose=new IdleMotion(12).sample(4,1,false);
        int parent=pose.apply(m,"upperbody",0,0,0,0);
        var first=new Matrix4f(m.peek().getPositionMatrix());
        assertFalse(first.equals(new Matrix4f()));
        pose.apply(m,"body",parent,0,0,0);
        assertEquals(first,m.peek().getPositionMatrix());
        pose.apply(m,"head",parent,0,0,0);
        assertNotEquals(first,m.peek().getPositionMatrix());
        var foot=new MatrixStack();
        pose.apply(foot,"leftleg",0,0,0,0);
        assertEquals(new Matrix4f(),foot.peek().getPositionMatrix());
    }

    @Test public void mixerRespectsActionsAndLua() throws Exception {
        var state=new AvatarState(AvatarTest.load("Aria"),34);
        for (int i=0;i<7;i++) {
            var frame=new FiguraLua.Frame("model","STANDING",Map.of());
            if (i==1) frame.heldArm=Arm.LEFT;
            if (i==2) frame.interaction=new InteractionPose(90,"happy",null);
            if (i==3) frame.playback=new AvatarState.Playback("idle_1",.1f,1);
            if (i==4) {
                var control=new FiguraLua.Animation();
                control.playing=true;
                frame.animations.put("model.blink",control);
            }
            state.mixer.inputs("",i==5,i==6,false,false);
            state.mixer.mix(state,frame,new AvatarRenderer.Motion(i,0,false,0,0,"STANDING",false,false));
            if (i==0 || i==4) assertEquals(new IdleMotion(34).sample(i,1,true),frame.idle);
            else assertSame(IdleMotion.Pose.REST,frame.idle);
            if (i==4) assertTrue(frame.layers.get("blink").respectLoop());
        }
    }

    @Test public void actualModelsDesynchroniseAndConvergeWhenWalking() throws Exception {
        var data=BipedEntityModel.getModelData(Dilation.NONE,0);
        var pose=new BipedEntityModel<>(data.getRoot().createPart(64,64));
        for (String id:new String[]{"Aria","AriaNeko","Yuki","Kagamine Rin","kasane_teto_v2","Typbon V2.0"}) {
            var rig=AvatarTest.load(id);
            var a=new AvatarState(rig,27);
            var b=new AvatarState(rig,88);
            var m=new MatrixStack();
            var out=new AvatarTest.Capture();
            for (int i=0;i<6;i++) {
                var motion=new AvatarRenderer.Motion(2+i*.05f,i==0?0:1,false,0,0,"STANDING",false,false);
                for (var state:new AvatarState[]{a,b}) {
                    AvatarRenderer.renderGeometry(rig,pose,m,(index,glow)->out,0,0,-1,motion,state);
                    assertTrue(m.isEmpty());
                }
                var left=a.hands.get(Arm.LEFT).getPositionMatrix();
                var other=b.hands.get(Arm.LEFT).getPositionMatrix();
                if (i==0) assertNotEquals(id,left,other);
                if (i==5) assertEquals(id,left,other);
            }
        }
    }

    @Test public void siyaMovesUpperBodyButNeitherLeg() throws Exception {
        var path=Path.of("../Nukegara/siya.geo.json");
        org.junit.Assume.assumeTrue(Files.isRegularFile(path));
        var geometry=BedrockModelData.parseGeometry(Files.readString(path));
        var pose=new IdleMotion(51).sample(3,1,true);
        for (String name:new String[]{"LeftLeg","RightLeg","LeftArm","RightArm","Head","RightEyeDot"}) {
            var chain=new ArrayDeque<String>();
            assertNotNull(geometry.bonesByName.get(name));
            for (var bone=geometry.bonesByName.get(name);bone!=null;bone=bone.parent)
                chain.push(HandAnchors.key(bone.name));
            var m=new MatrixStack();
            int flags=0;
            for (var key:chain) flags=pose.apply(m,key,flags,0,0,0);
            assertEquals(name,name.endsWith("Leg"),new Matrix4f().equals(m.peek().getPositionMatrix()));
        }
    }
}
