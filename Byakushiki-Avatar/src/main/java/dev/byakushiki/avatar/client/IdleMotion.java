package dev.byakushiki.avatar.client;

import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.RotationAxis;

/** Per avatar. Sample game time directly so render passes never advance the rhythm. */
public final class IdleMotion {
    private final int seed;
    private final IdleClips.Player player;
    final ReactionMotion reaction=new ReactionMotion();
    final MovementStyle style=new MovementStyle();
    private final double phase, breathRate;
    private double last=Double.NaN;
    private float weight;
    private double turnTime=Double.NaN,turn;
    private float lastBody,lastHead;
    private int visibilityTick=-1;
    private boolean visible;

    public String observe(net.minecraft.client.network.AbstractClientPlayerEntity entity,
                        dev.tungstenbot.client.BotLook.Frame look,float delta) {
        var player=net.minecraft.client.MinecraftClient.getInstance().player;
        float proximity=0;
        boolean contact=false;
        if (player!=null && !player.isSpectator() && !player.isInvisibleTo(entity)) {
            var offset=player.getLerpedPos(delta).subtract(entity.getLerpedPos(delta));
            double distance=offset.length();
            if (distance<8 && distance>.001) {
                if (visibilityTick!=entity.age) {
                    visible=entity.canSee(player);
                    visibilityTick=entity.age;
                }
                double angle=Math.toRadians(look.head());
                double facing=(offset.z*Math.cos(angle)-offset.x*Math.sin(angle))/distance;
                if (visible) {
                    contact=look.attentive() && facing>.88;
                    proximity=ReactionMotion.proximity(offset.x,offset.y,offset.z,look.body(),look.head());
                }
            }
        }
        boolean mainLeft=entity.getMainArm()==net.minecraft.util.Arm.LEFT;
        boolean main=entity.getMainHandStack().isEmpty(), off=entity.getOffHandStack().isEmpty();
        double now=(entity.age+(double)delta)/20;
        var integration=BotModels.integration(entity);
        style.avertGaze=integration.avertGaze(entity.getUuid());
        String mood=style.update(now,BotModels.motion(entity),
                integration.emotion(entity.getUuid(),entity.getWorld().getTime()),contact,integration.intensity(entity.getUuid()));
        reaction.profile=style.profile;
        reaction.update(now,entity.getWorld().getTime()+(double)delta,look,
                Math.clamp(entity.limbAnimator.getSpeed(delta)*3,0,1),proximity,mainLeft?main:off,mainLeft?off:main);
        return mood;
    }

    /** Ease the resting pose out of the way, without writing to the entity's angles. */
    public void turning(double time,float bodyYaw,float headYaw) {
        double dt=time-turnTime;
        if (!(dt>=0 && dt<=.5)) turn=0;
        else if (dt>0) {
            double speed=Math.max(Math.abs(Math.IEEEremainder(bodyYaw-lastBody,360)),
                    Math.abs(Math.IEEEremainder(headYaw-lastHead,360)))/dt;
            double target=smooth((speed-6)/58);
            turn+=(target-turn)*(1-Math.exp(-dt/(target>turn ? .10 : .52)));
        }
        turnTime=time;
        lastBody=bodyYaw;
        lastHead=headYaw;
    }

    public IdleMotion(int seed) {
        this.seed=seed;
        player=new IdleClips.Player(seed);
        phase=random(0)*31;
        breathRate=1.35+random(1)*.35;
    }

    // Stable variation for each interval, including after a long gap off screen.
    private double random(int index) {
        int x=seed+0x9e3779b9*(index+1);
        x=(x^(x>>>16))*0x7feb352d;
        x=(x^(x>>>15))*0x846ca68b;
        return Integer.toUnsignedLong(x^(x>>>16)) / 4294967296.0;
    }

    private static double smooth(double x) {
        x=Math.clamp(x,0,1);
        return x*x*x*(10+x*(6*x-15));
    }

    // Hold a target, then ease towards the next one. Occasionally settle in the middle.
    private double shift(double t,double period,double travel,int salt) {
        double cycle=t/period;
        int n=(int)Math.floor(cycle);
        double a=random(salt+n), b=random(salt+n+1);
        double from=a<.2 ? 0 : (a-.6)*2.5;
        double to=b<.2 ? 0 : (b-.6)*2.5;
        return from+(to-from)*smooth(((cycle-n)*period-.45*random(salt+n+1000))/travel);
    }

    /** Negative during the open-eye pause. Preserve complete multi-blink sequences. */
    public float blink(double seconds,float duration) {
        if (duration<=0) return -1;
        double period=Math.max(4.6,duration+1.6);
        double t=seconds+phase;
        int n=(int)Math.floor(t/period);
        double elapsed=t-n*period-random(5*n+77)*Math.min(2.6,period-duration-.5);
        if (duration<=.4 && elapsed>duration && random(5*n+78)<.12)
            elapsed-=duration+.12;
        return elapsed>=0 && elapsed<duration ? (float)elapsed : -1;
    }

