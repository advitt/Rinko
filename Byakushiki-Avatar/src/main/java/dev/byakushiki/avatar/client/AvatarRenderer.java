package dev.byakushiki.avatar.client;

import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.*;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.*;

final class AvatarRenderer {
    // Corners use bits X=1, Y=2, Z=4. Each face starts at its upper-left UV.
    private static final int[][] CORNERS = {{3,2,0,1},{7,3,1,5},{6,7,5,4},{2,6,4,0},{2,3,7,6},{4,5,1,0}};
    private static final int[][] NORMAL = {{0,0,-1},{1,0,0},{0,0,1},{-1,0,0},{0,1,0},{0,-1,0}};
    private static final float RAD = (float)Math.PI / 180;
    record Motion(float seconds, float walk, boolean sprint, float gazeX, float gazeY, String pose, boolean sitting, boolean airborne,
                  String posture,boolean hurt) {
        Motion(float seconds,float walk,boolean sprint,float gazeX,float gazeY,String pose,boolean sitting,boolean airborne) {
            this(seconds,walk,sprint,gazeX,gazeY,pose,sitting,airborne,
                    sitting ? "SITTING" : airborne ? "AIRBORNE" : pose,false);
        }
    }

    private static Rig.Point degrees(ModelPart p) {
        return new Rig.Point(-p.pitch/RAD,-p.yaw/RAD,p.roll/RAD);
    }

    private static ModelPart part(String name, BipedEntityModel<?> pose) {
        return switch (name) {
            case "head", "bipedhead" -> pose.head;
            case "body", "torso", "bipedbody" -> pose.body;
            case "leftarm", "armleft", "armleftupper", "bipedleftarm" -> pose.leftArm;
            case "rightarm", "armright", "armrightupper", "bipedrightarm" -> pose.rightArm;
            case "leftleg", "legleft", "legleftupper", "bipedleftleg" -> pose.leftLeg;
            case "rightleg", "legright", "legrightupper", "bipedrightleg" -> pose.rightLeg;
            default -> null;
        };
    }

    static void render(Rig rig, List<Identifier> textures, BipedEntityModel<?> pose, MatrixStack matrices,
                       VertexConsumerProvider buffers, int light, int overlay, int color, Motion motion,AvatarState state,AvatarPhysics.Input movement) {
        renderGeometry(rig,pose,matrices,(i,emissive)->buffers.getBuffer(
                emissive ? RenderLayer.getEntityTranslucentEmissive(textures.get(i)) :
                        RenderLayer.getEntityCutoutNoCull(textures.get(i))),
                light,overlay,color,motion,state,movement);
    }

    interface Buffers { VertexConsumer get(int texture,boolean emissive); }

    static void renderGeometry(Rig rig,BipedEntityModel<?> pose,MatrixStack matrices,
                               Buffers buffers,int light,int overlay,int color,Motion motion,AvatarState state) {
        renderGeometry(rig,pose,matrices,buffers,light,overlay,color,motion,state,null);
    }

