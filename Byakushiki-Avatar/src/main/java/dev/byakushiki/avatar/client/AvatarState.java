package dev.byakushiki.avatar.client;

import java.util.*;

/** Runtime state is separate from cached geometry, even for two bots wearing the same pack. */
final class AvatarState {
    record Playback(String name,float elapsed,float weight) {}
    net.minecraft.util.Arm heldArm;
    final Map<Rig.Bone,org.joml.Vector3f> palms=new IdentityHashMap<>();
    InteractionPose interaction=InteractionPose.NONE;
    String customPose="";
    final Rig rig;
    FiguraLua.Equipment equipment=FiguraLua.Equipment.NONE;
    final AvatarMixer mixer=new AvatarMixer();
    final HandAnchors hands=new HandAnchors();
    private final AvatarPhysics physics;
    final Map<String,PoseTrack> clips=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private boolean enabled=true;
    final int used;
    final Map<Integer,Integer> emissive=new HashMap<>();
    final Map<String,Integer> outfits=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    boolean glow;
    final IdleMotion idle;
    private int primary=-1;
    private int replacement=-1;
    private PoseTrack selected;
    private Playback last, fading;
    private double fadeStart;
    private double started,stopped;
    private final Map<String,Float> scriptStarts=new HashMap<>();
    private static final float BLEND=.16f;

    AvatarState(Rig rig) { this(rig,0); }

    AvatarState(Rig rig,int seed) {
        idle=new IdleMotion(seed);
        this.rig=rig;
        physics=new AvatarPhysics(rig);
        collect(rig.root());
        used=rig.root().textures();
        if (Integer.bitCount(used)==1) primary=Integer.numberOfTrailingZeros(used);
        for (int i=0;i<rig.textureNames().size();i++) {
            String name=rig.textureNames().get(i);
            int overlay=rig.textureNames().indexOf(name+"_e");
            if ((used & (1<<i))!=0 && overlay>=0) emissive.put(i,overlay);
            if (primary>=0 && !name.endsWith("_e") && !name.endsWith("_icon") &&
                    dimensions(i)==dimensions(primary)) outfits.put(name,i);
        }
    }

    private long dimensions(int i) {
        byte[] image=rig.images().get(i);
        return image.length<24 ? -1 : java.nio.ByteBuffer.wrap(image).getLong(16);
    }

    boolean outfit(String name) {
        int index="default".equalsIgnoreCase(name) ? -1 : outfits.getOrDefault(name,-2);
        if (index==-2) return false;
        replacement=index;
        return true;
    }

    int texture(int original) {
        return original==primary && replacement>=0 ? replacement : original;
    }

    private void collect(Rig.Bone bone) {
        for (var track:bone.tracks()) clips.putIfAbsent(track.name(),track);
        for (var child:bone.children()) collect(child);
    }

    void physics(boolean enabled) {
        this.enabled=enabled;
        physics.reset();
    }

    void advance(AvatarPhysics.Input input) {
        if (enabled) physics.advance(input);
    }

    void applyPhysics(FiguraLua.Frame frame,AvatarPhysics.Input input) {
        if (!enabled) return;
        if (input!=null) advance(input.following(frame));
        physics.apply(frame);
    }

    boolean play(String name,double now) {
        var clip=clips.get(name);
        if (clip==null) return false;
        fading=null;
        if (last!=null && !last.name().equals(clip.name())) {
            fading=last;
            fadeStart=now;
        }
        last=null;
        selected=clip;
        started=now;
        stopped=Double.POSITIVE_INFINITY;
        return true;
    }

    void stop(double now) {
        stopped=Math.min(now,stopped);
    }

    void apply(FiguraLua.Frame frame) {
        for (var entry:frame.animations.entrySet()) {
            var control=entry.getValue();
            if (Boolean.TRUE.equals(control.playing)) {
                control.elapsed=Math.max(0,frame.time-scriptStarts.computeIfAbsent(entry.getKey(),k->frame.time));
            } else scriptStarts.remove(entry.getKey());
        }
        if (fading!=null) {
            float weight=fading.weight()*(1-(float)(frame.time-fadeStart)/BLEND);
            if (weight<=0) fading=null;
            else frame.outgoing=new Playback(fading.name(),fading.elapsed(),weight);
        }
        if (selected==null) return;
        float elapsed=(float)Math.max(0,frame.time-started);
        float speed=1;
        var control=frame.animations.get(frame.model+"."+selected.name());
        if (control!=null && control.speed>0) speed=control.speed;
        float time=elapsed*speed;
        float fadeIn=control==null ? BLEND : Math.max(.001f,control.blendIn);
        float fadeOut=control==null ? BLEND : Math.max(.001f,control.blendOut);
        float weight=Math.min(1,elapsed/fadeIn);
        weight=Math.min(weight,(float)(1-(frame.time-stopped)/fadeOut));
        if (selected.loop().equals("once") && selected.duration()>0) {
            float fade=Math.min(BLEND,selected.duration()*.2f);
            weight=Math.min(weight,(selected.duration()-time)/fade);
        }
        if (weight<0 || frame.time>=stopped+fadeOut) {
            last=null;
            selected=null;
            return;
        }
        frame.playback=last=new Playback(selected.name(),time,weight);
    }
}