    public Pose sample(double seconds,float target,boolean authored) {
        return sample(seconds,target,authored,true);
    }

    public Pose sample(double seconds,float target,boolean authored,boolean free) {
        return sample(seconds,target,authored,free ? null : "действие",false);
    }

    public String control(String id) {
        return id==null ? player.status() : player.request(id);
    }

    public Pose sample(double seconds,float target,boolean authored,String blocked,boolean carrying) {
        double dt=seconds-last;
        last=seconds;
        target=Math.clamp(target,0,1);
        if (!(dt>=0 && dt<=.5)) weight=target;
        else weight+=Math.clamp(target-weight,(float)(-dt/.18),(float)(dt/.45));
        // Ignore small residual limb motion from interpolation after a stop.
        var gesture=player.sample(seconds,blocked!=null ? blocked : target<.72f ? "ходьба" : reaction.priority(seconds),
                carrying,style.profile,reaction.room());
        if (weight==0) return Pose.REST;
        double t=seconds+phase;
        double w=smooth(weight);
        double body=w*(authored ? .68 : 1)*style.profile.amplitude();
        double relaxed=body*(1-.88*turn);
        var base=reaction.apply(IdleClips.relax(t*(.88+.22*random(9)),(float)relaxed),seconds,(float)w);
        base=style.apply(base,(float)w);
        double angle=t*breathRate+.26*Math.sin(t*.51);
        double breath=Math.sin(angle)*(.88+.12*Math.sin(t*.73));
        double lean=shift(t,6.8,2.4,100);
        double glance=shift(t,2.38,.14,300);
        return new Pose((float)(relaxed*.34*lean),(float)(body*.105*breath),
                (float)(body*(.85*Math.sin(angle-.4)+.48*lean)),
                (float)(w*(.28*breath+.55*shift(t,4.8,1.65,500))),
                (float)(w*.62*shift(t-.15,2.38,1.32,300)),(float)(w*-.65*lean),
                (float)(w*(.065*glance+.22*reaction.eyesX+style.gaze())),
                (float)(w*(.035*shift(t,2.38,.14,700)+.1*reaction.eyesY)),base,gesture);
    }

    /** Model pixels and degrees. Carry flags down the hierarchy to avoid moving nested bones twice. */
    public record Pose(float x,float rise,float arm,float pitch,float yaw,float roll,float eyeX,float eyeY,
                       IdleClips.Pose base,IdleClips.Pose gesture) {
        public static final Pose REST=new Pose(0,0,0,0,0,0,0,0,IdleClips.Pose.NONE,IdleClips.Pose.NONE);
        private static final int UPPER=1, HEAD=2, ARM=4, EYE=8;

        public int apply(MatrixStack m,String key,int parents,float px,float py,float pz) {
            if (this==REST) return parents;
            int kind=switch (key) {
                case "upperbody","body","bipedbody","torso" -> UPPER;
                case "head","bipedhead" -> HEAD;
                case "leftarm","armleft","armleftupper","bipedleftarm",
                     "rightarm","armright","armrightupper","bipedrightarm" -> ARM;
                case "iris","iris2","leftiris","rightiris","pupil","leftpupil","rightpupil","leye","reye",
                     "lefteyepublic","righteyepublic","lefteyedot","righteyedot" -> EYE;
                default -> 0;
            };
            if (kind==0 || (parents&kind)!=0) return parents;
            if (kind==EYE) {
                if ((parents&HEAD)!=0) m.translate(eyeX,eyeY,0);
                return parents|EYE;
            }
            if ((parents&UPPER)==0) m.translate(x,rise,0);
            if (kind==UPPER) {
                base.waist().apply(m,px,py,pz);
                gesture.waist().apply(m,px,py,pz);
            }
            if (kind==HEAD) {
                base.head().apply(m,px,py,pz);
                gesture.head().apply(m,px,py,pz);
            }
            if (kind==ARM) {
                boolean left=key.startsWith("left") || key.startsWith("armleft") || key.equals("bipedleftarm");
                (left ? base.left() : base.right()).apply(m,px,py,pz);
                (left ? gesture.left() : gesture.right()).apply(m,px,py,pz);
            }
            if (kind==HEAD || kind==ARM) {
                m.translate(px,py,pz);
                if (kind==HEAD) {
                    m.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
                    m.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pitch));
                    m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(roll));
                } else m.multiply(RotationAxis.POSITIVE_X.rotationDegrees(arm));
                m.translate(-px,-py,-pz);
            }
            return parents|UPPER|kind;
        }
    }
}
