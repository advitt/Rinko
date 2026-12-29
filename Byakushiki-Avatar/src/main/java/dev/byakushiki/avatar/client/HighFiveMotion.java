package dev.byakushiki.avatar.client;

import net.minecraft.util.math.Vec3d;
import static dev.byakushiki.avatar.client.HugMotion.beat;
import static dev.byakushiki.avatar.client.HugMotion.ease;

/** Player and partner approach the same palm, in camera-relative world space. */
final class HighFiveMotion {
    static final double CONTACT=.96, END=2.24, CANCEL=.48;

    record Beat(int side,float lift,float reach,float strike,float recoil) {
        float arm(int sign) { return sign==side ? lift : .19f*lift; }
        float playerArm(int sign) { return sign==side ? reach : 0; }

        Vec3d goal(Vec3d shoulder,Vec3d forward,Vec3d right,double length,int sign) {
            var out=right.multiply(sign);
            if (sign!=side) return shoulder.add(out.multiply(.28*length))
                    .add(forward.multiply(.33*length)).add(0,-length,0);
            // Prepare above and outside the shoulder. Let the palm travel forward
            // into the strike, then spring back without hinging the whole torso.
            double height=Math.clamp(.025-shoulder.y,-.28*length,.66*length);
            double wide=.74-.34*strike+.12*recoil;
            return shoulder.add(out.multiply(wide*length))
                    .add(0,height+(.14*(1-strike)+.036*recoil)*length,0)
                    .subtract(forward.multiply(length*(.60+.40*strike-.10*recoil)));
        }
    }

    // At the outer edge of interaction range, give the camera more time on
    // entry and exit without slowing the actual clap.
    static double clock(double elapsed,double distance) {
        double extra=Math.clamp((distance-2)*.34,0,.68);
        if (extra==0) return elapsed;
        if (elapsed<.65+extra) return elapsed*.65/(.65+extra);
        double time=elapsed-extra;
        return time<=1.38 ? time : 1.38+(time-1.38)*(END-1.38)/(END-1.38+extra);
    }

    static double cancelDuration(double distance) {
        return CANCEL*(1+Math.clamp(distance-2,0,2)*.55);
    }

    static HugMotion.Pose sample(double t,double cancel,HugMotion.Size size,double eyeHeight,
                                 double distance,int sign,MotionProfile style) {
        double elapsed=cancel<0 ? 0 : (t-cancel)*CANCEL/cancelDuration(distance);
        float fade=1-ease(elapsed/CANCEL);
        float lower=1-ease(elapsed/.37);
        t=clock(cancel>=0 ? Math.min(t,cancel) : t,distance);
        double lag=.06*style.reserve();
        float weight=beat(t,.06,.82,1.38,END)*fade;
        float track=beat(t,0,.63,1.58,END)*fade;
        float lift=beat(t,.16+lag,.64+lag,1.30,1.96)*lower;
        float reach=beat(t,.34,.77,1.23,1.82)*lower;
        float strike=beat(t,.66,CONTACT,CONTACT+.045,1.245)*lower;
        float recoil=beat(t,CONTACT,1.15,1.22,1.57)*lower;
        var five=new Beat(sign,lift,reach,strike,recoil);
        float nod=beat(t,1.23,1.46,1.49,1.92)*lower;
        float eyes=beat(t,.89,.97,1.02,1.14)*lower;
        double eye=Math.clamp(size.face()-eyeHeight,-.42,.12)*weight;
        double ahead=Math.clamp(.62+.86*size.arm(),.92,1.45)+.055*recoil-.034*strike;
        float pitch=(float)Math.clamp((eyeHeight-size.face())*19,-14,14)*weight+3*lift-6*nod+3*recoil;
        return new HugMotion.Pose(HugMotion.Variant.CLASSIC,weight,0,0,0,0,eyes,pitch,
                sign*(-6*lift+4*strike),sign*(4*lift-5*strike+4*recoil),0,0,0,0,0,track,
                eye,ahead,sign*(.028*lift-.065*strike),.027*lift-.042*strike+.024*recoil,0,0,five);
    }
}
