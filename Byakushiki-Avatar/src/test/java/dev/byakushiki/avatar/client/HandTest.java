package dev.byakushiki.avatar.client;

import dev.byakushiki.avatar.client.model.*;
import net.minecraft.client.model.Dilation;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import org.joml.Vector3f;
import org.junit.Test;
import java.util.*;

import static org.junit.Assert.*;

public class HandTest {
    private static Vector3f anchor(HandAnchors hands,Arm side) {
        return hands.get(side).getPositionMatrix().getTranslation(new Vector3f());
    }

    @Test public void actualPivotsMoveWithArm() throws Exception {
        for (String id:List.of("Aria","Kagamine Rin","kasane_teto_v2","Typbon V2.0")) {
            var rig=AvatarTest.load(id);
            var state=new AvatarState(rig);
            var pose=new BipedEntityModel<>(BipedEntityModel.getModelData(Dilation.NONE,0).getRoot().createPart(64,64));
            var m=new MatrixStack();
            state.glow=true;
            var motion=new AvatarRenderer.Motion(2,0,false,0,0,"STANDING",false,false);
            var out=new AvatarTest.Capture();
            AvatarRenderer.renderGeometry(rig,pose,m,(i,e)->out,0,0,-1,motion,state);
            var right=anchor(state.hands,Arm.RIGHT);
            var left=anchor(state.hands,Arm.LEFT);
            assertTrue(id,right.x<-.15f && left.x>.15f);
            assertTrue(id,right.y>0 && right.y<1.1f);
            assertTrue(state.hands.push(Arm.RIGHT,m));
            assertEquals(right,m.peek().getPositionMatrix().getTranslation(new Vector3f()));
            m.pop();
            pose.rightArm.pitch=-1.2f;
            AvatarRenderer.renderGeometry(rig,pose,m,(i,e)->out,0,0,-1,motion,state);
            assertTrue(id,anchor(state.hands,Arm.RIGHT).distance(right)>.25f);
            assertEquals(id,left,anchor(state.hands,Arm.LEFT));
            assertTrue(m.isEmpty());
            if (id.startsWith("Kagamine")) {
                assertTrue(state.play("sit",2));
                AvatarRenderer.renderGeometry(rig,pose,m,(i,e)->out,0,0,-1,
                        new AvatarRenderer.Motion(2.4f,0,false,0,0,"STANDING",false,false),state);
                assertTrue(anchor(state.hands,Arm.LEFT).distance(left)>.25f);
            }
        }
    }

    @Test public void dominantHandAndPriority() {
        for (var side:Arm.values()) {
            assertTrue(HandAnchors.mainHand(side,side));
            assertFalse(HandAnchors.mainHand(side,side.getOpposite()));
        }
        var m=new MatrixStack();
        var hands=new HandAnchors();
        assertFalse(hands.push(Arm.LEFT,m));
        hands.capture("rightarm",m,0,10,2,false,false);
        assertEquals(0,anchor(hands,Arm.RIGHT).y,0);
        hands.capture("righthand",m,1,1,1,false,false);
        hands.capture("rightitempivot",m,2,2,2,false,false);
        hands.capture("righthand",m,3,3,3,false,false);
        assertEquals(2,anchor(hands,Arm.RIGHT).x,0);
        hands.capture("custom",m,4,4,4,false,true);
        assertEquals(4,anchor(hands,Arm.RIGHT).x,0);
        hands.clear();
        assertNull(hands.get(Arm.RIGHT));
        assertTrue(m.isEmpty());
    }

    @Test public void bedrockLocalLocator() {
        var config=new BedrockModelConfig();
        config.heldItemLeftBone="grip";
        var geo=BedrockModelData.parseGeometry("""
                {"minecraft:geometry":[{"bones":[{"name":"LeftArm","pivot":[3,20,1],
                "locators":{"grip":{"offset":[4,11,-1],"rotation":[0,0,20]},"right_hand_locator":[-4,10,1]},
                "cubes":[{"origin":[0,0,0],"size":[1,1,1],"uv":[0,0]}]}]}]}""");
        var hands=new HandAnchors();
        var matrices=new MatrixStack();
        BedrockEntityRenderer.captureHands(geo.roots.getFirst(),config,hands,matrices);
        assertEquals(new Vector3f(-1,-9,-2),anchor(hands,Arm.LEFT));
        assertEquals(new Vector3f(7,-10,0),anchor(hands,Arm.RIGHT));
        assertTrue(matrices.isEmpty());
    }

    @Test public void luaReadsBothHands() {
        var lua=FiguraLua.read(Map.of("script.lua","""
                function events.render()
                    local right=player:getHeldItem(player:isLeftHanded())
                    models.test.Grip:setParentType("RIGHT_ITEM_PIVOT")
                    models.test.Layer:setVisible(right.id=="minecraft:apple" and not right:isEmpty())
                    animations.test.eat:setPlaying(player:isUsingItem() and player:getActiveItem():getUseAction()=="EAT")
                end
                """.getBytes()),"","test");
        var equipment=new FiguraLua.Equipment(new FiguraLua.Item("minecraft:grass_block","NONE",false),
                new FiguraLua.Item("minecraft:apple","EAT",true),true,true,true);
        var frame=lua.frame("STANDING",Map.of(),1,equipment);
        assertEquals("rightitempivot",frame.parts.get("test.Grip").attachment);
        assertTrue(frame.parts.get("test.Layer").visible);
        assertEquals(Boolean.TRUE,frame.animations.get("test.eat").playing);
        assertFalse(lua.frame("STANDING",Map.of()).parts.get("test.Layer").visible);
    }

    @Test public void crossFadeAndPendingUse() throws Exception {
        var state=new AvatarState(AvatarTest.load("Kagamine Rin"));
        assertTrue(state.play("sit",0));
        var frame=state.rig.lua().frame("STANDING",Map.of(),1);
        state.apply(frame);
        assertTrue(state.play("crouch",1));
        frame=state.rig.lua().frame("STANDING",Map.of(),1.08f);
        state.apply(frame);
        state.mixer.inputs("happy",true,false,true,true);
        state.mixer.mix(state,frame,new AvatarRenderer.Motion(1.08f,1,false,0,0,"STANDING",false,false));
        assertTrue(frame.leftBusy);
        assertFalse(frame.rightBusy);
        assertEquals(.5f,frame.layers.get("sit").weight(),.001);
        assertEquals(.5f,frame.layers.get("crouch").weight(),.001);
        assertTrue(frame.tilt>0);
        assertTrue(frame.earDrop<0);
    }
}
