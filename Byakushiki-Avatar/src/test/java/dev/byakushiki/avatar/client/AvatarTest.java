package dev.byakushiki.avatar.client;

import org.junit.*;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import static org.junit.Assert.*;

public class AvatarTest {
    static Rig load(String file) throws Exception {
        Path path=Path.of("..",file+".zip");
        Assume.assumeTrue(Files.isRegularFile(path));
        return ModelPack.load(path);
    }

    private static Stream<Rig.Bone> bones(Rig.Bone b) {
        return Stream.concat(Stream.of(b),b.children().stream().flatMap(AvatarTest::bones));
    }

    @Test public void rin() throws Exception {
        var rig=load("Kagamine Rin");
        var frame=rig.lua().frame("RENDER",Map.of("vanilla_model.RIGHT_LEG",new Rig.Point(35,0,0)));
        assertEquals(10,bones(rig.root()).flatMap(b->b.meshes().stream()).mapToInt(m->m.faces().size()).sum());
        assertFalse(bones(rig.root()).anyMatch(b->b.name().equals("Skull")));
        assertFalse(frame.parts.get("model.MISC.RightArm").visible);
        assertTrue(frame.parts.get("model.whole.body.RightArm").visible);
        assertEquals(.9f,frame.parts.get("model.whole").scale.x(),.001);
        assertEquals(.75f,frame.parts.get("model.whole").pos.y(),.001);
        assertEquals(.15f,frame.animations.get("model.i_2").speed,.001);
        assertTrue(bones(rig.root()).flatMap(b->b.tracks().stream()).anyMatch(t->t.name().equals("crouch") && t.sample(5)!=null));
    }

    @Test public void aria() throws Exception {
        var rig=load("Aria");
        var frame=rig.lua().frame("STANDING",Map.of());
        assertEquals(.3f,frame.animations.get("model.idle_1").speed,.001);
    }

    @Test public void ariaPalmsFollowRotatedArmCuboids() throws Exception {
        var rig=load("Aria");
        for (int side:new int[]{-1,1}) {
            String name=side<0?"leftarm":"rightarm";
            var arm=bones(rig.root()).filter(b->b.key().equals(name) && b.cubes().isEmpty())
                    .findFirst().orElseThrow();
            var palm=AvatarRenderer.palmOffset(arm);
            assertEquals(side*2.77951f,palm.x,.001f);
            assertEquals(-7.19137f,palm.y,.001f);
            assertEquals(.25f,palm.z,.01f);
        }
    }

    @Test public void tetoSeparatesHairAndRibbonInsideHead() throws Exception {
        var rig=load("kasane_teto_v2");
        var head=bones(rig.root()).filter(b->b.key().equals("head")).findFirst().orElseThrow();
        assertTrue(head.cubes().stream().anyMatch(c->Petting.hair(c.key())));
        assertTrue(head.cubes().stream().anyMatch(c->Petting.decoration(c.key())));
        assertTrue(head.cubes().stream().anyMatch(c->c.key().equals("head") && Petting.scalp(c.key())));
        assertFalse(Petting.scalp("hatlayer"));
        assertFalse(Petting.scalp("layer"));
    }

    @Test public void teto() throws Exception {
        var rig=load("kasane_teto_v2");
        assertEquals(List.of("Root"),rig.root().children().stream().map(Rig.Bone::name).toList());
        assertTrue(rig.lua().frame("STANDING",Map.of()).parts.get("synthv.Root.RightLeg").detached);
    }

    @Test public void typhon() throws Exception {
        var rig=load("Typbon V2.0");
        assertEquals("typhon",rig.lua().model);
        assertEquals("root",rig.root().children().getFirst().name());
        assertTrue(rig.root().count()>100);
        assertTrue(bones(rig.root()).flatMap(b->b.tracks().stream()).anyMatch(t->t.clip()==PoseTrack.Clip.BLINK));
    }

