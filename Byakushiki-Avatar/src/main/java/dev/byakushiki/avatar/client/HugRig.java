package dev.byakushiki.avatar.client;

import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** All measured joints and targets are camera-relative world vectors, before projection. */
final class HugRig {
    private final Matrix4f inverse=new Matrix4f();
    private HugMotion.Pose pose;
    private Vec3d center,forward,right;
    private final Vec3d[] shoulders=new Vec3d[2];
    private final Vec3d[] wrists=new Vec3d[2];
    private final double[] length=new double[2];
    private double face,radius;
    private boolean measure;
    private HugMotion.Size size=HugMotion.Size.DEFAULT;

    HugMotion.Size size() { return size; }
    void begin(MatrixStack stack,HugMotion.Pose frame,Vec3d root,Vec3d axis,boolean calibrate) {
        inverse.set(stack.peek().getPositionMatrix()).invert();
        center=root;
        pose=frame;
        forward=axis;
        right=new Vec3d(-axis.z,0,axis.x);
        shoulders[0]=shoulders[1]=null;
        wrists[0]=wrists[1]=null;
        face=radius=0;
        measure=calibrate;
    }

    private static Vec3d point(Matrix4f m,float x,float y,float z) {
        var p=m.transformPosition(x,y,z,new Vector3f());
        return new Vec3d(p.x,p.y,p.z);
    }
    private void measureHead(Matrix4f model,float x,float y,float z,Rig.Bone head) {
        float r=4;
        if(head!=null) {
            for(var cube:head.cubes()) {
                var a=cube.from();
                var b=cube.to();
                float w=b.x()-a.x(),h=b.y()-a.y(),d=b.z()-a.z();
                if(w<4 || h<4 || d<4 || w>14 || h>14 || d>14) continue;
                x=(a.x()+b.x())*.5f;
                y=(a.y()+b.y())*.5f-3;
                z=(a.z()+b.z())*.5f;
                r=Math.max(w,d)*.5f;
                break;
            }
        }
        face=point(model,x,y+3,z).y-center.y;
        radius=model.transformDirection(r,0,0,new Vector3f()).length();
    }

    void finish() {
        if(!measure || face<=.4) return;
        var a=shoulders[0]; var b=shoulders[1];
        size=new HugMotion.Size(face,radius,
                a==null || b==null?face-.24:(a.y+b.y)*.5-center.y,
                a==null || b==null?.31:a.distanceTo(b)*.5,
                a==null || b==null?.64:(length[0]+length[1])*.5);
    }
    Vec3d hand(int sign) {
        int i=sign>0?1:0;
        var joint=shoulders[i];
        if (pose.five()!=null) {
            if (wrists[i]!=null) return wrists[i];
            // Fallback for packs without a recognizable arm.
            return center.add(right.multiply(sign*size.halfSpan()))
                    .add(0,size.shoulders()+.35*size.arm(),0).subtract(forward.multiply(size.arm()*.86));
        }
        if(joint==null) joint=center.add(0,size.shoulders(),0).add(right.multiply(size.halfSpan()*sign));
        // Approach from outside the silhouette before sliding in behind the
        // shoulder. Leave room for the player's cuff beside the head.
        double close=pose.fold(-sign);
        double sweep=.11*(1-close);
        // Lift the following palm away from the back before each gentle pat.
        if (sign>0) joint=joint.add(right.multiply(.052*pose.pat()))
                .add(forward.multiply(.049*pose.pat())).add(0,.037*pose.pat(),0);
        if(pose.variant()==HugMotion.Variant.WAIST) {
            double drop=Math.clamp(size.shoulders()*.30,.16,.56);
            double edge=.075+sweep-.025*pose.squeeze();
            return joint.add(right.multiply(sign*edge))
                    .add(0,-drop-.029*sign+.020*pose.squeeze()+.008*pose.breath(),0)
                    .add(forward.multiply(.095*close));
        }
        boolean over=pose.variant().playerOver(sign);
        double outside=.092+sweep-.02*pose.squeeze();
        if(over) outside=Math.max(outside,size.radius()+.074-size.halfSpan());
        double height=over?(sign<0?.100:.077)+.064*(1-close):-.12-.065*close;
        return joint.add(right.multiply(sign*outside))
                .add(0,height+.008*pose.breath()-.014*pose.give(),0)
                .add(forward.multiply(.068*close));
    }

