package dev.byakushiki.avatar.client;

import java.util.*;
import static dev.byakushiki.avatar.client.Rig.Point;
import static dev.byakushiki.avatar.client.PhysicsBindings.*;

/** Per-entity angular springs. Angles are in model degrees, speeds in blocks/second. */
final class AvatarPhysics {
    record Input(double time,double x,double y,double z,float bodyYaw,float headYaw,float pitch,
                 float leftLeg,float rightLeg,boolean crouching,boolean swimming) {
        // Model rotations are opposite to the entity's yaw and pitch. Keep the
        // physical body heading intact so a bow cannot rotate world velocity.
        Input following(FiguraLua.Frame frame) {
            var pose=frame.idle;
            var base=pose.base();
            var gesture=pose.gesture();
            float yaw=pose.yaw()+base.waist().yaw()+base.head().yaw()+gesture.waist().yaw()+gesture.head().yaw();
            float tilt=pose.pitch()+base.waist().pitch()+base.head().pitch()+gesture.waist().pitch()
                    +gesture.head().pitch()+frame.nod;
            return new Input(time,x,y,z,bodyYaw,headYaw-yaw,pitch-tilt,leftLeg,rightLeg,crouching,swimming);
        }
    }
    private enum Type { HEAD, HAIR, EAR, TAIL, FRONT, BACK, ACCESSORY }
    private static final Limits HEAD = new Limits(-7,7,-9,9,-4,4);
    private static final Limits EAR = new Limits(-16,16,-10,10,-16,16);
    private static final Limits TAIL = new Limits(-16,16,-18,18,-5,5);
    private static final Limits SKIRT = new Limits(-85,85,-5,5,-8,8);
    private static final Limits ACCESSORY = new Limits(-15,15,-5,5,-5,5);

