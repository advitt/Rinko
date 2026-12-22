package dev.byakushiki.avatar.client.model;

import dev.byakushiki.avatar.client.HandAnchors;
import dev.byakushiki.avatar.client.HugScreen;
import dev.byakushiki.avatar.client.IdleMotion;
import dev.tungstenbot.client.BotLook;
import dev.byakushiki.avatar.client.InteractionPose;
import net.minecraft.util.Arm;
import dev.byakushiki.avatar.client.HandLink;
import dev.byakushiki.avatar.client.Petting;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Renders animated Bedrock .geo.json models in place of vanilla player skins.
 */
public final class BedrockEntityRenderer {

    private static final Map<UUID, AnimRuntimeState> STATES = new HashMap<>();
    private static final String[] PRE_PARALLELS = {
            "pre_parallel0", "pre_parallel1", "pre_parallel2", "pre_parallel3",
            "pre_parallel4", "pre_parallel5", "pre_parallel6", "pre_parallel7"
    };
    private static final String[] PARALLELS = {
            "parallel0", "parallel1", "parallel2", "parallel3",
            "parallel4", "parallel5", "parallel6", "parallel7"
    };

    private BedrockEntityRenderer() {}

    public static void clearStates() {
        STATES.clear();
    }

    private static final class BonePose {
        float posX, posY, posZ;
        float rotX, rotY, rotZ;
        float scaleX = 1, scaleY = 1, scaleZ = 1;
        boolean hidden;

        void copy(BonePose p) {
            posX=p.posX; posY=p.posY; posZ=p.posZ;
            rotX=p.rotX; rotY=p.rotY; rotZ=p.rotZ;
            scaleX=p.scaleX; scaleY=p.scaleY; scaleZ=p.scaleZ;
        }

        void transition(BonePose from,float t) {
            posX=MathHelper.lerp(t,from.posX,posX);
            posY=MathHelper.lerp(t,from.posY,posY);
            posZ=MathHelper.lerp(t,from.posZ,posZ);
            rotX=MathHelper.lerpAngleDegrees(t,from.rotX,rotX);
            rotY=MathHelper.lerpAngleDegrees(t,from.rotY,rotY);
            rotZ=MathHelper.lerpAngleDegrees(t,from.rotZ,rotZ);
            // Zero scales are visibility switches, not transitions.
            if (from.scaleX*scaleX>0) scaleX=MathHelper.lerp(t,from.scaleX,scaleX);
            if (from.scaleY*scaleY>0) scaleY=MathHelper.lerp(t,from.scaleY,scaleY);
            if (from.scaleZ*scaleZ>0) scaleZ=MathHelper.lerp(t,from.scaleZ,scaleZ);
        }

        void reset(BedrockModelData.BoneDef def) {
            posX = posY = posZ = 0.0f;
            rotX = def.rotX;
            rotY = def.rotY;
            rotZ = def.rotZ;
            scaleX = scaleY = scaleZ = 1.0f;
            hidden = false;
        }
    }

    private static final class AnimRuntimeState {
        final IdleMotion idle;
        AnimRuntimeState(UUID uuid) { idle=new IdleMotion(uuid.hashCode()); }
        final MolangEvaluator.Context molang = new MolangEvaluator.Context();
        final Map<String, BonePose> poses = new HashMap<>();
        final Map<String,BonePose> previous=new HashMap<>();
        String manual="";
        double manualStart,transitionStart;
        boolean restart;
        String activeMainAnim = "";
        double mainStart;
        double overlayStart;
        String activeOverlay = "";
        float prevBodyYaw = Float.NaN;
        double prevTimeSec = 0.0;
        String varsModelId = "";
    }

    private static AnimRuntimeState runtime(UUID uuid,BedrockAsset model) {
        AnimRuntimeState state = STATES.get(uuid);
        if (state==null || !model.id.equals(state.varsModelId)) {
            state = new AnimRuntimeState(uuid);
            STATES.put(uuid, state);
            state.molang.vars.putAll(model.config.defaultVars);
            state.varsModelId = model.id;
        }
        return state;
    }

