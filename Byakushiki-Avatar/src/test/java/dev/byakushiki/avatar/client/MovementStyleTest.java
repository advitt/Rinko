package dev.byakushiki.avatar.client;

import dev.tungstenbot.client.BotLook;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import org.junit.Test;
import static org.junit.Assert.*;

public class MovementStyleTest {
    private static final IdleClips.Pose REST=IdleClips.Pose.NONE;

    @Test public void speechContinuesDuringFearAndPostureRecovers() {
        for (var profile:MotionProfile.PRESETS.values()) {
            var style=new MovementStyle();
            style.update(0,profile,"neutral",false);
            var before=style.apply(REST,1);
            style.preview("fear",0);
            var reaction=new ReactionMotion();
            reaction.profile=profile;
            for(int i=0;i<=140;i++) {
                double t=i*.05;
                var emotion=style.update(t,profile,"neutral",false);
                reaction.update(t,i,new BotLook.Frame(0,0,0,0,0,false,0,60),0,0,true,true);
                if(i==10) {
                    var fear=style.apply(REST,1);
                    assertEquals("fear",emotion);
                    assertTrue(fear.waist().pitch()>before.waist().pitch()+4);
                    assertTrue(style.apply(reaction.apply(REST,t,1),1).left().pitch()>fear.left().pitch()+20);
                }
                if(i>=80) assertEquals("neutral",emotion);
            }
            assertEquals(before.waist().pitch(),style.apply(REST,1).waist().pitch(),.001);
        }
    }

    @Test public void profilesChangeContactAndGestures() {
        var calm=MotionProfile.PRESETS.get("calm");
        var lively=MotionProfile.PRESETS.get("energetic");
        assertTrue(calm.pause()>lively.pause());
        assertTrue(calm.amplitude()<lively.amplitude());
        for(var p:MotionProfile.PRESETS.values()) {
            var style=new MovementStyle();
            for(int i=0;i<=40;i++) style.update(.05*i,p,"neutral",true);
            assertEquals(p.equals(MotionProfile.PRESETS.get("shy")),Math.abs(style.gaze())>.1);
        }
    }

    @Test public void closeGesturesKeepHandsMovingWithoutLeaningForward() {
        var player=new IdleClips.Player(27);
        boolean moved=false;
        for(int i=0;i<2400;i++) {
            var pose=player.sample(i*.05,null,false,MotionProfile.BALANCED,0);
            assertTrue(pose.waist().pitch()>=0);
            moved|=Math.abs(pose.left().pitch())>3;
        }
        assertTrue(moved);
    }

    private static class Geometry extends AvatarTest.Capture {
        double head;
        int upper;
        final java.util.List<Float> vertices=new java.util.ArrayList<>();
        @Override public VertexConsumer vertex(float x,float y,float z) {
            if(y<.15) { head+=z; upper++; }
            vertices.add(x);
            vertices.add(y);
            vertices.add(z);
            return super.vertex(x,y,z);
        }
    }

    // Long hair also reaches below the feet. Keep the leg chains and their ancestors.
    private static Rig.Bone legs(Rig.Bone b) {
        if(b.key().equals("leftleg") || b.key().equals("rightleg")) return b;
        return new Rig.Bone(b.name(),b.key(),b.pivot(),b.rotation(),java.util.List.of(),java.util.List.of(),
                b.children().stream().map(MovementStyleTest::legs).toList(),b.tracks());
    }

    @Test public void ariaLeansBackWithHeadTurnedAndFeetPlanted() throws Exception {
        var rig=AvatarTest.load("Aria");
        var legs=new Rig(rig.format(),rig.images(),legs(rig.root()),rig.lua(),null);
        var data=BipedEntityModel.getModelData(Dilation.NONE,0);
        var pose=new BipedEntityModel<>(data.getRoot().createPart(64,64));
        pose.head.yaw=1.15f;
        var look=new BotLook.Frame(0,90,0,0,0,false,0,0);
        assertEquals(0,ReactionMotion.proximity(0,0,-.7,0,0),0);
        for(var p:MotionProfile.PRESETS.values()) {
            var far=new Geometry();
            var near=new Geometry();
            var feet=new java.util.ArrayList<Geometry>();
            for(var out:new Geometry[]{far,near}) {
                var state=new AvatarState(rig,27);
                var reaction=state.idle.reaction;
                reaction.profile=p;
                float close=ReactionMotion.proximity(0,0,out==near?.7:3,look.body(),look.head());
                for(int i=0;i<=40;i++) {
                    state.idle.style.update(i*.05,p,"neutral",false);
                    reaction.update(i*.05,i,look,0,close,true,true);
                }
                assertEquals(out==near?0:1,reaction.room(),0);
                var motion=new AvatarRenderer.Motion(2,0,false,0,0,"STANDING",false,false);
                AvatarRenderer.renderGeometry(rig,pose,new MatrixStack(),(index,glow)->out,0,0,-1,motion,state);
                var foot=new Geometry();
                AvatarRenderer.renderGeometry(legs,pose,new MatrixStack(),(index,glow)->foot,0,0,-1,motion,state);
                assertTrue(foot.count>0);
                feet.add(foot);
            }
            double shift=near.head/near.upper-far.head/far.upper;
            assertTrue(p+" shift="+shift,shift>.08);
            assertTrue(feet.getFirst().vertices.equals(feet.getLast().vertices));
        }
    }
}