    private static final class Axis {
        float angle,speed;
        void step(float target,float frequency,float damping,float dt,float min,float max) {
            target=Math.clamp(target,min,max);
            speed+=dt*(frequency*frequency*(target-angle)-2*damping*frequency*speed);
            angle+=dt*speed;
            if (angle<min || angle>max) {
                angle=Math.clamp(angle,min,max);
                speed=0;
            }
        }
    }
    private static final class Joint {
        final Axis x=new Axis(),y=new Axis(),z=new Axis();
        final String path;
        final Type type;
        final Limits limits;
        final Joint parent;
        final float side,rest,anchorX,anchorZ,clearance;
        final int index;
        final Tail tail;
        final float legScale;
        Joint(String path,Rig.Bone bone,Type type,Limits limits,Joint parent,Tail tail,float legScale) {
            this.path=path;
            this.type=type;
            this.limits=limits;
            this.parent=parent;
            this.tail=tail;
            this.legScale=legScale;
            this.index=parent==null ? 0 : parent.index+1;
            this.side=bone.key().contains("left") ? -1 : bone.key().contains("right") ? 1 :
                    Math.abs(bone.pivot().x())<1 ? 0 : Math.signum(bone.pivot().x());
            this.rest=bone.rotation().x();
            anchorX=bone.pivot().x();
            anchorZ=bone.pivot().z();
            float length=4;
            if (type==Type.HAIR) {
                for (var cube:bone.cubes()) length=Math.max(length,bone.pivot().y()-cube.from().y());
                for (var child:bone.children()) length=Math.max(length,bone.pivot().y()-child.pivot().y());
            }
            // Bound inward tip travel in model pixels. Long strands need less rotation.
            clearance=(float)Math.toDegrees(Math.atan2(anchorZ<0 ? .25 : .55,length));
        }
        void integrate(Input in,Forces f,float dt) {
            float pitch=0,yaw=0,roll=0,frequency=14,damping=.68f;
            switch (type) {
                case HEAD -> {
                    // Vanilla has already turned the head. Apply a small local lag as it turns.
                    frequency=28;
                    damping=.95f;
                    pitch=f.nod*.022f;
                    yaw=(f.turn-f.bodyTurn)*.025f;
                    roll=-f.turn*.012f;
                }
                case HAIR -> {
                    frequency=18f/(1+.24f*index);
                    float drag=parent==null ? 1 : .45f;
                    pitch=drag*(-f.forward*1.65f-f.up*.7f-f.nod*.045f-in.pitch*.18f);
                    roll=drag*(f.side*2.2f-f.turn*.046f+side*f.up*.48f);
                    yaw=-f.turn*.024f*drag;
                    if (parent!=null) {
                        pitch-=parent.x.speed*.025f;
                        roll-=parent.z.speed*.025f;
                    }
                }
                case EAR -> {
                    frequency=22;
                    damping=.48f;
                    pitch=f.forward*.85f+f.nod*.04f;
                    roll=f.turn*.035f-side*(f.up*1.2f+(in.crouching ? 6 : 0));
                }
                case TAIL -> {
                    float tick=(float)(in.time*20)-index*tail.offset;
                    float falloff=1/(1+index/tail.decay);
                    frequency=12-index*.7f;
                    pitch=wave(tick,tail.pitchPeriod)*tail.pitch-(f.up+.45f*f.forward)*tail.velocity*.45f;
                    yaw=wave(tick,tail.yawPeriod)*tail.yaw-f.bodyTurn*tail.turn*.20f;
                    pitch=(pitch+(in.swimming ? -5 : 0))*falloff;
                    yaw=(yaw+f.side*.75f)*falloff;
                    if (parent!=null) {
                        pitch+=.22f*(parent.x.angle-pitch);
                        yaw+=.22f*(parent.y.angle-yaw);
                    }
                }
                case FRONT, BACK -> {
                    boolean front=type==Type.FRONT;
                    float leg=side<0 ? in.leftLeg : side>0 ? in.rightLeg :
                            front ? Math.max(in.leftLeg,in.rightLeg) : Math.min(in.leftLeg,in.rightLeg);
                    float contact=leg*legScale-rest+(front ? 5 : -5);
                    float lift=Math.abs(f.up)*.7f+(in.crouching ? 5 : 0);
                    pitch=front ? Math.max(lift,contact) : Math.min(-lift,contact);
                    // The leg pushes fabric out immediately. Only the return stroke is elastic.
                    if (front ? contact>x.angle : contact<x.angle) {
                        x.angle=Math.clamp(contact,-85,85);
                        x.speed=0;
                    }
                    roll=f.side*.9f;
                    frequency=19;
                    damping=.8f;
                }
                case ACCESSORY -> {
                    pitch=-f.forward*.7f+f.up*1.1f;
                    roll=f.side*.8f-f.bodyTurn*.02f;
                    damping=.55f;
                }
            }
            float minX=limits.minX(),maxX=limits.maxX(),minZ=limits.minZ(),maxZ=limits.maxZ();
            if (type==Type.HAIR) {
                float parentPitch=parent==null ? 0 : parent.x.angle;
                float parentRoll=parent==null ? 0 : parent.z.angle;
                if (anchorZ<=-3) minX=Math.min(maxX,Math.max(minX,-clearance-Math.min(0,parentPitch)));
                if (anchorZ>=3) maxX=Math.max(minX,Math.min(maxX,clearance-Math.max(0,parentPitch)));
                if (anchorX<=-3.5f) maxZ=Math.max(minZ,Math.min(maxZ,clearance-Math.max(0,parentRoll)));
                if (anchorX>=3.5f) minZ=Math.min(maxZ,Math.max(minZ,-clearance-Math.min(0,parentRoll)));
            }
            x.step(pitch,frequency,damping,dt,minX,maxX);
            y.step(yaw,frequency,damping,dt,limits.minY(),limits.maxY());
            z.step(roll,frequency,damping,dt,minZ,maxZ);
        }
    }
    private record Forces(float forward,float side,float up,float turn,float bodyTurn,float nod) {}
    private final List<Joint> joints=new ArrayList<>();
    private Input previous;
    private Forces velocity;
    private float impulse,sideImpulse,verticalImpulse;

    AvatarPhysics(Rig rig) {
        bind(rig.root(),rig.lua().model,rig.lua().physics,null,null);
    }