    public static boolean play(UUID uuid,BedrockAsset model,String clip,double time) {
        if (!clip.isEmpty() && !model.animations.containsKey(clip)) return false;
        var state=runtime(uuid,model);
        state.manual=clip;
        state.manualStart=time;
        state.restart=true;
        return true;
    }

    public static void forget(UUID uuid) { STATES.remove(uuid); }

    public static IdleMotion idle(UUID uuid,BedrockAsset model) { return runtime(uuid,model).idle; }

    public static void render(AbstractClientPlayerEntity entity,
                              BedrockAsset model,
                              int expressionId,
                              String customPose,
                              float tickDelta,
                              MatrixStack matrices,
                              VertexConsumerProvider vertexConsumers,
                              int light) {
        if (model.textureId == null) {
            return;
        }

        AnimRuntimeState state=runtime(entity.getUuid(),model);
        state.molang.vars.put("v.exp", (double) expressionId);

        var look=BotLook.sample(entity,tickDelta);
        if (look==null) return;
        float bodyYaw=look.body();
        double nowSec = (entity.age + (double)tickDelta) / 20.0;
        float headYaw=look.head();
        String mood=state.idle.observe(entity,look,tickDelta);
        state.idle.turning(nowSec,bodyYaw,headYaw);
        double dt = Math.max(0.001, nowSec - state.prevTimeSec);
        double yawSpeed = Float.isNaN(state.prevBodyYaw) ? 0.0 : MathHelper.wrapDegrees(bodyYaw - state.prevBodyYaw) / dt;
        state.prevBodyYaw = bodyYaw;
        state.prevTimeSec = nowSec;

        String mainAnimName = selectMainAnimation(entity, model, customPose);
        var manual=model.animations.get(state.manual);
        if (manual!=null) {
            if (manual.loopMode==BedrockModelData.LoopMode.ONCE && manual.length>0 &&
                    nowSec-state.manualStart>=manual.length) state.manual="";
            else mainAnimName=state.manual;
        }

        String overlayAnim = selectOverlayAnimation(entity, model);
        if (state.restart || !mainAnimName.equals(state.activeMainAnim) || !overlayAnim.equals(state.activeOverlay)) {
            for (var entry:state.poses.entrySet())
                state.previous.computeIfAbsent(entry.getKey(),k->new BonePose()).copy(entry.getValue());
            state.transitionStart=nowSec;
        }
        if (state.restart || !mainAnimName.equals(state.activeMainAnim)) {
            state.restart=false;
            state.activeMainAnim = mainAnimName;
            state.mainStart = nowSec;
        }

        if (!overlayAnim.equals(state.activeOverlay)) {
            state.activeOverlay = overlayAnim;
            state.overlayStart = nowSec;
        }

        // Reset poses to geometry bind pose
        for (BedrockModelData.BoneDef bone : model.geometry.bonesByName.values()) {
            BonePose pose = state.poses.computeIfAbsent(bone.name, k -> new BonePose());
            pose.reset(bone);
            if (bone.hidden || model.config.hiddenBones.contains(bone.name)
                    || "Backgrounds".equals(bone.name)
                    || "Background1".equals(bone.name)
                    || "gui".equals(bone.name)) {
                pose.hidden = true;
            }
        }

        double mainTimeSec = Math.max(0, nowSec - (state.manual.isEmpty() ? state.mainStart : state.manualStart));
        double overlayTimeSec = Math.max(0, nowSec - state.overlayStart);
        double globalTimeSec = nowSec;

        state.molang.updateFromEntity(entity, tickDelta, globalTimeSec, yawSpeed);
        float tracking=1-HugScreen.paired(entity);
        state.molang.headYaw=MathHelper.wrapDegrees(headYaw-bodyYaw)*tracking;
        state.molang.headPitch=look.pitch()*tracking;

        // Evaluate base motion animation first so molang3 sets v.s/v.f for physics pre_parallel2
        if (!mainAnimName.isEmpty()) {
            BedrockModelData.AnimationDef mainDef = model.animations.get(mainAnimName);
            if (mainDef != null) {
                state.molang.animTime = computeAnimTime(mainDef, mainTimeSec);
                applyAnimation(mainDef, state.molang, state.poses, false);
            }
        } else {
            applyProceduralFallback(entity,tickDelta,state.poses,look);
        }

        var blink = model.animations.get("blink");
        float closed=HugScreen.blink();
        // Apply pre_parallel layers (ear wiggle, hair/tail physics, blinking, background hiding)
        for (String name : PRE_PARALLELS) {
            BedrockModelData.AnimationDef pre = model.animations.get(name);
            if (pre != null) {
                state.molang.animTime = computeAnimTime(pre, globalTimeSec);
                // Some packs (Siya) have a separate looping eyelid layer, with
                // the first closed key near the start and a long quiet interval.
                if(closed>0 && blink==null && pre.bones.containsKey("RightEyelid")) {
                    var lid=pre.bones.get("LeftEyelid");
                    if(lid!=null && lid.scale!=null && lid.scale.keyframes.size()>=3)
                        state.molang.animTime=closed*lid.scale.keyframes.get(1).time();
                }
                applyAnimation(pre, state.molang, state.poses, true);
            }
        }

        float blinkTime=blink==null ? -1 : closed>0 ? blink.length*.5f*closed : state.idle.blink(nowSec,blink.length);
        if (blinkTime>=0 && !entity.isSleeping() && state.manual.isEmpty() && !"blink".equals(mainAnimName)) {
            state.molang.animTime=blinkTime;
            applyAnimation(blink,state.molang,state.poses,true);
        }

        // Action overlay (swing_hand, attacked, use_mainhand, use_offhand)
        if (!overlayAnim.isEmpty()) {
            BedrockModelData.AnimationDef ov = model.animations.get(overlayAnim);
            if (ov != null) {
                state.molang.animTime = computeAnimTime(ov, overlayTimeSec);
                applyAnimation(ov, state.molang, state.poses, true);
            }
        }

        // Apply parallel layers (eye tracking, FOX form switch, expressions)
        for (String name : PARALLELS) {
            BedrockModelData.AnimationDef par = model.animations.get(name);
            if (par != null) {
                state.molang.animTime = computeAnimTime(par, globalTimeSec);
                applyAnimation(par, state.molang, state.poses, true);
            }
        }

        if (overlayAnim.isEmpty() && !entity.isSleeping()) {
            applyHandPose(entity,state.poses,Arm.RIGHT,tickDelta);
            applyHandPose(entity,state.poses,Arm.LEFT,tickDelta);
        }
        float blend=Math.clamp((float)((nowSec-state.transitionStart)/.15),0,1);
        if (blend<1) {
            for (var entry:state.previous.entrySet()) {
                state.poses.get(entry.getKey()).transition(entry.getValue(),blend*blend*(3-2*blend));
            }
        }

        var gesture=InteractionPose.get(entity);
        var hand=state.poses.getOrDefault("RightArm",state.poses.get("rightarm"));
        var headPose=state.poses.getOrDefault("Head",state.poses.get("head"));
        if (hand!=null) hand.rotX-=gesture.arm();
        if (headPose!=null && gesture.pet()!=null) {
            headPose.rotZ+=gesture.pet().roll();
            headPose.rotX+=gesture.pet().pitch();
            headPose.rotY+=gesture.pet().yaw();
            headPose.posY-=16*gesture.pet().drop();
        }
        var occupied=dev.byakushiki.avatar.client.HandLink.occupied(entity);
        boolean resting=entity.isAlive() && entity.isOnGround() && !entity.hasVehicle()
                && entity.getPose()==net.minecraft.entity.EntityPose.STANDING
                && !entity.isUsingItem() && !entity.handSwinging && occupied==null
                && gesture==InteractionPose.NONE && state.manual.isEmpty() && overlayAnim.isEmpty()
                && (mainAnimName.isEmpty() || mainAnimName.equals("idle"));
        float walk=entity.limbAnimator.getSpeed(tickDelta)*3;
        var idle=state.idle.sample(nowSec,resting ? 1-Math.max(0,walk-.12f)/.88f : 0,mainAnimName.equals("idle"),
                !resting ? "действие или смена позы" : expressionId!=0 || !mood.isEmpty() && !mood.equals("neutral") ? "эмоция" : null,
                !entity.getMainHandStack().isEmpty() || !entity.getOffHandStack().isEmpty());
        dev.byakushiki.avatar.client.HandLink.begin(entity,matrices);
        // Render geometry tree
        matrices.push();
        matrices.translate(0.0, model.config.yOffset, 0.0);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(180.0F - bodyYaw));
        float s = model.config.scale / 16.0F;
        matrices.scale(s, s, s);

