package dev.byakushiki.avatar.client;

import org.junit.Test;
import java.util.*;
import static dev.byakushiki.avatar.client.AvatarTest.load;
import static org.junit.Assert.*;

public class AvatarPhysicsTest {
    private static AvatarPhysics.Input movement(double time,double z,float yaw,float leg) {
        return new AvatarPhysics.Input(time,0,0,z,yaw,yaw,0,leg,-leg,false,false);
    }

    private static FiguraLua.Frame frame(AvatarState state,float time) {
        var frame=state.rig.lua().frame("STANDING",Map.of(),time);
        state.apply(frame);
        state.applyPhysics(frame,null);
        return frame;
    }

    private static Rig.Point offset(AvatarState state,String suffix) {
        return frame(state,0).parts.entrySet().stream()
                .filter(e->e.getKey().endsWith(suffix)).findFirst().orElseThrow().getValue().offset;
    }

    @Test public void luaDeclarations() throws Exception {
        var aria=load("Aria").lua().physics;
        assertEquals(10,aria.hair.size());
        assertEquals(2,aria.ears.size());
        assertEquals(-40,aria.hair.get("model.whole.body.torsorot.head.hair.back_hair.bh2").minX(),0);
        assertEquals(6,load("Kagamine Rin").lua().physics.hair.size());
        var teto=load("kasane_teto_v2").lua().physics;
        assertEquals(3,teto.hair.size());
        assertEquals(.75f,teto.skirts.values().iterator().next(),0);
        var typhon=load("Typbon V2.0").lua().physics;
        assertEquals(4,typhon.hair.size());
        assertEquals(1,typhon.tails.size());
        assertEquals(1,typhon.accessories.size());
    }

    @Test public void independentHairAndReset() throws Exception {
        var rig=load("Aria");
        var a=new AvatarState(rig);
        var b=new AvatarState(rig);
        a.advance(movement(0,0,0,0));
        a.advance(movement(.1,.45,30,0));
        var zero=new Rig.Point(0,0,0);
        assertNotEquals(zero,offset(a,".back_hair"));
        assertNotEquals(zero,offset(a,".ears.e1"));
        assertEquals(zero,offset(b,".back_hair"));
        var first=offset(a,".front_hair");
        assertTrue(first.x()>=-2 && first.x()<=5 && Math.abs(first.z())<=5);
        a.advance(movement(.1,.45,30,0));
        assertEquals(first,offset(a,".front_hair"));
        a.advance(movement(.15,100,30,0));
        assertEquals(zero,offset(a,".back_hair"));
        a.physics(false);
        a.advance(movement(.2,100.3,60,0));
        assertFalse(frame(a,.2f).parts.containsKey("model.whole.body.torsorot.head.hair.back_hair"));
    }

    @Test public void skirtFollowsLegAndSettles() throws Exception {
        var state=new AvatarState(load("kasane_teto_v2"));
        state.advance(movement(0,0,0,0));
        state.advance(movement(.05,0,0,60));
        assertTrue(offset(state,".SkirtFrontLeft").x()>20);
        assertTrue(offset(state,".SkirtBackRight").x()<-20);
        assertEquals(0,offset(state,".SkirtFrontRight").x(),.01);
        for (int i=2;i<=40;i++) state.advance(movement(i*.05,0,0,0));
        assertEquals(0,offset(state,".SkirtFrontLeft").x(),.01);
    }

    @Test public void tailChainAndFrameRate() throws Exception {
        var rig=load("Typbon V2.0");
        var a=new AvatarState(rig);
        var b=new AvatarState(rig);
        for (int fps:new int[]{30,144}) {
            var state=fps==30 ? a : b;
            for (int i=0;i<=fps;i++) {
                double t=(double)i/fps;
                state.advance(movement(t,3*t,0,0));
            }
        }
        assertNotEquals(offset(a,".Tail"),offset(a,".Tail6"));
        assertEquals(offset(a,".Tail6").x(),offset(b,".Tail6").x(),.35);
        assertEquals(offset(a,".Tail6").y(),offset(b,".Tail6").y(),.35);
        assertNotEquals(0,offset(a,".Quiver").x(),.001);
        assertNotEquals(0,offset(a,".LeftHair2").x(),.001);
    }

