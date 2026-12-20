package dev.byakushiki.avatar.client;

import static dev.byakushiki.avatar.client.IdleClips.Rotation;

/** Per-bot presentation only. Looking away never changes the bot's target. */
final class MovementStyle {
    MotionProfile profile=MotionProfile.BALANCED;
    boolean avertGaze;
    private double last=Double.NaN,contactStart=Double.NaN;
    private float happy,fear,angry,away,side=1;
    private String preview="";
    private double previewEnd;

    void preview(String emotion,double now) {
        preview=emotion;
        previewEnd=now+4;
    }

    String update(double now,MotionProfile target,String emotion,boolean contact) {
        return update(now,target,emotion,contact,1);
    }

    String update(double now,MotionProfile target,String emotion,boolean contact,float intensity) {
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
        if (emotion==null) emotion="";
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

    float gaze() { return -.16f*away; }

    IdleClips.Pose apply(IdleClips.Pose pose,float weight) {
        float reserve=profile.reserve();
        float openness=weight*(-reserve*4.5f+happy*4-fear*2+angry*2);
        float arms=weight*(reserve*6+fear*9-angry*5);
        var w=pose.waist();
        var h=pose.head();
        var l=pose.left();
        var r=pose.right();
        return new IdleClips.Pose(
                new Rotation(w.pitch()+weight*(-reserve*2+happy*2+fear*5-angry*4),w.yaw(),w.roll()),
                new Rotation(h.pitch()+weight*(-reserve*4-5*Math.abs(away)-fear*3+happy*2),
                        h.yaw()+weight*away*12,h.roll()+weight*(reserve*3+happy*2-fear*4)),
                new Rotation(l.pitch()+arms,l.yaw(),l.roll()-openness),
                new Rotation(r.pitch()+arms,r.yaw(),r.roll()+openness));
    }
}