    private void bind(Rig.Bone bone,String path,PhysicsBindings bindings,Joint parent,Float skirt) {
        if (joints.size()>=256) return;
        String key=bone.key();
        Joint joint=null;
        if (bindings.skirts.containsKey(path)) skirt=bindings.skirts.get(path);
        if (key.equals("head") && !bindings.hair.isEmpty()) {
            joint=new Joint(path,bone,Type.HEAD,HEAD,null,null,0);
        } else if (bindings.tails.containsKey(path) || key.equals("tail")) {
            joint=new Joint(path,bone,Type.TAIL,TAIL,null,bindings.tails.getOrDefault(path,new Tail()),0);
        } else if (parent!=null && parent.type==Type.TAIL && parent.index<7 && key.matches("tail[0-9]+")) {
            joint=new Joint(path,bone,Type.TAIL,TAIL,parent,parent.tail,0);
        } else if (bindings.hair.containsKey(path) || key.matches("fronthair|hairfront|backhair|ponytail[0-9]*")) {
            joint=new Joint(path,bone,Type.HAIR,bindings.hair.getOrDefault(path,HAIR),
                    parent!=null && parent.type==Type.HAIR ? parent : null,null,0);
        } else if (bindings.ears.contains(path) || key.equals("leftear") || key.equals("rightear")) {
            joint=new Joint(path,bone,Type.EAR,EAR,null,null,0);
        } else if (bindings.accessories.contains(path)) {
            joint=new Joint(path,bone,Type.ACCESSORY,ACCESSORY,null,null,0);
        } else if ((skirt!=null || key.startsWith("skirt")) && (key.contains("front") || key.contains("back"))) {
            joint=new Joint(path,bone,key.contains("front") ? Type.FRONT : Type.BACK,SKIRT,null,null,skirt==null ? 1 : skirt);
        }
        if (joint!=null) joints.add(joint);
        for (var child:bone.children()) bind(child,path+"."+child.name(),bindings,joint,skirt);
    }

    private static float wave(float tick,float period) {
        return (float)Math.sin(tick*(Math.PI*2)/period);
    }
    private static float angularSpeed(float change,float dt) {
        return Math.clamp((float)Math.IEEEremainder(change,360)/dt,-360,360);
    }

    void reset() {
        previous=null;
        velocity=null;
        impulse=sideImpulse=verticalImpulse=0;
        for (var j:joints) j.x.angle=j.x.speed=j.y.angle=j.y.speed=j.z.angle=j.z.speed=0;
    }

    void advance(Input in) {
        var old=previous;
        previous=in;
        if (old==null || joints.isEmpty()) return;
        float dt=(float)(in.time-old.time);
        double dx=in.x-old.x,dy=in.y-old.y,dz=in.z-old.z;
        if (dt<0 || dt>.25f || dx*dx+dy*dy+dz*dz>9) {
            reset();
            previous=in;
            return;
        }
        if (dt<.00001f) return;
        double yaw=Math.toRadians(in.bodyYaw);
        var forces=new Forces((float)Math.clamp((dz*Math.cos(yaw)-dx*Math.sin(yaw))/dt,-9,9),
                (float)Math.clamp((dx*Math.cos(yaw)+dz*Math.sin(yaw))/dt,-9,9),
                (float)Math.clamp(dy/dt,-12,12),angularSpeed(in.headYaw-old.headYaw,dt),
                angularSpeed(in.bodyYaw-old.bodyYaw,dt),angularSpeed(in.pitch-old.pitch,dt));
        if (velocity!=null) {
            impulse=Math.clamp(impulse+forces.forward-velocity.forward,-6,6);
            sideImpulse=Math.clamp(sideImpulse+forces.side-velocity.side,-6,6);
            verticalImpulse=Math.clamp(verticalImpulse+forces.up-velocity.up,-9,9);
        }
        velocity=forces;
        int steps=(int)Math.ceil(dt*120);
        float decay=(float)Math.exp(-dt*12/steps);
        for (int i=0;i<steps;i++) {
            var load=new Forces(forces.forward+impulse,forces.side+sideImpulse,forces.up+verticalImpulse,
                    forces.turn,forces.bodyTurn,forces.nod);
            for (var joint:joints) joint.integrate(in,load,dt/steps);
            impulse*=decay;
            sideImpulse*=decay;
            verticalImpulse*=decay;
        }
    }

    void apply(FiguraLua.Frame frame) {
        for (var joint:joints) {
            var part=frame.parts.computeIfAbsent(joint.path,key->new FiguraLua.Part());
            var v=part.offset;
            float drag=frame.interaction.pet()!=null && (joint.type==Type.HAIR || joint.type==Type.EAR)
                    ? frame.interaction.pet().hair()/(1+joint.index):0;
            part.offset=new Point(joint.x.angle+(v==null ? 0 : v.x()),joint.y.angle+(v==null ? 0 : v.y()),
                    joint.z.angle+drag+(v==null ? 0 : v.z()));
        }
    }
}