    @Test public void layersAndChains() throws Exception {
        var rin=new AvatarState(load("Kagamine Rin"));
        assertEquals(Map.of(0,2,1,3),rin.emissive);
        var teto=new AvatarState(load("kasane_teto_v2"));
        assertEquals(Set.of("synthv_texture","texture"),teto.outfits.keySet());
        assertTrue(teto.outfit("texture"));
        assertEquals(5,teto.texture(0));
        assertFalse(teto.outfit("outfit_texture_icon"));
        assertTrue(teto.outfit("default"));
        assertEquals(0,teto.texture(0));
        var leg=teto.rig.lua().frame("STANDING",Map.of("vanilla_model.LEFT_LEG",new Rig.Point(40,0,0)))
                .parts.get("synthv.Root.LeftLeg");
        assertTrue(leg.detached);
        assertEquals(30,leg.rot.x(),.01);
    }

    @Test public void manualPoseAndOnce() throws Exception {
        var state=new AvatarState(load("Kagamine Rin"));
        assertFalse(state.play("missing",1));
        assertTrue(state.play("Sit",1));
        // Rin sets a four-tick transition in scripts/miscellaneous.lua.
        assertEquals(.2f,frame(state,1).animations.get("model.sit").blendIn,.001);
        assertEquals(.4f,frame(state,1.08f).playback.weight(),.001);
        assertEquals(.5f,frame(state,1.10f).playback.weight(),.001);
        assertEquals("sit",frame(state,3).playback.name());
        state.stop(3);
        assertNull(frame(state,3.2f).playback);
        assertTrue(state.play("blink",4));
        assertNotNull(frame(state,4.4f).playback);
        assertNull(frame(state,6).playback);
    }

    @Test public void scriptRestartsAfterPause() throws Exception {
        var state=new AvatarState(load("Aria"));
        var start=frame(state,30);
        assertEquals(0,start.animations.get("model.idle_1").elapsed,0);
        assertEquals(1,frame(state,31).animations.get("model.idle_1").elapsed,0);
        var stopped=state.rig.lua().frame("STANDING",Map.of(),32);
        stopped.animations.get("model.idle_1").playing=false;
        state.apply(stopped);
        assertEquals(0,frame(state,33).animations.get("model.idle_1").elapsed,0);
    }

    @Test public void defaultBlendAndLanding() throws Exception {
        var state=new AvatarState(load("Typbon V2.0"));
        assertTrue(state.play("pose",1));
        assertEquals(.5f,frame(state,1.08f).playback.weight(),.001);
        state.advance(movement(0,0,179,0));
        state.advance(new AvatarPhysics.Input(.05,0,-.45,0,-179,-179,-30,0,0,false,false));
        state.advance(new AvatarPhysics.Input(.1,0,-.45,0,-179,-179,-30,0,0,false,false));
        var hair=offset(state,".LeftHair2");
        assertTrue(hair.x()<=Math.toDegrees(Math.atan2(.55,16))+.001);
        assertTrue(hair.z()<=Math.toDegrees(Math.atan2(.55,16))+.001);
        assertTrue(Math.abs(offset(state,".Head").y())<.01);
    }

    @Test public void timeDrivenLua() {
        var lua=FiguraLua.read(Map.of("script.lua","""
                function events.render()
                    models.test.Head:setOffsetRot(vec(0, math.sin(world:getTime()/20), 0)*5)
                end
                """.getBytes()),"","test");
        var offset=lua.frame("STANDING",Map.of(),1).parts.get("test.Head").offset;
        assertEquals(Math.sin(1)*5,offset.y(),.001);
    }
}
