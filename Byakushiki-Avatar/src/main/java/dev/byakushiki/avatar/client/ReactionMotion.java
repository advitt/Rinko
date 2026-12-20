package dev.byakushiki.avatar.client;

import dev.tungstenbot.client.BotLook;
import static dev.byakushiki.avatar.client.IdleClips.Rotation;

/** Additive reactions in model degrees. No navigation or interaction side effects. */
final class ReactionMotion {
    private double last=Double.NaN,noticed=-10,spoken=-10,until=-10;
    private int focus;
    private long line;
    private float yaw,speed,lean,brake,close,side;
    private boolean left,leftFree,rightFree,redirect;
    float eyesX,eyesY;
    MotionProfile profile=MotionProfile.BALANCED;

    static float proximity(double dx,double dy,double dz,float body,float head) {
        double horizontal=Math.hypot(dx,dz);
        if (horizontal<.001 || Math.abs(dy)>1.4) return 0;
        double direction=Math.atan2(-dx,dz);
        double facing=Math.max(Math.cos(direction-Math.toRadians(body)),Math.cos(direction-Math.toRadians(head)));
        return ease((1.85-horizontal)/1.05)*ease((facing+.1)/.65)*ease((1.4-Math.abs(dy))/.7);
    }

    float room() { return 1-ease(close/.65); }
    boolean speaking(double now) { return now<until; }

    private static float ease(double t) {
        t=Math.clamp(t,0,1);
        return (float)(t*t*(3-2*t));
    }

    private static float pulse(double t,double peak,double end) {
        return ease(t/peak)*ease((end-t)/(end-peak));
    }

    void update(double now,double tick,BotLook.Frame look,float walk,float proximity,
                boolean freeLeft,boolean freeRight) {
        double dt=now-last;
        last=now;
        if (!(dt>=0 && dt<=.5)) {
            yaw=look.body();
            speed=walk;
            lean=brake=close=eyesX=eyesY=0;
            noticed=spoken=until=-10;
            line=0;
            focus=0;
            dt=0;
        }
        if (dt>0) {
            float turn=(float)Math.IEEEremainder(look.body()-yaw,360);
            float follow=(float)(1-Math.exp(-dt*profile.tempo()/.16));
            lean+=(Math.clamp((float)(-turn/dt*.023),-4,4)-lean)*follow;
            brake=(float)(brake*Math.exp(-dt/.28))+Math.max(0,speed-walk)*5;
            brake=Math.min(5,brake);
            close+=(proximity-close)*(float)(1-Math.exp(-dt*profile.tempo()/(proximity>close?.14:.38)));
            float lead=(float)(1-Math.exp(-dt*profile.tempo()/.045));
            eyesX+=(look.gazeX()-eyesX)*lead;
            eyesY+=(look.gazeY()-eyesY)*lead;
        }
        speed=walk;
        yaw=look.body();
        if (look.attentive() && look.focus()!=focus) {
            focus=look.focus();
            redirect=Math.abs(look.gazeX())>.35f || Math.abs(look.gazeY())>.35f;
            if (redirect || now-noticed>10) noticed=now;
            side=look.gazeX()<0 ? -1 : 1;
        }
        leftFree=freeLeft;
        rightFree=freeRight;
        if (look.speechEnd()!=line) {
            line=look.speechEnd();
            spoken=now;
            until=now+(line-tick)/20;
            left=freeLeft && (!freeRight || !left);
        }
    }

    String priority(double now) {
        return now<until ? "разговор" : redirect && now-noticed<1.6 ? "новая цель взгляда" : null;
    }

    IdleClips.Pose apply(IdleClips.Pose pose,double now,float weight) {
        if (!Double.isFinite(last)) return pose;
        double t=now-spoken;
        float speech=ease((until-now)/.35)*ease(t/.18);
        float interest=pulse((now-noticed)*profile.tempo()-.16,.48,1.58)*side*(1-speech)*profile.amplitude();
        float beat=speech*(pulse(t,.28,.66)+.62f*pulse(t-.95,.23,.62)+.48f*pulse(t-2.85,.32,.82));
        float gesture=speech*(pulse(t,.52,1.35)+.72f*pulse(t-2.05,.55,1.52))*profile.amplitude();
        beat*=profile.amplitude();
        float retreat=close*(10+profile.reserve()*3);
        var waist=pose.waist();
        var head=pose.head();
        var l=pose.left();
        var r=pose.right();
        if (left && leftFree) l=new Rotation(l.pitch()+weight*34*gesture,l.yaw(),l.roll()-weight*9*gesture);
        if (!left && rightFree) r=new Rotation(r.pitch()+weight*34*gesture,r.yaw(),r.roll()+weight*9*gesture);
        return new IdleClips.Pose(
                new Rotation(waist.pitch()+weight*(retreat-room()*(brake+1.6f*beat)),waist.yaw(),waist.roll()+weight*lean),
                new Rotation(head.pitch()-weight*(5*beat+retreat*.45f),head.yaw(),head.roll()+weight*(5*interest-.45f*lean)),l,r);
    }
}
