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
    private float last=Float.NaN, happy,fear,angry;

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

    private static String first(Map<String,PoseTrack> clips,String... options) {
        for (String key:options) if (!key.isEmpty() && clips.containsKey(key)) return clips.get(key).name();
        return "";
    }

    void mix(AvatarState state,FiguraLua.Frame frame,AvatarRenderer.Motion motion) {
        float time=motion.seconds(),dt=time-last;
        boolean reset=!Float.isFinite(last) || dt<0 || dt>.5f;
        last=time;
        if (reset) { channels.clear(); dt=1; }
        var clips=state.clips;
        String speech=state.idle.reaction.speaking(time) ? first(clips,"talk","speak","talking") : "";
        String face=switch (emotion) {
            case "happy" -> first(clips,"happy","smile","joy");
            case "angry" -> first(clips,"angry","anger");
            case "fear" -> first(clips,"fear","scared");
            case "talk" -> first(clips,"talk","speak","talking");
            default -> first(clips,emotion);
        };
        String action=using ? first(clips,offhand ? "use_offhand" : "use_mainhand","use_item","use") :
                swing ? first(clips,"swing_hand","swing") : "";
        frame.leftBusy=(using || swing) && left;
        frame.rightBusy=(using || swing) && !left;
        happy=approach(happy,emotion.equals("happy") ? 1 : 0,dt,.25f);
        fear=approach(fear,emotion.equals("fear") ? 1 : 0,dt,.2f);
        angry=approach(angry,emotion.equals("angry") ? 1 : 0,dt,.2f);
        frame.nod=happy*3-angry*4+fear*4;
        frame.tilt=happy*4-fear*3;
        frame.earDrop=12*fear+6*angry-4*happy;

        float walk=Math.max(0,motion.walk());
        String blocked=motion.sitting() ? "сидит" : motion.airborne() || motion.walk()<0 ? "нет опоры" :
                !motion.pose().equals("STANDING") ? motion.pose() :
                using || swing ? "действие рукой" : frame.heldArm!=null || frame.interaction!=InteractionPose.NONE ?
                "взаимодействие" : frame.playback!=null || frame.outgoing!=null ? "ручной клип" : null;
        boolean authored=false;
        boolean run=motion.sprint() && clips.values().stream().anyMatch(t->t.clip()==Clip.RUN);
        for (var track:clips.values()) {
            String name=track.name();
            var control=frame.animations.get(frame.model+"."+name);
            float target=switch (track.clip()) {
                case BLINK -> 1;
                case SIT -> motion.sitting() ? 1 : 0;
                case CROUCH -> motion.pose().equals("CROUCHING") ? 1 : 0;
                case SWIM -> motion.pose().equals("SWIMMING") ? 1 : 0;
                case SLEEP -> motion.pose().equals("SLEEPING") ? 1 : 0;
                case JUMP -> motion.airborne() ? 1 : 0;
                case IDLE -> motion.walk()<0 ? 0 : 1-walk;
                case RUN -> run ? walk : 0;
                case WALK -> run ? 0 : walk;
                default -> 0;
            };
            boolean scripted=control!=null && control.playing!=null;
            if (scripted) target=control.playing ? 1 : 0;
            boolean requested=name.equals(action) || name.equals(face) || name.equals(speech);
            if (requested) target=1;
            var channel=channels.computeIfAbsent(name,k->new Channel());
            if (!channel.active && target>0 && channel.weight==0) channel.start=time;
            channel.active=target>0;
            float blend=control==null ? .16f : target>channel.weight ? control.blendIn : control.blendOut;
            channel.weight=reset ? target : approach(channel.weight,target,dt,blend);
            if (channel.weight>0 && track.clip()==Clip.IDLE) authored=true;
            if (scripted && channel.active && track.clip()==Clip.CUSTOM) blocked="Lua — "+name;
            var manual=frame.playback!=null && frame.playback.name().equals(name) ? frame.playback :
                    frame.outgoing!=null && frame.outgoing.name().equals(name) ? frame.outgoing : null;
            if (manual!=null) {
                frame.layers.put(name,new Layer(manual.weight(),manual.elapsed(),true,true));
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
            }
        }
        boolean carrying=!frame.equipment.main().id().equals("minecraft:air")
                || !frame.equipment.off().id().equals("minecraft:air");
        float target=blocked==null ? 1-Math.max(0,walk-.12f)/.88f : 0;
        if (blocked==null && !emotion.isEmpty() && !emotion.equals("neutral")) blocked="эмоция — "+emotion;
        frame.idle=state.idle.sample(time,target,authored,blocked,carrying);
    }
}
