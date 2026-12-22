package dev.byakushiki.avatar.client;

import net.minecraft.util.math.Vec3d;

/** Coordinates are relative to the viewer's feet, in blocks. */
final class HugMotion {
    static final double END=8.65, CANCEL=.93;
    enum Variant {
        CLASSIC, WAIST, SHOULDERS;

        static Variant next(Variant last,java.util.random.RandomGenerator random) {
            var choices=values();
            if(last==null) return choices[random.nextInt(choices.length)];
            int i=random.nextInt(choices.length-1);
            return choices[i<last.ordinal()?i:i+1];
        }

        // The player and partner must take opposite routes on each side.
        boolean playerOver(int sign) {
            return this==SHOULDERS || (this==CLASSIC && sign<0);
        }
    }
    static float ease(double t) {
        t=Math.clamp(t,0,1);
        return (float)(t*t*t*(10+t*(6*t-15)));
    }
    private static float ramp(double time,double a,double b) { return ease((time-a)/(b-a)); }
    private static float beat(double time,double a,double b,double c,double d) {
        return ramp(time,a,b)*(1-ramp(time,c,d));
    }

    /** Measured before the step. Never chase the head while it is leaning. */
    record Size(double face,double radius,double shoulders,double halfSpan,double arm) {
        static final Size DEFAULT=new Size(1.62,.25,1.39,.31,.64);
        Size {
            face=bound(face,.76,2.4,1.62);
            radius=bound(radius,.13,.43,.25);
            shoulders=bound(shoulders,.52,face,face-.23);
            halfSpan=bound(halfSpan,.12,.6,.31);
            arm=bound(arm,.29,1.16,.64);
        }
        private static double bound(double x,double low,double high,double fallback) {
            return Math.clamp(Double.isFinite(x)?x:fallback,low,high);
        }
    }

    record Pose(Variant variant,float weight,float near,float wrap,float follow,float squeeze,float blink,float pitch,
                float yaw,float roll,float lean,float step,float breath,float first,float second,
                float give,float track,double eye,double ahead,double side,double rise) {
        float arm(int sign) { return sign>0?wrap:follow; }
        float playerArm(int sign) { return sign<0?first:second; }
        // The near arm rounds the player's side first. Unfold on the way out,
        // even on cancellation, before the arms swing back to rest.
        float fold(int sign) {
            double lead=sign>0 ? .08 : .26;
            return ease((near-lead)/(1-lead));
        }
        float shoulder(int sign) {
            float raised=arm(sign);
            return raised*(1-fold(sign))*(variant.playerOver(sign)?.38f:1)
                    +lean*(variant.playerOver(sign)?-.36f:.25f)+.22f*squeeze;
        }
        float turn() { return 4*wrap-2*follow+7*near+3*squeeze; }
        float bend() { return 2*(wrap+follow)+3*lean+1.5f*squeeze+.55f*breath; }
        double stepRise() { return .019*step*step; }

        Vec3d place(Vec3d start,Vec3d forward,Vec3d right) {
            return start.multiply(1-weight).add(forward.multiply(ahead*weight))
                    .add(right.multiply(side*weight)).add(0,rise+stepRise(),0);
        }
    }

    // Both arms open before the last step. Keep them up while making room on the way out.
    static Pose sample(double t,double cancel,Size size,double eyeHeight,double distance,MotionProfile personality) {
        return sample(t,cancel,size,eyeHeight,distance,personality,Variant.CLASSIC);
    }
    static Pose sample(double t,double cancel,Size size,double eyeHeight,double distance,
                       MotionProfile personality,Variant variant) {
        double late=.14*personality.reserve();
        // Raise the upper pair first and let the lower pair release first.
        float high=variant==Variant.SHOULDERS?1:variant==Variant.WAIST?-1:0;
        double partner=late+.14*high;
        double player=late-.17*high;
        double elapsed=cancel<0?0:t-cancel;
        float alive=1-ramp(elapsed,.08,CANCEL);
        float loosen=1-ramp(elapsed,0,.51);
        float reach=1-ramp(elapsed,.06,.74);
        if(cancel>=0) t=Math.min(t,cancel);
        float entry=beat(t,.23,1.97,6.86,END)*alive;
        float settle=beat(t,1.18,2.81,6.32,7.66)*reach;
        float lean=beat(t,1.81+late,3.12+late,6.02,7.10)*loosen;
        float offer=beat(t,.41+partner,1.91+partner,6.75-.17*high,8.27-.14*high)*reach;
        float follow=beat(t,.67+partner,2.14+partner,6.54-.17*high,8.03-.14*high)*reach;
        float closed=beat(t,2.17+late,2.53+late,6.10,6.48)*loosen;
        float squeeze=switch(variant) {
            case CLASSIC -> beat(t,2.73,3.57,4.50,5.80);
            case WAIST -> beat(t,2.88,3.96,4.92,5.99);
            case SHOULDERS -> beat(t,2.53,3.35,4.08,5.64);
        }*loosen;
        float inhale=beat(t,1.08,1.97,2.18,3.54)*alive;
        float release=beat(t,5.15,6.25,6.35,7.19)*alive;
        float breath=(float)Math.sin((t-3.68)*1.76)*lean;
        float glance=beat(t,.06,.47,.68,1.36)*alive;
        float first=beat(t,.93+player,2.49+player,6.57+.21*high,7.87+.16*high)*reach;
        float second=beat(t,1.20+player,2.78+player,6.31+.21*high,7.61+.16*high)*reach;

        // A short partner meets the player's shoulder. A larger head needs more room
        // beside the camera. Never walk backwards to a fixed starting mark.
        double height=eyeHeight-size.face;
        double stoop=Math.clamp(eyeHeight-size.shoulders-.36,-.075,.51);
        double eye=-stoop*settle-(.035-.027*high)*lean+.008*inhale+.004*breath;
        double stop=Math.max(.25+1.48*size.radius,Math.clamp(.84*size.arm,.49,.69));
        double approach=Math.clamp(distance,stop,1.04+Math.max(0,size.radius-.24));
        float stride=ease((distance-stop)/.99);
        float step=(float)(Math.sin((t-.32)*Math.PI*2/1.32)*beat(t,.23,.73,1.47,2.16)
                -Math.sin((t-6.98)*Math.PI*2/1.32)*beat(t,6.75,7.34,8.08,END))*stride*alive;
        double ahead=approach+(stop-approach)*settle-.022*squeeze+.016*release+.005*breath;
        double side=(.11+.056*high+size.radius*.82+Math.max(0,-height)*.14)*settle+.018*step-.012*squeeze;
        double rise=.011*inhale-.012*squeeze+.006*breath;
        float pitch=(float)(Math.clamp(height*21,-12,10)*entry-4*glance-5*lean
                -1.2*squeeze+.55*breath+2*release);
        // Look up before turning the cheek past the player. The body already turns in.
        float yaw=-5*glance-6*settle+(4+4*personality.shyness())*lean;
        float roll=-3*glance+(8-2*high)*lean-1.5f*squeeze-1.5f*release+.45f*breath;
        float camera=beat(t,0,.92,7.53,END)*alive;
        return new Pose(variant,entry,settle,offer,follow,squeeze,closed,pitch,yaw,roll,lean,step,breath,
                first,second,release,camera,eye,ahead,side,rise);
    }
}
