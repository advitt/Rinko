package dev.byakushiki.avatar.client;

import net.minecraft.util.math.Vec3d;

/** Camera framing relative to the partner, in blocks. The partner stays on the ground. */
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
    static float beat(double time,double a,double b,double c,double d) {
        return ramp(time,a,b)*(1-ramp(time,c,d));
    }

    /** Measured before the approach. Never chase the head while it is leaning. */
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
                float yaw,float roll,float lean,float breath,float first,float second,
                float give,float track,double eye,double ahead,double side,double rise,
                float sway,float pat,HighFiveMotion.Beat five) {
        float arm(int sign) { return five!=null ? five.arm(sign) : sign>0?wrap:follow; }
        float playerArm(int sign) { return five!=null ? five.playerArm(sign) : sign<0?first:second; }
        // The near arm rounds the player's side first. Unfold on the way out,
        // even on cancellation, before the arms swing back to rest.
        float fold(int sign) {
            double lead=sign>0 ? .08 : .26;
            return ease((near-lead)/(1-lead));
        }
        float shoulder(int sign) {
            if (five!=null) return sign==five.side() ? five.lift()+.38f*five.strike() : -.18f*five.lift();
            float raised=arm(sign);
            return raised*(1-fold(sign))*(variant.playerOver(sign)?.38f:1)
                    +lean*(variant.playerOver(sign)?-.36f:.25f)+.22f*squeeze;
        }
        float turn() {
            if (five!=null) return five.side()*(8*five.strike()-5*five.lift()-4*five.recoil());
            return 4*wrap-2*follow+7*near+3*squeeze+2.8f*sway;
        }
        float bend() {
            if (five!=null) return 5*five.strike()-3*five.recoil()+1.5f*five.lift();
            return 2*(wrap+follow)+3*lean+1.5f*squeeze+.55f*breath+.65f*pat;
        }
        // Keep the whole model at its interpolated world position, including during
        // interruption. Approach from the viewer's side and return to their live eye.
        Vec3d camera(Vec3d source,Vec3d feet,Vec3d partner,Vec3d forward,Vec3d right) {
            var offset=partner.subtract(feet).subtract(forward.multiply(ahead)).subtract(right.multiply(side));
            return source.add(offset.multiply(weight)).add(0,eye-rise,0);
        }
    }

    // Both arms open before contact and stay up while making room on the way out.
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
        // Let the first embrace soften, then answer with a shorter squeeze.
        float response=beat(t,4.70+late,5.19+late,5.33+late,6.04+late)*loosen;
        squeeze*=1-.36f*beat(t,4.20,4.70,4.81,5.26);
        squeeze+=.68f*response*(1-squeeze);
        float sway=(float)Math.sin((t-3.85)*1.97)*beat(t,2.70,3.72,5.24,6.43)*loosen;
        float pat=(beat(t,3.96,4.30,4.34,4.60)+.64f*beat(t,4.65,4.89,4.94,5.16))*loosen;
        float nestle=beat(t,2.63+late,3.49+late,5.54,6.28)*loosen;
        float nod=beat(t,6.79,7.21,7.31,8.02)*alive;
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
        // Bring the cheek alongside the camera. Larger heads need more room
        // laterally, not a large gap between the two torsos.
        double stop=Math.max(.228+1.12*size.radius,Math.clamp(.70*size.arm,.43,.555));
        double approach=Math.clamp(distance,stop,.99+Math.max(0,size.radius-.24));
        double ahead=approach+(stop-approach)*settle-.022*squeeze+.016*release+.005*breath;
        double side=(.105+.033*high+size.radius*.88+Math.max(0,-height)*.14)*settle-.010*squeeze;
        side+=.018*sway;
        double rise=.011*inhale-.012*squeeze+.006*breath-.014*nestle-.012*nod;
        float pitch=(float)(Math.clamp(height*21,-12,10)*entry-4*glance-5*lean
                -1.2*squeeze+.55*breath+2*release);
        // Look up before turning the cheek past the player. The body already turns in.
        float yaw=-5*glance-6*settle+(4+4*personality.shyness())*lean;
        float roll=-3*glance+(8-2*high)*lean-1.5f*squeeze-1.5f*release+.45f*breath;
        pitch+=-3.6f*nestle+1.4f*response-6*nod;
        yaw+=3.5f*nestle+2.7f*sway;
        roll+=2.6f*nestle-2.1f*sway-2*nod;
        float camera=beat(t,0,.92,7.53,END)*alive;
        return new Pose(variant,entry,settle,offer,follow,squeeze,closed,pitch,yaw,roll,lean,breath,
                first,second,release,camera,eye,ahead,side,rise,sway,pat,null);
    }
}