        RenderLayer layer = RenderLayer.getEntityTranslucent(model.textureId);
        int overlay = OverlayTexture.packUv(OverlayTexture.getU(0.0F), OverlayTexture.getV(entity.hurtTime > 0 || entity.deathTime > 0));

        var hands=new HandAnchors();
        for (BedrockModelData.BoneDef root : model.geometry.roots) {
            renderBoneRecursive(root, 0.0f, 0.0f, 0.0f, state.poses, model.config, hands, gesture.pet()!=null && Petting.active(), false, occupied, idle, 0,
                    matrices, layer, vertexConsumers, light, overlay);
        }

        matrices.pop();
        renderHand(entity,Arm.RIGHT,hands,matrices,vertexConsumers,light,overlay);
        renderHand(entity,Arm.LEFT,hands,matrices,vertexConsumers,light,overlay);
    }

    private static BedrockModelData.BoneDef child(BedrockModelData.BoneDef bone,String name) {
        for (var child:bone.children) if (child.name.equalsIgnoreCase(name)) return child;
        return null;
    }

    /** The hand pivot is the palm centre on articulated rigs. Ignore decorative or zero-length pivots. */
    public static float handLength(BedrockModelData.BoneDef bone,String prefix,float fallback) {
        var palm=child(bone,prefix+"Hand");
        if (palm==null) palm=child(bone,prefix+"HandLocator");
        if (palm==null) return fallback;
        float length=bone.pivotY-palm.pivotY;
        return length>=2 && length<=16 ? length : fallback;
    }

    private static void renderBoneRecursive(BedrockModelData.BoneDef bone,
                                            float parentPivotX, float parentPivotY, float parentPivotZ,
                                            Map<String, BonePose> poses,
                                            BedrockModelConfig config,
                                            HandAnchors hands, boolean petting, boolean parentHair, Arm occupied,
                                            IdleMotion.Pose idle, int idleParents,
                                            MatrixStack matrices,
                                            RenderLayer layer,
                                            VertexConsumerProvider consumers,
                                            int light, int overlay) {
        BonePose pose = poses.get(bone.name);
        if (pose != null && (pose.hidden
                || Math.abs(pose.scaleX) < 1.0e-4f
                || Math.abs(pose.scaleY) < 1.0e-4f
                || Math.abs(pose.scaleZ) < 1.0e-4f)) {
            return;
        }

        matrices.push();

        // Translate to bone pivot relative to parent pivot (X negated into right-handed world space)
        float relPx = -(bone.pivotX - parentPivotX);
        float relPy = bone.pivotY - parentPivotY;
        float relPz = bone.pivotZ - parentPivotZ;
        matrices.translate(relPx, relPy, relPz);
        if (idle!=IdleMotion.Pose.REST)
            idleParents=idle.apply(matrices,HandAnchors.key(bone.name),idleParents,0,0,0);

        if (pose != null) {
            if (pose.posX != 0 || pose.posY != 0 || pose.posZ != 0) {
                matrices.translate(-pose.posX, pose.posY, pose.posZ);
            }
            applyBedrockRotation(matrices, pose.rotX, pose.rotY, pose.rotZ);
            if (pose.scaleX != 1.0f || pose.scaleY != 1.0f || pose.scaleZ != 1.0f) {
                matrices.scale(pose.scaleX, pose.scaleY, pose.scaleZ);
            }
        } else {
            applyBedrockRotation(matrices, bone.rotX, bone.rotY, bone.rotZ);
        }

        if (HugScreen.tracking()) {
            String key=HandAnchors.key(bone.name);
            org.joml.Vector3f palm=null;
            float elbow=0;
            if(key.equals("leftarm") || key.equals("rightarm")) {
                String prefix=key.equals("leftarm")?"Left":"Right";
                var lower=child(bone,prefix+"ForeArm");
                if(lower!=null) elbow=Math.clamp(bone.pivotY-lower.pivotY,2,9);
                float length=lower==null?handLength(bone,prefix,10):elbow+handLength(lower,prefix,5.25f);
                palm=new org.joml.Vector3f(0,-length,0);
            }
            HugScreen.bone(matrices,key,palm,elbow);
        }
        if (petting && bone.name.equalsIgnoreCase("head"))
            dev.byakushiki.avatar.client.Petting.sampleHead(matrices,0,0,0);
        if (occupied!=null) {
            String prefix=occupied==Arm.RIGHT?"Right":"Left";
            if (bone.name.equalsIgnoreCase(prefix+"Arm")) {
                var forearm=child(bone,prefix+"ForeArm");
                float elbow=forearm==null?0:Math.clamp(bone.pivotY-forearm.pivotY,2,9);
                float length=forearm==null?handLength(bone,prefix,10):elbow+handLength(forearm,prefix,5.25f);
                HandLink.aim(matrices,0,0,0,length,false,elbow);
            } else if (bone.name.equalsIgnoreCase(prefix+"ForeArm")) {
                HandLink.aim(matrices,0,0,0,handLength(bone,prefix,5.25f),true,0);
            } else if (bone.name.equalsIgnoreCase(prefix+"Hand")) {
                HandLink.capturePalm(matrices);
            }
        }
        boolean hair=petting && (parentHair || Petting.hair(HandAnchors.key(bone.name)));
        boolean head=petting && bone.name.equalsIgnoreCase("head");
        if (hair && !parentHair) Petting.soften(matrices);
        // Held item attachment at hand locators
        captureHands(bone,config,hands,matrices);

        // Render cubes inside this bone (cube coordinates are in Bedrock model space)
        if (!bone.cubes.isEmpty()) {
            VertexConsumer buffer = consumers.getBuffer(layer);
            matrices.push();
            matrices.translate(bone.pivotX, -bone.pivotY, -bone.pivotZ);
            for (BedrockModelData.CubeDef cube : bone.cubes) {
                renderCube(cube, matrices, buffer, light, overlay,head,hair);
            }
            matrices.pop();
        }

        for (BedrockModelData.BoneDef child : bone.children) {
            renderBoneRecursive(child, bone.pivotX, bone.pivotY, bone.pivotZ, poses, config, hands, petting, hair, occupied, idle, idleParents,
                    matrices, layer, consumers, light, overlay);
        }

        matrices.pop();
    }

    public static void captureHands(BedrockModelData.BoneDef bone,BedrockModelConfig config,
                                    HandAnchors hands,MatrixStack matrices) {
        hands.capture(HandAnchors.key(bone.name),matrices,0,0,0,bone.name.equals(config.heldItemLeftBone),
                bone.name.equals(config.heldItemRightBone));
        for (var locator:bone.locators) {
            var p=locator.position();
            var r=locator.rotation();
            matrices.push();
            matrices.translate(bone.pivotX-p[0],p[1]-bone.pivotY,p[2]-bone.pivotZ);
            applyBedrockRotation(matrices,r[0],r[1],r[2]);
            hands.capture(HandAnchors.key(locator.name()),matrices,0,0,0,locator.name().equals(config.heldItemLeftBone),
                    locator.name().equals(config.heldItemRightBone));
            matrices.pop();
        }
    }

    private static void renderHand(AbstractClientPlayerEntity entity,Arm arm,HandAnchors hands,
                                   MatrixStack matrices,VertexConsumerProvider consumers,int light,int overlay) {
        if (dev.byakushiki.avatar.client.HandLink.occupied(entity)==arm) return;
        var stack=HandAnchors.mainHand(arm,entity.getMainArm()) ? entity.getMainHandStack() : entity.getOffHandStack();
        if (stack.isEmpty() || !hands.push(arm,matrices)) return;
        try {
            boolean left=arm==Arm.LEFT;
            MinecraftClient.getInstance().getItemRenderer().renderItem(entity,stack,
                    left ? ModelTransformationMode.THIRD_PERSON_LEFT_HAND : ModelTransformationMode.THIRD_PERSON_RIGHT_HAND,
                    left,matrices,consumers,entity.getWorld(),light,overlay,entity.getId());
        } finally {
            matrices.pop();
        }
    }

    private static void renderCube(BedrockModelData.CubeDef cube, MatrixStack matrices,
                                   VertexConsumer buffer, int light, int overlay,boolean head,boolean hair) {
        boolean rotated = cube.hasRotation && (cube.rotX != 0 || cube.rotY != 0 || cube.rotZ != 0);
        if (rotated) {
            matrices.push();
            matrices.translate(-cube.pivotX, cube.pivotY, cube.pivotZ);
            applyBedrockRotation(matrices, cube.rotX, cube.rotY, cube.rotZ);
            matrices.translate(cube.pivotX, -cube.pivotY, -cube.pivotZ);
        }

        Matrix4f posMat = matrices.peek().getPositionMatrix();
        Matrix3f normMat = matrices.peek().getNormalMatrix();
        Vector3f normalVec = new Vector3f();

        for (BedrockModelData.FaceQuad quad : cube.quads) {
            normalVec.set(quad.nx(), quad.ny(), quad.nz()).mul(normMat).normalize();
            var surface=HugScreen.surface();
            int corner=0;
            for (BedrockModelData.QuadVertex v : quad.vertices()) {
                if(surface!=null && corner<4) surface.vertex(posMat,corner++,v.x(),v.y(),v.z());
                if (head || hair) Petting.hairVertex(posMat,v.x(),v.y(),v.z(),hair);
                if (hair) {
                    var p=Petting.compressed(posMat,v.x(),v.y(),v.z());
                    buffer.vertex(p.x,p.y,p.z);
                } else buffer.vertex(posMat,v.x(),v.y(),v.z());
                buffer.color(255, 255, 255, 255)
                        .texture(v.u(), v.v())
                        .overlay(overlay)
                        .light(light)
                        .normal(normalVec.x, normalVec.y, normalVec.z);
            }
        }

        if (rotated) {
            matrices.pop();
        }
    }

    private static void applyBedrockRotation(MatrixStack matrices, float rx, float ry, float rz) {
        if (rz != 0.0f) matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(rz));
        if (ry != 0.0f) matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-ry));
        if (rx != 0.0f) matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-rx));
    }

    private static double computeAnimTime(BedrockModelData.AnimationDef anim, double elapsedSec) {
        if (anim.length <= 1.0e-5f) {
            return elapsedSec;
        }
        return switch (anim.loopMode) {
            case LOOP -> elapsedSec % anim.length;
            case HOLD_ON_LAST_FRAME -> Math.min(elapsedSec, anim.length);
            case ONCE -> Math.min(elapsedSec, anim.length);
        };
    }

    private static void applyAnimation(BedrockModelData.AnimationDef anim,
                                       MolangEvaluator.Context ctx,
                                       Map<String, BonePose> poses,
                                       boolean additiveOverlay) {
        float t = (float) ctx.animTime;
        float[] tmp = new float[3];
        for (BedrockModelData.TimedScript script : anim.scripts) {
            if (Math.abs(t - script.time()) < 0.05f || t >= script.time()) {
                script.expr().eval(ctx);
            }
        }
        for (Map.Entry<String, BedrockModelData.BoneAnimation> entry : anim.bones.entrySet()) {
            BonePose pose = poses.get(entry.getKey());
            if (pose == null) continue;
            BedrockModelData.BoneAnimation ba = entry.getValue();
            if (ba.position != null) {
                sampleChannel(ba.position, t, ctx, tmp);
                if (additiveOverlay) {
                    pose.posX += tmp[0];
                    pose.posY += tmp[1];
                    pose.posZ += tmp[2];
                } else {
                    pose.posX = tmp[0];
                    pose.posY = tmp[1];
                    pose.posZ = tmp[2];
                }
            }
            if (ba.rotation != null) {
                sampleChannel(ba.rotation, t, ctx, tmp);
                pose.rotX += tmp[0];
                pose.rotY += tmp[1];
                pose.rotZ += tmp[2];
            }
            if (ba.scale != null) {
                sampleChannel(ba.scale, t, ctx, tmp);
                pose.scaleX *= tmp[0];
                pose.scaleY *= tmp[1];
                pose.scaleZ *= tmp[2];
            }
        }
    }

    public static void sampleChannel(BedrockModelData.BoneChannel ch, float t, MolangEvaluator.Context ctx, float[] out) {
        if (ch.constant) {
            ch.constantValue.eval(ctx, out);
            return;
        }
        List<BedrockModelData.Keyframe> kfs = ch.keyframes;
        int n = kfs.size();
        if (n == 0) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        if (t < kfs.getFirst().time()) {
            kfs.getFirst().pre().eval(ctx,out);
            return;
        }
        if (n == 1 || t == kfs.get(0).time()) {
            kfs.get(0).post().eval(ctx, out);
            return;
        }
        if (t >= kfs.get(n - 1).time()) {
            kfs.get(n - 1).post().eval(ctx, out);
            return;
        }

        int i = 0;
        while (i + 1 < n && kfs.get(i + 1).time() <= t) {
            i++;
        }
        BedrockModelData.Keyframe k1 = kfs.get(i);
        BedrockModelData.Keyframe k2 = kfs.get(i + 1);
        float span = Math.max(1.0e-5f, k2.time() - k1.time());
        float alpha = (t - k1.time()) / span;

        float[] p1 = new float[3];
        float[] p2 = new float[3];
        k1.post().eval(ctx, p1);
        k2.pre().eval(ctx, p2);

        if ((k1.catmullRom() || k2.catmullRom()) && n >= 2) {
            float[] p0 = new float[3];
            float[] p3 = new float[3];
            kfs.get(Math.max(0, i - 1)).post().eval(ctx, p0);
            kfs.get(Math.min(n - 1, i + 2)).pre().eval(ctx, p3);
            for (int c = 0; c < 3; c++) {
                out[c] = catmullRom(p0[c], p1[c], p2[c], p3[c], alpha);
            }
        } else {
            for (int c = 0; c < 3; c++) {
                out[c] = p1[c] + (p2[c] - p1[c]) * alpha;
            }
        }
    }

    private static float catmullRom(float p0, float p1, float p2, float p3, float t) {
        float t2 = t * t;
        float t3 = t2 * t;
        return 0.5f * ((2.0f * p1)
                + (-p0 + p2) * t
                + (2.0f * p0 - 5.0f * p1 + 4.0f * p2 - p3) * t2
                + (-p0 + 3.0f * p1 - 3.0f * p2 + p3) * t3);
    }

    private static String selectMainAnimation(AbstractClientPlayerEntity entity, BedrockAsset model, String customPose) {
        List<String> candidates = new ArrayList<>();
        double dx = entity.getX() - entity.prevX;
        double dz = entity.getZ() - entity.prevZ;
        double horizSpeed = Math.sqrt(dx * dx + dz * dz) * 20.0;
        double vertSpeed = (entity.getY() - entity.prevY) * 20.0;

        if (!entity.isAlive()) {
            candidates.add("death");
        } else if (entity.isSleeping()) {
            candidates.add("sleep");
        } else if (entity.hasVehicle()) {
            candidates.add("ride");
            candidates.add("sit");
        } else if (entity.isClimbing()) {
            if (vertSpeed > 0.4) candidates.add("ladder_up");
            else if (vertSpeed < -0.4) candidates.add("ladder_down");
            else candidates.add("ladder_stillness");
            candidates.add("climb");
            candidates.add("climbing");
        } else if (entity.isSwimming()) {
            candidates.add("swim");
        } else if (entity.isTouchingWater()) {
            candidates.add("swim_stand");
            candidates.add("swim");
        } else if (!entity.isOnGround() && entity.fallDistance > 0.7f) {
            candidates.add("jump");
            candidates.add("fly");
        } else if (entity.isInSneakingPose() || entity.isSneaking()) {
            if (horizSpeed > 0.15) candidates.add("sneaking");
            candidates.add("sneak");
        } else if (entity.isSprinting() || horizSpeed > 4.6) {
            candidates.add("run");
            candidates.add("walk");
        } else if (horizSpeed > 0.15) {
            candidates.add("walk");
        } else if (customPose != null && !customPose.isBlank()) {
            candidates.add(customPose);
        }
        if (entity.isSneaking()) candidates.add("crouch");
        candidates.add("idle");

        for (String name : candidates) {
            if (model.animations.containsKey(name)) {
                return name;
            }
        }
        return "";
    }

    private static String selectOverlayAnimation(AbstractClientPlayerEntity entity, BedrockAsset model) {
        if (entity.hurtTime > 0 && model.animations.containsKey("attacked")) {
            return "attacked";
        }
        if (entity.handSwingProgress > 0.0f && model.animations.containsKey("swing_hand")) {
            return "swing_hand";
        }
        if (entity.isUsingItem()) {
            String key = entity.getActiveHand() == net.minecraft.util.Hand.OFF_HAND ? "use_offhand" : "use_mainhand";
            if (model.animations.containsKey(key)) return key;
        }
        return "";
    }

    private static void applyHandPose(AbstractClientPlayerEntity entity,Map<String,BonePose> poses,Arm side,float delta) {
        boolean main=HandAnchors.mainHand(side,entity.getMainArm());
        var item=main ? entity.getMainHandStack() : entity.getOffHandStack();
        String key=side==Arm.LEFT ? "LeftArm" : "RightArm";
        var pose=poses.getOrDefault(key,poses.get(key.toLowerCase(java.util.Locale.ROOT)));
        if (pose==null) return;
        var hand=main ? net.minecraft.util.Hand.MAIN_HAND : net.minecraft.util.Hand.OFF_HAND;
        if (!item.isEmpty()) {
            pose.rotX=pose.rotX*.55f-17;
            if (entity.isUsingItem() && entity.getActiveHand()==hand) {
                pose.rotX=-68+entity.getPitch(delta)*.5f;
                pose.rotY+=side==Arm.LEFT ? 18 : -18;
            }
        }
        if (entity.handSwinging && entity.preferredHand==hand)
            pose.rotX-=55*(float)Math.sin(Math.PI*entity.getHandSwingProgress(delta));
    }

    private static void applyProceduralFallback(AbstractClientPlayerEntity entity,float tickDelta,Map<String,BonePose> poses,BotLook.Frame look) {
        float tracking=1-HugScreen.paired(entity);
        float pitch=look.pitch()*tracking;
        float yawDelta=MathHelper.wrapDegrees(look.head()-look.body())*tracking;

        BonePose head = poses.getOrDefault("Head",poses.get("head"));
        if (head != null) {
            head.rotY += yawDelta;
            head.rotX += pitch;
        }
        float limbPos = entity.limbAnimator.getPos(tickDelta);
        float limbSpeed = entity.limbAnimator.getSpeed(tickDelta);
        float swing = MathHelper.cos(limbPos * 0.6662F) * 40.0F * limbSpeed;
        BonePose ra = poses.getOrDefault("RightArm",poses.get("rightarm"));
        BonePose la = poses.getOrDefault("LeftArm",poses.get("leftarm"));
        BonePose rl = poses.getOrDefault("RightLeg",poses.get("rightleg"));
        BonePose ll = poses.getOrDefault("LeftLeg",poses.get("leftleg"));
        if (ra != null) ra.rotX -= swing;
        if (la != null) la.rotX += swing;
        if (rl != null) rl.rotX += swing;
        if (ll != null) ll.rotX -= swing;
    }
}
