package dev.byakushiki.avatar.client;

import static dev.byakushiki.avatar.client.IdleClips.Rotation;

/** Follow the vanilla leg cycle without integrating a second clock. */
final class StrideMotion {
    private double last=Double.NaN;
    private float pace,run,phase;
    private boolean leftFree,rightFree;

    void update(double now,float limbPosition,float speed,boolean sprint,boolean leftFree,boolean rightFree) {
        double dt=now-last;
        last=now;
        phase=limbPosition*.6662f;
        this.leftFree=leftFree;
        this.rightFree=rightFree;
        float move=Math.clamp((speed-.04f)*1.65f,0,1);
        boolean reset=!(dt>=0 && dt<=.5);
        float follow=reset ? 1 : (float)(1-Math.exp(-dt/.085));
        pace+=(move-pace)*follow;
        run+=((sprint ? 1 : 0)-run)*(reset ? 1 : (float)(1-Math.exp(-dt/.16)));
        if (pace<.001f) pace=0;
    }

    // Straight Minecraft legs have no knee. Limit wide pendulum swings so the
    // trailing foot stays near the floor. Leave authored leg motion untouched.
    float legScale(float pitch) {
        if (pace==0 || Math.abs(pitch)<.001f) return 1;
        float limit=.55f+.18f*run;
        float angle=limit*(float)Math.tanh(pitch/limit);
        if (angle>0) angle*=1-.32f*angle;
        return 1+Math.min(1,pace*2)*(angle/pitch-1);
    }

    record Step(float x,float rise,IdleClips.Pose pose) {
        static final Step STILL=new Step(0,0,IdleClips.Pose.NONE);
    }

    Step sample(MotionProfile profile,boolean authored) {
        if (pace==0) return Step.STILL;
        float gain=pace*(.7f+.3f*profile.amplitude())*(authored ? .35f : 1);
        // Contact at each end of the leg swing. The chest rises twice per cycle.
        float shift=(float)Math.sin(phase-.16f);
        float contact=(float)Math.cos(2*phase-.42f);
        float twist=gain*(float)Math.cos(phase-.10f)*(4.8f+run*2.1f);
        float roll=gain*shift*(1.8f-.6f*run);
        float pitch=-gain*(3+run*6.5f+contact*(.7f+.45f*run));
        var waist=new Rotation(pitch,twist,roll);
        var head=new Rotation(-pitch*.68f,-twist*.78f,-roll*.82f);
        // The arms already swing with the legs. Add a small trailing arc and open the shoulders.
        float swing=gain*(float)Math.cos(phase-.46f)*(4+3*run);
        float open=gain*(2.5f+run*3.5f);
        var left=leftFree ? new Rotation(-swing,0,-open+.32f*swing) : Rotation.ZERO;
        var right=rightFree ? new Rotation(swing,0,open+.32f*swing) : Rotation.ZERO;
        return new Step(-gain*shift*.26f,-gain*contact*(.18f+.12f*run),
                new IdleClips.Pose(waist,head,left,right));
    }
}
