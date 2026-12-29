package dev.byakushiki.avatar.client;

import java.util.*;
import static dev.byakushiki.avatar.client.PoseTrack.Clip;

/** Advance clip weights once per render, shared by every texture and both hands. */
final class AvatarMixer {
    record Layer(float weight,float seconds,boolean respectLoop,boolean override) {}
    private static final class Channel {
        float weight,start;
        boolean active;
    }

    private final Map<String,Channel> channels=new HashMap<>();
    private String emotion="";
    private boolean using,swing,offhand,left;
    private float last=Float.NaN;

    void inputs(String emotion,boolean using,boolean swing,boolean offhand,boolean left) {
        this.emotion=emotion==null ? "" : emotion.toLowerCase(Locale.ROOT);
        this.using=using;
        this.swing=swing;
        this.offhand=offhand;
        this.left=left;
    }

    private static float approach(float value,float target,float delta,float duration) {
        if (duration<=0) return target;
        float step=delta/duration;
        return value+Math.clamp(target-value,-step,step);
    }

    // Multiple packs start every numbered idle in Lua. Prefer a playing track, then the
    // first enabled alternative in the model's stable, case-insensitive order.
    private static String clip(Map<String,PoseTrack> clips,FiguraLua.Frame frame,String key) {
        var direct=clips.get(key);
        Clip kind=switch (key) {
            case "idle" -> Clip.IDLE;
            case "walk" -> Clip.WALK;
            case "run" -> Clip.RUN;
            case "jump" -> Clip.JUMP;
            case "sleep" -> Clip.SLEEP;
            case "sit" -> Clip.SIT;
            case "crouch" -> Clip.CROUCH;
            case "swim" -> Clip.SWIM;
            default -> null;
        };
        if (kind==null) return direct==null ? "" : direct.name();
        String fallback="";
        for (var track:clips.values()) {
            if (track.clip()!=kind) continue;
            var control=frame.animations.get(frame.model+"."+track.name());
            if (control!=null && control.playing!=null) {
                if (control.playing) return track.name();
            } else if (fallback.isEmpty() || track==direct) fallback=track.name();
        }
        return fallback;
    }

