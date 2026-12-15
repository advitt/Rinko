package dev.byakushiki.avatar.client;

import org.junit.*;
import dev.byakushiki.avatar.client.model.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;

public class ModelPackTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String GEO = """
        {"minecraft:geometry":[{"description":{"texture_width":64,"texture_height":32},"bones":[
           {"name":"head","parent":"body","pivot":[0,24,0],"cubes":[{"origin":[-4,24,-4],"size":[8,8,8],"uv":[0,0]}]},
           {"name":"body","cubes":[{"origin":[-4,12,-2],"size":[8,12,4],"uv":{"north":{"uv":[3,4],"uv_size":[8,12]}}}]}
        ]}]}""";

    @Test public void geckoFolder() throws Exception {
        var path = temp.newFolder().toPath();
        Files.writeString(path.resolve("fox.geo.json"),GEO);
        Files.write(path.resolve("fox.png"),new byte[]{7});
        var rig = ModelPack.load(path);
        assertEquals("GeckoLib",rig.format());
        assertEquals(2,rig.count());
        var body = rig.bedrock().geometry.roots.getFirst();
        assertEquals(6,body.children.getFirst().cubes.getFirst().quads.size());
        assertEquals(11f/64,body.cubes.getFirst().quads.getFirst().vertices()[2].u(),0);
    }

    private Path zip(Map<String,String> files) throws IOException {
        var file = temp.newFile().toPath();
        try (var z = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : files.entrySet()) {
                z.putNextEntry(new ZipEntry(entry.getKey()));
                z.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return file;
    }

    @Test public void ysmUsesMetadataInsteadOfArmAndIcon() throws Exception {
        var file = zip(Map.of("pack/ysm.json","""
                {"files":{"player":{"model":{"main":"models/custom.json"},"texture":[{"uv":"textures/model.png"}]}}}""",
                "pack/models/custom.json",GEO,"pack/models/arm.json","{}","pack/avatar.png","icon","pack/textures/model.png","skin"));
        var model = ModelPack.load(file);
        assertEquals("YSM",model.format());
        assertEquals("skin",new String(model.images().getFirst()));
        assertEquals(2,model.count());
    }

    @Test public void rejectsTraversalAndCycles() throws Exception {
        var bad = zip(Map.of("../skin.png","abc"));
        assertThrows(IOException.class,() -> ModelPack.load(bad));
        var cycle = zip(Map.of("main.json",GEO.replace("\"parent\":\"body\"","\"parent\":\"head\""),"skin.png","abc"));
        assertThrows(IllegalArgumentException.class,() -> ModelPack.load(cycle));
    }

    @Test public void figuraMultipleTexturesAndHiddenParts() throws Exception {
        var file = zip(Map.of("wrap/avatar.json","{}","wrap/script.lua","error('never run')","wrap/a.png","abc",
                "wrap/model.bbmodel","""
                {"resolution":{"width":64,"height":64},"textures":[{"name":"a.png"},{"name":"b.png","source":"data:image/png;base64,YQ==","uv_width":32}],
                 "elements":[{"uuid":"c","from":[0,0,0],"to":[2,1,1],"faces":{"south":{"texture":1,"uv":[0,0,8,8]}}}],
                 "outliner":[{"name":"Head","children":["c"]},{"name":"Head","visibility":false,"children":["c"]}]}"""));
        var rig = ModelPack.load(file);
        assertEquals(1,rig.count());
        assertEquals(2,rig.images().size());
        assertEquals(0.25f,rig.root().children().getFirst().cubes().getFirst().faces().getFirst().endU(),0);
    }

    @Test public void animatedBedrockPacks() throws Exception {
        String animation = """
            {"animations":{"animation.robot.walk":{"animation_length":2,"bones":{"head":{
              "rotation":{"0":[0,0,0],"1":{"post":[10,20,30]},"2":[0,0,0]},
              "position":["query.anim_time",1,2]}}},
              "run":{"bones":{"body":{"scale":1.1}}}}}""";
        for (var file : List.of(
                zip(Map.of("robot.geo.json",GEO,"robot.png","skin","animations/robot.animation.json",animation)),
                zip(Map.of("ysm.json","""
                    {"files":{"player":{"model":{"main":"main.json"},"animation":{"main":"anim/moves.json"}}}}""",
                    "main.json",GEO,"main.png","skin","anim/moves.json",animation)))) {
            var clips=ModelPack.load(file).bedrock().animations;
            var ctx=new MolangEvaluator.Context();
            float[] out=new float[3];
            BedrockEntityRenderer.sampleChannel(clips.get("run").bones.get("body").scale,1,ctx,out);
            assertEquals(1.1f,out[0],.001f);
            var head=clips.get("walk").bones.get("head");
            BedrockEntityRenderer.sampleChannel(head.rotation,.5f,ctx,out);
            assertArrayEquals(new float[]{5,10,15},out,.001f);
            ctx.animTime=3;
            BedrockEntityRenderer.sampleChannel(head.position,.5f,ctx,out);
            assertArrayEquals(new float[]{3,1,2},out,.001f);
        }
    }

    @Test public void configuredBedrockLayers() throws Exception {
        var path=zip(Map.of("wrap/model.json","""
                {"geometry":"sub/character.json","animation":"move.json","texture":"body.png","scale":0.8,
                 "hiddenBones":["tail"],"defaultVars":{"v.exp":2}}
                ""","wrap/sub/character.json",GEO.replace("\"parent\":\"body\"","\"parent\":\"body\",\"visibility\":false"),
                "wrap/body.png","model","wrap/avatar.png","icon","wrap/move.json","""
                {"animations":{"animation.robot.sprint":{"loop":true,"animation_length":1,"bones":{
                "body":{"rotation":{"0":[0,0,0],"0.5":{"pre":[1,0,0],"post":[2,0,0]},"1":[0,0,0]}}}}}}
                """));
        var model=ModelPack.load(path);
        assertEquals("model",new String(model.images().getFirst()));
        var asset=model.bedrock();
        assertEquals(.8f,asset.config.scale,.001f);
        assertTrue(asset.config.hiddenBones.contains("tail"));
        assertTrue(asset.geometry.bonesByName.get("head").hidden);
        var channel=asset.animations.get("run").bones.get("body").rotation;
        float[] out=new float[3];
        BedrockEntityRenderer.sampleChannel(channel,.5f,new MolangEvaluator.Context(),out);
        assertEquals(2,out[0],0);
    }

    @Test public void localAria() throws Exception {
        Path file = Path.of("../Aria.zip");
        Assume.assumeTrue(Files.isRegularFile(file));
        Rig avatar = ModelPack.load(file);
        assertEquals(2,avatar.images().size());
        assertTrue(avatar.root().count() > 100);
        System.out.println("Aria visible cubes: " + avatar.root().count());
    }
}