    @Test public void siya() throws Exception {
        Path src=Path.of("../Nukegara");
        Assume.assumeTrue(Files.exists(src.resolve("siya.geo.json")));
        var dir=Files.createTempDirectory("siya");
        try {
            for (String file : List.of("siya.geo.json","siya.animation.json","skin.png"))
                Files.copy(src.resolve(file),dir.resolve(file));
            var rig=ModelPack.load(dir);
            assertTrue(rig.bedrock().animations.containsKey("idle"));
            assertTrue(rig.bedrock().animations.containsKey("pre_parallel0"));
            for (var side:List.of("Left","Right")) {
                var forearm=rig.bedrock().geometry.bonesByName.get(side+"ForeArm");
                assertNotNull(forearm);
                assertEquals(7.31239f,dev.byakushiki.avatar.client.model.BedrockEntityRenderer
                        .handLength(forearm,side,5.25f),.001f);
            }
        } finally {
            try (var files=Files.list(dir)) {
                for (var file : files.toList()) Files.delete(file);
            }
            Files.delete(dir);
        }
    }

    @Test public void renderFrames() throws Exception {
        var data=BipedEntityModel.getModelData(Dilation.NONE,0);
        var pose=new BipedEntityModel<>(data.getRoot().createPart(64,64));
        pose.rightLeg.pitch=.6f;
        pose.leftLeg.pitch=-.6f;
        var matrices=new MatrixStack();
        for (String id:List.of("Aria","Kagamine Rin","kasane_teto_v2","Typbon V2.0")) {
            var rig=load(id);
            assertTrue(id,rig.lua().hiddenVanilla().contains("ARMOR"));
            var state=new AvatarState(rig);
            for (float time:new float[]{0,.12f,.73f,1.8f,6.1f}) {
                state.advance(new AvatarPhysics.Input(time,0,0,time,30*time,40*time,10,30,-30,false,false));
                var out=new Capture();
                var motion=new AvatarRenderer.Motion(time,.7f,false,.5f,0,time==0 ? "CROUCHING":"STANDING",false,false);
                AvatarRenderer.renderGeometry(rig,pose,matrices,(i,emissive)->out,0,0,-1,motion,state);
                assertTrue(id,matrices.isEmpty());
                assertTrue(id,out.count>500);
                assertEquals(0,out.count%4);
            }
        }
    }

    static final class Capture implements VertexConsumer {
        int count;
        public VertexConsumer vertex(float x,float y,float z) {
            assertTrue(Math.abs(x)<4 && Math.abs(y)<4 && Math.abs(z)<4);
            count++;
            return this;
        }
        public VertexConsumer texture(float u,float v) { assertTrue(Float.isFinite(u+v)); return this; }
        public VertexConsumer normal(float x,float y,float z) { assertTrue(Float.isFinite(x+y+z)); return this; }
        public VertexConsumer color(int r,int g,int b,int a) { return this; }
        public VertexConsumer overlay(int u,int v) { return this; }
        public VertexConsumer light(int u,int v) { return this; }
    }

    @Test public void restrictedLua() {
        var lua=FiguraLua.read(Map.of("script.lua","""
            while true do end
            function ignored() models.a.Body:setVisible(false) end
            function events.render()
                if player:getPose() == "CROUCHING" then
                    models.a.Body:setPos(1,2,3)
                end
                animations.a.stretch:setPlaying(player:getPose() == "STANDING")
            end
            """.getBytes()),"","a");
        var frame=lua.frame("CROUCHING",Map.of());
        assertTrue(frame.parts.get("a.Body").visible);
        assertEquals(2,frame.parts.get("a.Body").pos.y(),0);
        assertEquals(Boolean.FALSE,frame.animations.get("a.stretch").playing);
        assertEquals(Boolean.TRUE,lua.frame("STANDING",Map.of()).animations.get("a.stretch").playing);
    }
}