    private Vec3d goal(int sign) {
        int i=sign>0?1:0;
        var p=pose;
        // Open relative to the partner, then fold around the viewer. Keep the
        // partner's wrists below the player's raised elbows and vice versa.
        double len=length[i];
        if (p.five()!=null) return p.five().goal(shoulders[i],forward,right,len,sign);
        boolean low=p.variant().playerOver(sign);
        double openY=low?-.51:-.28;
        // For a short companion, clear the lower edge of the player's sleeve
        // before closing in. The tall companion still reaches down to the player.
        double holdY=low?Math.min(-.49,shoulders[i].y-.218):-.175;
        if(p.variant()==HugMotion.Variant.SHOULDERS) {
            openY=-.57;
            holdY=-.62+.035*sign;
        } else if(p.variant()==HugMotion.Variant.WAIST) {
            openY=-.22;
            holdY=-.11+.025*sign;
        }
        var open=shoulders[i].add(right.multiply(sign*.68*len)).subtract(forward.multiply(.49*len))
                .add(0,openY*len,0);
        // A short rigid arm cannot bend at the elbow. Aim past the viewer's
        // shoulder instead of pointing the end of the sleeve at their face.
        double clearance=Math.clamp((.62-len)*.48,0,.115);
        var hold=right.multiply(sign*(.385+clearance-.055*p.squeeze()))
                .add(0,holdY+.009*p.breath()+.012*sign*p.sway(),0)
                .add(forward.multiply(.045-.085*p.squeeze()));
        double close=p.fold(sign);
        double round=4*close*(1-close)*len;
        return open.lerp(hold,close).add(right.multiply(sign*.21*round))
                .add(0,(low?-.09:.09)*round,0);
    }