    static void renderGeometry(Rig rig,BipedEntityModel<?> pose,MatrixStack matrices,
                               Buffers buffers,int light,int overlay,int color,Motion motion,AvatarState state,
                               AvatarPhysics.Input movement) {
        matrices.push();
        float torso=pose.body.pitch,left=pose.leftArm.pitch,right=pose.rightArm.pitch;
        try {
            // BipedEntityModel adds an instant bend before rendering. The custom
            // rig owns this motion, including both transitions and any authored clip.
            if (pose.sneaking) {
                pose.body.pitch=0;
                pose.leftArm.pitch-=.4f;
                pose.rightArm.pitch-=.4f;
            }
            matrices.translate(0,1.5,0);
            matrices.scale(-1f/16,-1f/16,1f/16);
            var lua = rig.lua();
            var frame = lua.frame(motion.pose(),Map.of("vanilla_model.RIGHT_LEG",degrees(pose.rightLeg),
                    "vanilla_model.LEFT_LEG",degrees(pose.leftLeg),"vanilla_model.RIGHT_ARM",degrees(pose.rightArm),
                    "vanilla_model.LEFT_ARM",degrees(pose.leftArm),"vanilla_model.HEAD",degrees(pose.head)),motion.seconds(),state.equipment);
            frame.interaction=state.interaction;
            frame.heldArm=state.heldArm;
            frame.palms=state.palms;
            state.apply(frame);
            if (movement!=null) state.idle.turning(movement.time(),movement.bodyYaw(),movement.headYaw());
            state.mixer.mix(state,frame,motion);
            state.applyPhysics(frame,movement);
            state.hands.clear();
            frame.hands=state.hands;
            int used=state.used;
            for (int i=0; i<rig.images().size(); i++) {
                if ((used & (1<<i))==0) continue;
                var out = buffers.get(state.texture(i),false);
                draw(rig.root(), pose, matrices, out, i, light, overlay, color, 0, 0, motion,frame,lua.model);
                frame.hands=null;
                Integer glow=state.emissive.get(i);
                if (state.glow && glow!=null) {
                    draw(rig.root(),pose,matrices,buffers.get(glow,true),i,LightmapTextureManager.MAX_LIGHT_COORDINATE,
                            overlay,color,0,0,motion,frame,lua.model);
                }
            }
        } finally {
            pose.body.pitch=torso;
            pose.leftArm.pitch=left;
            pose.rightArm.pitch=right;
            matrices.pop();
        }
    }

    private static void transform(MatrixStack m, Rig.Point p, Rig.Point r, ModelPart part, float amount) {
        m.translate(p.x(),p.y(),p.z());
        if (part != null) m.multiply(new Quaternionf().rotationZYX(part.roll*amount,-part.yaw*amount,-part.pitch*amount));
        if (r.x()!=0 || r.y()!=0 || r.z()!=0) m.multiply(new Quaternionf().rotationZYX(r.z()*RAD,r.y()*RAD,r.x()*RAD));
        m.translate(-p.x(),-p.y(),-p.z());
    }

    // Figura arms may be empty groups with a rotated limb inside (e.g. Aria).
    // The item pivot sits in front of the palm, so prefer the actual arm cuboid.
    static Vector3f palmOffset(Rig.Bone arm) {
        var p=arm.pivot();
        var local=new MatrixStack();
        var palm=new Vector3f();
        if (findPalm(arm,local,palm,5,0)>5) {
            palm.sub(p.x(),p.y(),p.z());
            if (palm.lengthSquared()>=16 && palm.lengthSquared()<=196) return palm;
        }
        for (var child:arm.children()) {
            if (!child.key().endsWith("itempivot")) continue;
            var q=child.pivot();
            palm.set(q.x()-p.x(),q.y()-p.y(),q.z()-p.z());
            if (palm.lengthSquared()>=16 && palm.lengthSquared()<=196) return palm;
        }
        return palm.set(0,-9,0);
    }

    private static float findPalm(Rig.Bone bone,MatrixStack local,Vector3f palm,float longest,int depth) {
        for (var cube:bone.cubes()) {
            var a=cube.from();
            var b=cube.to();
            float length=Math.abs(b.y()-a.y());
            if (length<=longest || length>16) continue;
            longest=length;
            local.push();
            transform(local,cube.pivot(),cube.rotation(),null,1);
            palm.set((a.x()+b.x())*.5f,Math.min(a.y(),b.y())+1,(a.z()+b.z())*.5f);
            local.peek().getPositionMatrix().transformPosition(palm);
            local.pop();
        }
        if (depth<2) for (var child:bone.children()) {
            if (child.key().endsWith("itempivot")) continue;
            local.push();
            transform(local,child.pivot(),child.rotation(),null,1);
            longest=findPalm(child,local,palm,longest,depth+1);
            local.pop();
        }
        return longest;
    }

