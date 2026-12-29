package dev.byakushiki.avatar.client;

import dev.byakushiki.client.BotLook;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class AnimationPlanTest {
    private static AvatarState state(String... names) {
        var p=new Rig.Point(0,0,0);
        var head=new Rig.Bone("Head","head",p,p,List.of(),List.of(),List.of(),List.of());
        var state=new AvatarState(new Rig("test",List.of(),head,FiguraLua.read(Map.of(),"","test"),null));
        for (var name:names) {
            var clip=PoseTrack.Clip.parse(name);
            state.clips.put(name,new PoseTrack("rotation",4,clip==null ? PoseTrack.Clip.CUSTOM : clip,List.of(),name,"loop"));
        }
        return state;
    }

    private static FiguraLua.Frame mix(AvatarState state,String pose,float time,float speed,String mood) {
        var frame=state.rig.lua().frame(pose,Map.of(),time);
        state.apply(frame);
        state.mixer.inputs(mood,false,false,false,false);
        state.mixer.mix(state,frame,new AvatarRenderer.Motion(time,speed,false,0,0,pose,false,false));
        return frame;
    }

    @Test public void crouchReversesSmoothlyAndRespectsAuthoredPoses() {
        var avatar=state();
        mix(avatar,"STANDING",0,0,"");
        float partial=mix(avatar,"CROUCHING",.03f,0,"").idle.crouch();
        assertEquals(.5f,partial,.001);
        assertEquals(partial,mix(avatar,"CROUCHING",.03f,0,"").idle.crouch(),0);
        float rising=mix(avatar,"STANDING",.045f,0,"").idle.crouch();
        assertTrue(rising>0 && rising<partial);
        assertEquals(1,mix(avatar,"CROUCHING",.32f,0,"").idle.crouch(),0);
        assertEquals(0,mix(avatar,"STANDING",.56f,0,"").idle.crouch(),0);
        assertEquals(0,mix(state("crouch"),"CROUCHING",0,0,"").idle.crouch(),0);
    }

    @Test public void twoFastTapsReachFullDepthAndStandUpBetweenThem() {
        for (boolean authored:new boolean[]{false,true}) {
            var avatar=authored ? state("idle","crouch") : state();
            mix(avatar,"STANDING",0,0,"");
            // Shortest server reply: two ticks down, two up, two down.
            for (int i=1;i<=24;i++) {
                boolean down=i<=6 || i>12 && i<=18;
                var frame=mix(avatar,down ? "CROUCHING" : "STANDING",i/60f,0,"");
                if (i%6!=0) continue;
                assertEquals(!authored && down ? 1 : 0,frame.idle.crouch(),.001);
                if (authored) {
                    assertEquals(1,frame.layers.get(down ? "crouch" : "idle").weight(),.001);
                    assertFalse(frame.layers.containsKey(down ? "idle" : "crouch"));
                }
            }
        }
    }

    @Test public void crouchKeepsBothSolesPlantedAndEyesLevel() {
        var pose=mix(state(),"CROUCHING",0,0,"").idle;
        for (boolean local : new boolean[]{true,false}) {
            float y=local ? 0 : 12;
            var leg=new net.minecraft.client.util.math.MatrixStack();
            pose.apply(leg,"leftleg",0,0,y,0,12);
            var matrix=leg.peek().getPositionMatrix();
            for (float z:new float[]{-2,2}) {
                var foot=new org.joml.Vector3f(0,y-12,z);
                assertEquals(0,foot.distance(matrix.transformPosition(new org.joml.Vector3f(foot))),.0001);
            }
            var hip=matrix.transformPosition(new org.joml.Vector3f(0,y,0));
            assertTrue(hip.y<y-2 && hip.z>1);
            var upper=new net.minecraft.client.util.math.MatrixStack();
            int parent=pose.apply(upper,"body",0,0,y,0,12);
            var torso=upper.peek().getPositionMatrix().transformPosition(new org.joml.Vector3f(0,y,0));
            assertEquals(0,torso.distance(hip),.0001);
            pose.apply(upper,"head",parent,0,local ? 0 : 22,0,22);
            var gaze=upper.peek().getPositionMatrix().transformDirection(new org.joml.Vector3f(0,0,-1));
            assertTrue(gaze.z<-.99 && Math.abs(gaze.y)<.07);
        }
    }

    @Test public void scriptedAlternativesAndCrouching() throws Exception {
        for (var name:List.of("Aria","Kagamine Rin")) {
            var avatar=new AvatarState(AvatarTest.load(name));
            var standing=mix(avatar,"STANDING",1,0,"");
            assertEquals(name,1,standing.layers.keySet().stream()
                    .filter(k->avatar.clips.get(k).clip()==PoseTrack.Clip.IDLE).count());
            var crouch=mix(avatar,"CROUCHING",2,0,"");
            assertTrue(crouch.layers.keySet().stream().noneMatch(k->avatar.clips.get(k).clip()==PoseTrack.Clip.IDLE));
            if (name.equals("Kagamine Rin")) assertEquals(1,crouch.layers.get("crouch").weight(),0);
            var moving=mix(avatar,"STANDING",3,1,"");
            assertTrue(moving.layers.keySet().stream().noneMatch(k->avatar.clips.get(k).clip()==PoseTrack.Clip.IDLE));
        }
    }

    @Test public void fearUsesOneSmoothedIntensityForHeadEarsAndClip() {
        for (float strength:new float[]{0,.1f,.5f,1}) {
            var avatar=state("idle","idle2","fear");
            var style=avatar.idle.style;
            var mood=style.update(1,MotionProfile.BALANCED,"fear",false,strength);
            var frame=mix(avatar,"STANDING",1,0,mood);
            assertEquals(4*strength,frame.nod,.0001);
            assertEquals(12*strength,frame.earDrop,.0001);
            if (strength==0) assertFalse(frame.layers.containsKey("fear"));
            else assertEquals(strength,frame.layers.get("fear").weight(),.0001);
            mood=style.update(1.05,MotionProfile.BALANCED,"neutral",false);
            var fade=mix(avatar,"STANDING",1.05f,0,mood);
            if (strength>0) assertTrue(fade.nod>0 && fade.nod<frame.nod);
        }
    }

    @Test public void walkingKeepsSpeechWithoutIdleOrTalkClip() {
        var avatar=state("idle","walk");
        var look=new BotLook.Frame(0,0,0,0,0,false,0,90);
        for(int n=0;n<=10;n++) {
            avatar.idle.reaction.update(n*.05,n,look,1,0,false,true);
            var frame=mix(avatar,"STANDING",n*.05f,1,"talk");
            assertEquals(java.util.Set.of("walk"),frame.layers.keySet());
            if(n==6) assertTrue(frame.idle.base().head().pitch()<-4);
            if(n==10) {
                assertEquals(0,frame.idle.base().left().pitch(),0);
                assertTrue(frame.idle.base().right().pitch()>30);
            }
        }
        assertSame(IdleMotion.Pose.REST,mix(avatar,"SLEEPING",2,0,"talk").idle);
    }

    @Test public void interactionOverridesPreviewAndDoesNotStackTheOldExpression() {
        var avatar=state("idle","idle2","fear","happy","angry");
        var style=avatar.idle.style;
        style.preview("angry",0);
        avatar.customPose="fear";
        var mood=style.update(1,MotionProfile.BALANCED,"fear",false,.1f,"happy");
        assertEquals("happy",mood);
        assertEquals(java.util.Set.of("idle","happy"),mix(avatar,"STANDING",1,0,mood).layers.keySet());
        avatar.customPose="idle2";
        assertEquals(java.util.Set.of("idle2","angry"),mix(avatar,"STANDING",2,0,
                style.update(2,MotionProfile.BALANCED,"fear",false,.1f)).layers.keySet());
    }

    @Test public void commonPlanKeepsPhysicalPoseAndLayersDialogue() {
        var clips=List.of("sleep","walk","idle","idle2","fear","talk","swing","use","attacked","sneak");
        var avatar=state(clips.toArray(String[]::new));
        for(String posture:List.of("STANDING","SLEEPING","CROUCHING")) {
            var plan=AnimationPlan.select(k->clips.contains(k)?k:"",posture,1,true,"fear","fear",true,
                    false,false,true,false,true);
            var frame=mix(avatar,posture,1,1,"fear");
            assertTrue(frame.layers.containsKey(plan.base()));
            assertFalse(frame.layers.containsKey("idle"));
            assertFalse(frame.layers.containsKey("idle2"));
            if (posture.equals("SLEEPING")) {
                assertEquals(java.util.Set.of("sleep"),frame.layers.keySet());
                assertTrue(plan.face().isEmpty() && plan.action().isEmpty() && plan.speech().isEmpty());
            } else {
                assertEquals("use",plan.action());
                assertEquals("fear",plan.face());
                assertEquals("talk",plan.speech());
            }
            avatar=state(clips.toArray(String[]::new));
        }
    }
}