    // Two-link solve in camera-relative world space. Keep the elbow below and
    // outside the shoulder, even when the wrist target is beyond full extension.
    private static Vec3d elbow(Vec3d shoulder,Vec3d wrist,Vec3d outside,double upper,double lower) {
        var span=wrist.subtract(shoulder);
        double distance=span.length();
        if(distance<1e-5) return shoulder.add(0,-upper,0);
        var axis=span.multiply(1/distance);
        var pole=outside.add(0,-.8,0);
        var bend=pole.subtract(axis.multiply(pole.dotProduct(axis))).normalize();
        double along=Math.clamp((distance*distance+upper*upper-lower*lower)/(2*distance),-upper,upper);
        return shoulder.add(axis.multiply(along)).add(bend.multiply(Math.sqrt(Math.max(0,upper*upper-along*along))));
    }
    private static void rotate(MatrixStack m,float x,float y,float z,float pitch,float yaw,float roll) {
        m.translate(x,y,z);
        m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(roll));
        m.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
        m.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pitch));
        m.translate(-x,-y,-z);
    }

    void bone(MatrixStack m,String key,float x,float y,float z,Vector3f palm,Rig.Bone head,float upper) {
        var p=pose;
        switch(key) {
            case "head","bipedhead" -> {
                if(measure) measureHead(inverse.mul(m.peek().getPositionMatrix(),new Matrix4f()),x,y,z,head);
                rotate(m,x,y,z,p.pitch(),p.yaw(),p.roll());
            }
            case "body","torso","bipedbody","upperbody" ->
                    rotate(m,x,y,z,-p.bend(),-3*p.near()-p.turn()*p.weight(),2.5f*p.lean()+1.4f*p.sway());
            case "leftforearm","rightforearm" -> {
                int sign=key.startsWith("left")?1:-1;
                var target=wrists[sign>0?1:0];
                if(target!=null) {
                    var local=inverse.mul(m.peek().getPositionMatrix(),new Matrix4f());
                    aim(m,local,x,y,z,new Vector3f(0,-1,0),target,p.arm(sign));
                }
            }
            case "leftarm","armleft","armleftupper","bipedleftarm" -> arm(m,x,y,z,palm,1,upper);
            case "rightarm","armright","armrightupper","bipedrightarm" -> arm(m,x,y,z,palm,-1,upper);
        }
    }

    private void arm(MatrixStack m,float x,float y,float z,Vector3f palm,int sign,float upper) {
        var local=inverse.mul(m.peek().getPositionMatrix(),new Matrix4f());
        if(Math.abs(local.determinant())<1e-10f) return;
        int i=sign>0?1:0;
        // Move the pivot with the shoulder girdle. Work in the rig's own
        // units so small models keep the arm attached to the torso.
        float lift=.44f*pose.shoulder(sign);
        m.translate(0,lift,0);
        local.translate(0,lift,0);
        shoulders[i]=point(local,x,y,z);
        var rest=palm==null?new Vector3f(0,-10,0):new Vector3f(palm);
        length[i]=local.transformDirection(new Vector3f(rest)).length();
        if(pose.arm(sign)<=0 || rest.lengthSquared()<1e-5f) return;
        var target=goal(sign);
        if(upper>0 && upper<rest.length()) {
            double a=length[i]*upper/rest.length();
            var span=target.subtract(shoulders[i]);
            // Leave a little flex at maximum reach to avoid a locked elbow popping straight.
            double reach=Math.min(span.length(),length[i]*.965);
            wrists[i]=shoulders[i].add(span.normalize().multiply(reach));
            target=elbow(shoulders[i],wrists[i],right.multiply(sign),a,length[i]-a);
        } else wrists[i]=target;
        aim(m,local,x,y,z,new Vector3f(rest),target,pose.arm(sign));
        if (pose.five()!=null && upper<=0) {
            var posed=inverse.mul(m.peek().getPositionMatrix(),new Matrix4f());
            wrists[i]=point(posed,x+rest.x,y+rest.y,z+rest.z);
        }
    }

    private static void aim(MatrixStack m,Matrix4f local,float x,float y,float z,Vector3f rest,Vec3d target,float weight) {
        if(Math.abs(local.determinant())<1e-10f) return;
        var to=local.invert().transformPosition((float)target.x,(float)target.y,(float)target.z,new Vector3f()).sub(x,y,z);
        if(!to.isFinite() || to.lengthSquared()<1e-5f) return;
        var turn=new Quaternionf().rotateTo(rest.normalize(),to.normalize());
        m.translate(x,y,z);
        m.multiply(new Quaternionf().slerp(turn,weight));
        m.translate(-x,-y,-z);
    }

    void vanilla(BipedEntityModel<?> b,MatrixStack m,ContactSurface surface) {
        var p=pose;
        float rad=(float)Math.PI/180;
        b.head.pitch=(1-p.weight())*b.head.pitch-p.pitch()*rad;
        b.head.yaw=(1-p.weight())*b.head.yaw-p.yaw()*rad;
        b.head.roll=p.roll()*rad;
        b.body.pitch+=rad*p.bend();
        b.body.yaw+=rad*p.turn()*p.weight();
        b.body.roll+=rad*(2.5f*p.lean()+1.4f*p.sway());
        var mat=inverse.mul(m.peek().getPositionMatrix(),new Matrix4f());
        var inv=new Matrix4f(mat).invert();
        for(int i=0;i<2;i++) {
            var arm=i==1?b.leftArm:b.rightArm;
            int sign=i==1?1:-1;
            arm.pivotY-=.44f*p.shoulder(sign);
            shoulders[i]=point(mat,arm.pivotX/16,arm.pivotY/16,arm.pivotZ/16);
            length[i]=.65;
            float w=p.arm(sign);
            if(w<=0) continue;
            var target=goal(sign);
            var v=inv.transformPosition((float)target.x,(float)target.y,(float)target.z,new Vector3f())
                    .mul(16).sub(arm.pivotX,arm.pivotY,arm.pivotZ);
            // Avoid twisting the sleeve through 180 degrees as it passes straight ahead.
            var turn=new Quaternionf().rotateTo(0,1,0,v.x,v.y,v.z);
            var angles=new Quaternionf().rotationZYX(arm.roll,arm.yaw,arm.pitch)
                    .slerp(turn,w).getEulerAnglesZYX(new Vector3f());
            arm.setAngles(angles.x,angles.y,angles.z);
            if (p.five()!=null) {
                var hand=new Quaternionf().rotationZYX(angles.z,angles.y,angles.x).transform(new Vector3f(0,12,0));
                wrists[i]=point(mat,(arm.pivotX+hand.x)/16,(arm.pivotY+hand.y)/16,(arm.pivotZ+hand.z)/16);
            }
        }
        face=1.62;radius=.25;
        b.hat.copyTransform(b.head);
        if(b instanceof PlayerEntityModel<?> skin) {
            skin.jacket.copyTransform(b.body);
            skin.leftSleeve.copyTransform(b.leftArm);skin.rightSleeve.copyTransform(b.rightArm);
            skin.leftPants.copyTransform(b.leftLeg);skin.rightPants.copyTransform(b.rightLeg);
        }
        for(var part:new net.minecraft.client.model.ModelPart[]{b.head,b.body,b.leftArm,b.rightArm})
            if(part.visible && !part.hidden) part.forEachCuboid(m,surface::skin);
    }
}