    void mix(AvatarState state,FiguraLua.Frame frame,AvatarRenderer.Motion motion) {
        float time=motion.seconds(),dt=time-last;
        boolean reset=!Float.isFinite(last) || dt<0 || dt>.5f;
        last=time;
        if (reset) { channels.clear(); dt=1; }
        var clips=state.clips;
        float walk=Math.clamp(motion.walk(),0,1);
        var plan=AnimationPlan.select(key->clip(clips,frame,key),motion.posture(),walk,motion.sprint(),
                emotion,state.customPose,state.idle.speaking(time),frame.playback!=null || frame.outgoing!=null,
                motion.hurt(),using,offhand,swing);
        boolean shift=state.idle.posture(time,motion.posture(),plan);
        frame.leftBusy=(using || swing) && left;
        frame.rightBusy=(using || swing) && !left;
        var style=state.idle.style;
        float happy=plan.expressive() ? style.strength("happy",emotion) : 0;
        float fear=plan.expressive() ? style.strength("fear",emotion) : 0;
        float angry=plan.expressive() ? style.strength("angry",emotion) : 0;
        frame.nod=happy*3-angry*4+fear*4;
        frame.tilt=happy*4-fear*3;
        frame.earDrop=12*fear+6*angry-4*happy;

        String blocked=motion.sitting() ? "сидит" : motion.airborne() || motion.walk()<0 ? "нет опоры" :
                !motion.pose().equals("STANDING") ? motion.pose() :
                using || swing ? "действие рукой" : frame.heldArm!=null || frame.interaction!=InteractionPose.NONE ?
                "взаимодействие" : frame.playback!=null || frame.outgoing!=null ? "ручной клип" : null;
        boolean authored=false;
        float baseWeight=0;
        for (var track:clips.values()) {
            String name=track.name();
            var control=frame.animations.get(frame.model+"."+name);
            boolean scripted=control!=null && control.playing!=null;
            boolean face=name.equals(plan.face());
            boolean requested=name.equals(plan.action()) || face || name.equals(plan.speech());
            float target=name.equals(plan.base()) || track.clip()==Clip.BLINK ? 1 : 0;
            if (scripted && (!control.playing || track.clip()==Clip.CUSTOM || track.clip()==Clip.BLINK))
                target=control.playing ? 1 : 0;
            if (requested) target=face ? state.idle.strength(emotion) : 1;
            var channel=channels.computeIfAbsent(name,k->new Channel());
            if (!channel.active && target>0 && channel.weight==0) channel.start=time;
            channel.active=target>0;
            float blend=control==null ? .16f : target>channel.weight ? control.blendIn : control.blendOut;
            if (shift && !requested && track.clip()!=Clip.BLINK
                    && (track.clip()!=Clip.CUSTOM || name.equals("sneaking")))
                blend=Math.min(blend,IdleMotion.SHIFT_BLEND);
            channel.weight=reset || face ? target : approach(channel.weight,target,dt,blend);
            if (channel.weight>0 && track.clip()==Clip.IDLE) authored=true;
            if (scripted && channel.active && track.clip()==Clip.CUSTOM) blocked="Lua — "+name;
            var manual=frame.playback!=null && frame.playback.name().equals(name) ? frame.playback :
                    frame.outgoing!=null && frame.outgoing.name().equals(name) ? frame.outgoing : null;
            if (manual!=null) {
                frame.layers.put(name,new Layer(manual.weight(),manual.elapsed(),true,true));
                if (track.clip()!=Clip.CUSTOM && track.clip()!=Clip.BLINK) baseWeight+=manual.weight();
            } else if (channel.weight>0) {
                boolean local=scripted || requested || track.clip()==Clip.CUSTOM;
                float seconds=(local ? time-channel.start : time)*(control==null ? 1 : control.speed);
                if (track.clip()==Clip.BLINK && HugScreen.blink()>0) {
                    seconds=track.closedTime()*HugScreen.blink();
                } else if (!local && track.clip()==Clip.BLINK) {
                    if (motion.pose().equals("SLEEPING") || frame.playback!=null) continue;
                    float speed=control==null ? 1 : control.speed;
                    if (speed<=0) continue;
                    seconds=state.idle.blink(time,track.duration()/speed)*speed;
                    if (seconds<0) continue;
                }
                frame.layers.put(name,new Layer(channel.weight,seconds,local,track.clip()!=Clip.IDLE && track.clip()!=Clip.BLINK));
                if (track.clip()!=Clip.CUSTOM && track.clip()!=Clip.BLINK) baseWeight+=channel.weight;
            }
        }
        // Different Lua fade durations must not double the displacement on shared bones.
        if (baseWeight>1) {
            float total=baseWeight;
            frame.layers.replaceAll((name,layer)->{
                Clip kind=clips.get(name).clip();
                if (kind==Clip.CUSTOM || kind==Clip.BLINK) return layer;
                return new Layer(layer.weight()/total,layer.seconds(),layer.respectLoop(),layer.override());
            });
        }
        var equipment=frame.equipment;
        boolean main=equipment.main().id().equals("minecraft:air");
        boolean off=equipment.off().id().equals("minecraft:air");
        var hands=new IdleClips.Hands(equipment.leftHanded()?main:off,equipment.leftHanded()?off:main);
        if ((plan.standing() || motion.posture().equals("CROUCHING")) && !plan.manual()) {
            frame.leftBusy|=!hands.leftFree();
            frame.rightBusy|=!hands.rightFree();
        }
        boolean free=plan.free(blocked!=null);
        float target=free ? plan.restWeight(walk) : 0;
        if (blocked==null && !emotion.isEmpty() && !emotion.equals("neutral")) blocked="эмоция — "+emotion;
        boolean authoredWalk=walk>.12f && !plan.base().isEmpty();
        if (free && !authoredWalk) frame.stride=state.idle.stride;
        frame.idle=state.idle.sample(time,target,authored || authoredWalk,blocked,hands,free);
    }
}
