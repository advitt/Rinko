package dev.byakushiki.avatar.client;

import static dev.byakushiki.avatar.client.IdleClips.Rotation;

/** Per-bot presentation only. Looking away never changes the bot's target. */
final class MovementStyle {
    MotionProfile profile=MotionProfile.BALANCED;
    boolean avertGaze;
    private double last=Double.NaN,contactStart=Double.NaN;
    private float happy,fear,angry,away,side=1;
    private String preview="",current="";
    private double accentStart;
    private float accentRate;

    private double previewEnd;

    void preview(String emotion,double now) {
        preview=emotion;
        previewEnd=now+4;
    }

    String update(double now,MotionProfile target,String emotion,boolean contact) {
        return update(now,target,emotion,contact,1);
    }

    String update(double now,MotionProfile target,String emotion,boolean contact,float intensity) {
        return update(now,target,emotion,contact,intensity,"");
    }

    String update(double now,MotionProfile target,String emotion,boolean contact,float intensity,String interaction) {
        double dt=now-last;
        last=now;
        boolean reset=!(dt>=0 && dt<=.5);
        if (reset) {
            contactStart=Double.NaN;
            away=0;
        }
        float mix=reset ? 1 : (float)(1-Math.exp(-dt/.26));
        profile=profile.toward(target,mix);
        if (now>=previewEnd) preview="";
        if (!preview.isEmpty()) { emotion=preview; intensity=1; }
        if (!interaction.isEmpty()) { emotion=interaction; intensity=1; }
        if (emotion==null) emotion="";
        if (reset || !emotion.equals(current)) {
            current=emotion;
            accentStart=now;
            accentRate=profile.tempo();
        }
        intensity=Math.clamp(intensity,0,1);
        float fade=reset ? 1 : (float)(1-Math.exp(-dt*profile.tempo()/.18));
        happy+=((emotion.equals("happy")?intensity:0)-happy)*fade;
        angry+=((emotion.equals("angry")?intensity:0)-angry)*fade;
        fear+=((emotion.equals("fear")?intensity:0)-fear)*fade;

        if (!contact) contactStart=Double.NaN;
        else if (!Double.isFinite(contactStart)) { contactStart=now; side=-side; }
        float reserve=profile.reserve();
        double hold=profile.contactSeconds();
        double glance=.55+.8*profile.shyness();
        boolean avert=contact && (now-contactStart)%(hold+glance)>=hold;
        float amount=avertGaze ? intensity : avert ? Math.clamp(.38f+reserve,0,1) : 0;
        away+=(side*amount-away)*fade;
        return emotion;
    }

    float strength(String name,String current) {
        if (!Double.isFinite(last)) return name.equals(current) ? 1 : 0;
        return switch (name) {
            case "happy" -> happy;
            case "fear" -> fear;
            case "angry" -> angry;
            default -> 1;
        };
    }

    float gaze() { return -.16f*away; }

    IdleClips.Pose apply(IdleClips.Pose pose,float weight) {
        return apply(pose,weight,true,true);
    }

    IdleClips.Pose apply(IdleClips.Pose pose,float weight,boolean leftFree,boolean rightFree) {
        float reserve=profile.reserve();
        // One accent per change of mood. Updating intensity or extending a line
        // does not replay the flinch, double lift or emphatic nod.
        double t=Double.isFinite(last) ? (last-accentStart)*accentRate : 0;
        float flinch=current.equals("fear") ? fear*ReactionMotion.pulse(t,.18,.74) : 0;
        float lift=current.equals("happy") ? happy*(ReactionMotion.pulse(t,.31,.65)
                +.55f*ReactionMotion.pulse(t-.65,.21,.57)) : 0;
        float nod=current.equals("angry") ? angry*(ReactionMotion.pulse(t-.18,.22,.67)
                -.42f*ReactionMotion.pulse(t,.11,.22)) : 0;
        float openness=weight*(-reserve*4.5f+happy*4-fear*2+angry*2+lift*11+flinch*6);
        float arms=weight*(reserve*6+fear*9-angry*5+flinch*22+lift*7-5*nod);
        var w=pose.waist();
        var h=pose.head();
        var l=pose.left();
        var r=pose.right();
        return new IdleClips.Pose(
                new Rotation(w.pitch()+weight*(-reserve*2+happy*2+fear*5-angry*4+7*flinch+3*lift-4*nod),
                        w.yaw(),w.roll()+weight*(2*lift-2*flinch)),
                new Rotation(h.pitch()+weight*(-reserve*4-5*Math.abs(away)-fear*3+happy*2-6*flinch+3*lift-6*nod),
                        h.yaw()+weight*away*12,h.roll()+weight*(reserve*3+happy*2-fear*4-3*lift)),
                leftFree ? new Rotation(l.pitch()+arms,l.yaw(),l.roll()-openness) : l,
                rightFree ? new Rotation(r.pitch()+arms,r.yaw(),r.roll()+openness) : r);
    }
}