    record Pose(Rig.Point position,Rig.Point rotation,Rig.Point scale,float override) {
        boolean hidden() {
            return scale!=null && (Math.abs(scale.x())<.0001f || Math.abs(scale.y())<.0001f || Math.abs(scale.z())<.0001f);
        }
    }
    private static final Pose REST=new Pose(null,null,null,0);

    static Pose blend(Rig.Bone bone,FiguraLua.Frame frame,boolean busy) {
        if (bone.tracks().isEmpty()) return REST;
        float px=0,py=0,pz=0,rx=0,ry=0,rz=0,sx=1,sy=1,sz=1,override=0;
        for (var track:bone.tracks()) {
            var layer=frame.layers.get(track.name());
            if (layer==null || layer.weight()<=0) continue;
            // Keep the vanilla arm available while the legs follow locomotion clips.
            if (busy && (track.clip()==PoseTrack.Clip.WALK || track.clip()==PoseTrack.Clip.RUN ||
                    track.clip()==PoseTrack.Clip.IDLE || track.clip()==PoseTrack.Clip.SIT)) continue;
            var v=track.sample(layer.seconds(),layer.respectLoop());
            if (v==null) continue;
            float w=layer.weight();
            switch (track.channel()) {
                case "position" -> { px-=w*v.x(); py+=w*v.y(); pz+=w*v.z(); }
                case "rotation" -> {
                    rx-=w*v.x(); ry-=w*v.y(); rz+=w*v.z();
                    if (layer.override()) override+=w;
                }
                case "scale" -> { sx+=w*(v.x()-1); sy+=w*(v.y()-1); sz+=w*(v.z()-1); }
            }
        }
        return new Pose(px==0 && py==0 && pz==0 ? null : new Rig.Point(px,py,pz),
                rx==0 && ry==0 && rz==0 ? null : new Rig.Point(rx,ry,rz),
                sx==1 && sy==1 && sz==1 ? null : new Rig.Point(sx,sy,sz),Math.min(1,override));
    }

    private static final int HAIR=64;

