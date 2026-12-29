package dev.byakushiki.avatar.client;

import dev.byakushiki.client.BotLook;
import static dev.byakushiki.avatar.client.IdleClips.Rotation;

/** Additive reactions in model degrees. No navigation or interaction side effects. */
final class ReactionMotion {
    private double last=Double.NaN,noticed=-10,spoken=-10,until=-10;
    private int focus;
    private long line;
    private float yaw,speed,lean,brake,close,side;
    private boolean left,redirect;
    boolean leftFree=true,rightFree=true;
    private float cadence=1;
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

    static float pulse(double t,double peak,double end) {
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
            cadence=.5f+.5f*profile.tempo();
        }
    }

    String priority(double now) {
        return now<until ? "разговор" : redirect && now-noticed<1.6 ? "новая цель взгляда" : null;
    }

    IdleClips.Pose apply(IdleClips.Pose pose,double now,float weight) {
        return apply(pose,now,weight,weight);
    }

    IdleClips.Pose apply(IdleClips.Pose pose,double now,float weight,float speechWeight) {
        if (!Double.isFinite(last)) return pose;
        double t=now-spoken;
        float speech=ease((until-now)/.35)*ease(t/.18);
        float interest=pulse((now-noticed)*profile.tempo()-.16,.48,1.58)*side*(1-speech)*profile.amplitude();
        // Alternate a presenting hand and a smaller answering gesture. The head leads
        // each phrase. Both hands are at rest when the next phrase starts.
        double elapsed=Math.max(0,t*cadence);
        int phrase=(int)(elapsed/3.84);
        double p=elapsed-phrase*3.84;
        float amount=speech*profile.amplitude()*speechWeight;
        float beat=amount*(pulse(p,.28,.66)-.34f*pulse(p-.66,.17,.38)
                +.62f*pulse(p-1.04,.23,.62)+.85f*pulse(p-1.86,.32,.72)
                -.24f*pulse(p-2.58,.19,.42)+.44f*pulse(p-3,.23,.61));
        float reach=amount*(.54f+.46f*room());
        float present=reach*(pulse(p,.52,1.52)+.32f*pulse(p-.95,.28,.75));
        float answer=reach*pulse(p-1.94,.58,1.66);
        float open=reach*pulse(p-.2,.61,1.23);
        boolean lead=leftFree && (!rightFree || (left ^ (phrase%2!=0)));
        float turn=(lead ? -1 : 1)*(present-.72f*answer);
        float retreat=close*(10+profile.reserve()*3);
        var waist=pose.waist();
        var head=pose.head();
        var l=pose.left();
        var r=pose.right();
        if (leftFree) l=speechArm(l,-1,lead,!rightFree,present,answer,open);
        if (rightFree) r=speechArm(r,1,!lead,!leftFree,present,answer,open);
        return new IdleClips.Pose(
                new Rotation(waist.pitch()+weight*retreat-room()*(weight*brake+1.6f*beat),
                        waist.yaw()+4*turn,waist.roll()+weight*lean-1.5f*turn),
                new Rotation(head.pitch()-5*beat-weight*retreat*.45f,
                        head.yaw()-3*turn,head.roll()+weight*(5*interest-.45f*lean)+3.5f*turn),l,r);
    }

    private static Rotation speechArm(Rotation arm,float side,boolean lead,boolean only,
                                      float present,float answer,float open) {
        float lift=lead ? present : 0;
        float reply=!lead || only ? answer : 0;
        return new Rotation(arm.pitch()+34*lift+25*reply,arm.yaw()-side*(4*lift+7*reply),
                arm.roll()+side*(6*lift+(lead ? 11*open : 0)+20*reply));
    }
}