    private static void draw(Rig.Bone bone, BipedEntityModel<?> pose, MatrixStack m, VertexConsumer out,
                             int texture, int light, int overlay, int color, int inherited, int idleParents, Motion motion, FiguraLua.Frame frame,String path) {
        var scripted = frame.parts.get(path);
        if (scripted != null && !scripted.visible) return;
        var part = part(bone.key(),pose);
        if (scripted!=null && scripted.detached && scripted.rot!=null) part=null;
        int bit = part == null ? 0 : part == pose.body ? 1 : part == pose.head ? 2 : part == pose.leftArm ? 4 :
                part == pose.rightArm ? 8 : part == pose.leftLeg ? 16 : 32;
        m.push();

        if (scripted==null || !scripted.detached) {
            var pivot=bone.pivot();
            idleParents=frame.idle.apply(m,bone.key(),idleParents,pivot.x(),pivot.y(),pivot.z());
        }
        if ((inherited & 2) != 0) {
            switch (bone.key()) {
                case "iris", "iris2", "leftiris", "rightiris", "pupil", "leftpupil", "rightpupil", "leye", "reye" -> {
                    float lookX=(float)Math.sin(pose.head.yaw)*.24f;
                    float lookY=-(float)Math.sin(pose.head.pitch)*.2f;
                    m.translate(Math.clamp(lookX,-.4f,.4f),Math.clamp(lookY,-.25f,.25f),0);
                }
            }
        }
        boolean busy=part==pose.leftArm && frame.leftBusy || part==pose.rightArm && frame.rightBusy;
        var mix=frame.poses.get(bone);
        if (mix==null) {
            mix=blend(bone,frame,busy);
            frame.poses.put(bone,mix);
        }
        float vanilla=bit>=4 ? 1-mix.override : 1;
        // Some Lua packs adjust vanilla leg pitch on the same bone. Keep the
        // correction proportional to the leg swing, just like a clip crossfade.
        if (frame.stride!=null && (bit==16 || bit==32) && (inherited & bit)==0)
            vanilla*=frame.stride.legScale(part.pitch);
        if (mix.hidden()) { m.pop(); return; }
        if (mix.position!=null) m.translate(mix.position.x(),mix.position.y(),mix.position.z());
        if (bit==2 && (inherited & bit)==0 && (frame.nod!=0 || frame.tilt!=0))
            transform(m,bone.pivot(),new Rig.Point(frame.nod,0,frame.tilt),null,1);
        if (frame.earDrop!=0 && (bone.key().endsWith("ear") || bone.key().equals("e1") || bone.key().equals("e2"))) {
            transform(m,bone.pivot(),new Rig.Point(0,0,Math.signum(bone.pivot().x())*frame.earDrop),null,1);
        }
        if (scripted!=null) {
            var p=bone.pivot();
            var v=scripted.pos;
            if (v!=null) m.translate(v.x(),v.y(),v.z());
            if (scripted.rot!=null) {
                var rot=scripted.rot;
                if (bit>=4 && vanilla<1) rot=new Rig.Point(rot.x()*vanilla,rot.y()*vanilla,rot.z()*vanilla);
                transform(m,p,rot,null,1);
            }
            var s=scripted.scale;
            if (s!=null) {
                if (s.x()==0 || s.y()==0 || s.z()==0) { m.pop(); return; }
                m.translate(p.x(),p.y(),p.z());
                m.scale(s.x(),s.y(),s.z());
                m.translate(-p.x(),-p.y(),-p.z());
            }
        }
        if (bit==2 && frame.interaction.pet()!=null)
            vanilla*=1-.78f*frame.interaction.pet().camera;
        transform(m,bone.pivot(),bone.rotation(),(inherited & bit) == 0 ? part : null,vanilla);
        if (mix.rotation!=null) transform(m,bone.pivot(),mix.rotation,null,1);
        if ((inherited & bit)==0 && frame.interaction!=InteractionPose.NONE) {
            if (bit==8 && frame.interaction.arm()!=0)
                transform(m,bone.pivot(),new Rig.Point(frame.interaction.arm(),0,0),null,1);
            var touch=frame.interaction.pet();
            if (bit==2 && touch!=null) {
                m.translate(0,-16*touch.drop(),0);
                transform(m,bone.pivot(),new Rig.Point(-touch.pitch(),touch.yaw(),touch.roll()),null,1);
                var pivot=bone.pivot();
                Petting.sampleHead(m,pivot.x(),pivot.y(),pivot.z());
            }
        }
        if (mix.scale!=null) {
            var p=bone.pivot();
            m.translate(p.x(),p.y(),p.z());
            m.scale(mix.scale.x(),mix.scale.y(),mix.scale.z());
            m.translate(-p.x(),-p.y(),-p.z());
        }
        if (scripted!=null && scripted.offset!=null) transform(m,bone.pivot(),scripted.offset,null,1);
        if (frame.heldArm!=null && (inherited & bit)==0
                && bit==(frame.heldArm==net.minecraft.util.Arm.RIGHT?8:4)) {
            var pivot=bone.pivot();
            var palm=frame.palms.computeIfAbsent(bone,AvatarRenderer::palmOffset);
            float reach=palm.length();
            // Align the palm with the solver's -Y axis, then restore the authored geometry.
            var axis=new Quaternionf().rotateTo(0,-1,0,palm.x,palm.y,palm.z);
            m.translate(pivot.x(),pivot.y(),pivot.z());
            m.multiply(axis);
            HandLink.aim(m,0,0,0,reach,false,0);
            m.multiply(axis.conjugate());
            m.translate(-pivot.x(),-pivot.y(),-pivot.z());
        }
        if (HugScreen.tracking() && (inherited & bit)==0) {
            var p=bone.pivot();
            var palm=bit==4 || bit==8 ? frame.palms.computeIfAbsent(bone,AvatarRenderer::palmOffset) : null;
            HugScreen.bone(m,bone.key(),p.x(),p.y(),p.z(),palm,bit==2?bone:null);
        }
        boolean pet=frame.interaction.pet()!=null && Petting.active();
        boolean hair=pet && ((inherited & HAIR)!=0 || Petting.hair(bone.key())) && !Petting.decoration(bone.key());
        if (hair && (inherited & HAIR)==0) Petting.soften(m);
        if (frame.hands!=null) {
            var pivot=bone.pivot();
            String attachment=scripted==null ? null : scripted.attachment;
            frame.hands.capture(bone.key(),m,pivot.x(),pivot.y(),pivot.z(),
                    "leftitempivot".equals(attachment),"rightitempivot".equals(attachment));
        }
        var surface=HugScreen.surface();
        for (var mesh : bone.meshes()) {
            boolean soft=pet && (hair || Petting.hair(mesh.key())) && !Petting.decoration(mesh.key());
            boolean sample=soft || pet && bit==2 && Petting.scalp(mesh.key());
            m.push();
            transform(m,mesh.pivot(),mesh.rotation(),null,1);
            m.translate(mesh.pivot().x(),mesh.pivot().y(),mesh.pivot().z());
            var entry=m.peek();
            for (var face : mesh.faces()) {
                if (face.texture()!=texture) continue;
                var normal=face.normal();
                if ((sample || surface!=null) && face.vertices().size()>=3) {
                    for (int j=0;j<4;j++) {
                        var point=face.vertices().get(Math.min(j,face.vertices().size()-1)).position();
                        if(surface!=null) surface.vertex(entry.getPositionMatrix(),j,point.x(),point.y(),point.z());
                        if(sample) Petting.hairVertex(entry.getPositionMatrix(),point.x(),point.y(),point.z(),soft);
                    }
                }
                for (var v : face.vertices()) {
                    var p=v.position();
                    if (soft) {
                        var vtx=Petting.compressed(entry.getPositionMatrix(),p.x(),p.y(),p.z());
                        out.vertex(vtx.x,vtx.y,vtx.z);
                    } else out.vertex(entry,p.x(),p.y(),p.z());
                    out.color(color).texture(v.u(),v.v())
                            .overlay(overlay).light(light).normal(entry,normal.x(),normal.y(),normal.z());
                }
            }
            m.pop();
        }
        for (var cube : bone.cubes()) {
            boolean soft=pet && (hair || Petting.hair(cube.key())) && !Petting.decoration(cube.key());
            boolean sample=soft || pet && bit==2 && Petting.scalp(cube.key());
            m.push();
            transform(m,cube.pivot(),cube.rotation(),null,1);
            var entry = m.peek();
            var a = cube.from();
            var b = cube.to();
            for (var f : cube.faces()) {
                if (f.texture()!=texture) continue;
                int[] n = NORMAL[f.side()];
                for (int i=0;i<4;i++) {
                    int vertex = CORNERS[f.side()][i];
                    int uv = (i - f.turn()) & 3;
                    float px=(vertex&1)==0?a.x():b.x(),py=(vertex&2)==0?a.y():b.y(),pz=(vertex&4)==0?a.z():b.z();
                    if(surface!=null) surface.vertex(entry.getPositionMatrix(),i,px,py,pz);
                    if (sample) Petting.hairVertex(entry.getPositionMatrix(),px,py,pz,soft);
                    if (soft) {
                        var vtx=Petting.compressed(entry.getPositionMatrix(),px,py,pz);
                        out.vertex(vtx.x,vtx.y,vtx.z);
                    } else out.vertex(entry,px,py,pz);
                    out.color(color).texture(uv==0 || uv==3 ? f.u() : f.endU(),uv<2 ? f.v() : f.endV())
                            .overlay(overlay).light(light).normal(entry,n[0],n[1],n[2]);
                }
            }
            m.pop();
        }
        for (var child : bone.children()) draw(child,pose,m,out,texture,light,overlay,color,(inherited & ~HAIR) | bit | (hair?HAIR:0),idleParents,motion,frame,path+"."+child.name());
        m.pop();
    }
}
