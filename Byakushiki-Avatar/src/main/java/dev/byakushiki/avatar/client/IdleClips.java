package dev.byakushiki.avatar.client;

import net.minecraft.client.util.math.MatrixStack;
import org.joml.Quaternionf;
import java.util.Random;
import java.util.List;
import java.util.ArrayList;

/** Additive keyframes in model degrees. Each joint has its own timing. */
final class IdleClips {
    private record Key(double time,float pitch,float yaw,float roll) {}
    record Rotation(float pitch,float yaw,float roll) {
        static final Rotation ZERO=new Rotation(0,0,0);
        Rotation plus(Rotation b) {
            if (b==ZERO) return this;
            return new Rotation(pitch+b.pitch,yaw+b.yaw,roll+b.roll);
        }
        void apply(MatrixStack m,float x,float y,float z) {
            if (pitch==0 && yaw==0 && roll==0) return;
            float rad=(float)Math.PI/180;
            m.translate(x,y,z);
            m.multiply(new Quaternionf().rotationZYX(roll*rad,yaw*rad,pitch*rad));
            m.translate(-x,-y,-z);
        }
    }

    /** Shape-preserving Hermite curves. Keep moving through passing keys, stop at holds and extrema. */
    private static final class Track {
        final Key[] keys;
        private final Rotation[] slopes;

        Track(Key... frames) {
            keys=new Key[frames.length+1];
            keys[0]=REST;
            System.arraycopy(frames,0,keys,1,frames.length);
            slopes=new Rotation[keys.length];
            slopes[0]=slopes[frames.length]=Rotation.ZERO;
            for (int i=1;i<frames.length;i++) {
                var a=keys[i-1]; var b=keys[i]; var c=keys[i+1];
                double before=b.time-a.time, after=c.time-b.time;
                slopes[i]=new Rotation(tangent((b.pitch-a.pitch)/before,(c.pitch-b.pitch)/after),
                        tangent((b.yaw-a.yaw)/before,(c.yaw-b.yaw)/after),
                        tangent((b.roll-a.roll)/before,(c.roll-b.roll)/after));
            }
        }

        private static float tangent(double in,double out) {
            return in*out<=0 ? 0 : (float)(2*in*out/(in+out));
        }

        Rotation at(double t,float weight,float mirror) {
            if (t<=0 || t>=keys[keys.length-1].time) return Rotation.ZERO;
            int i=1;
            while (t>keys[i].time) i++;
            var a=keys[i-1]; var b=keys[i];
            var m=slopes[i-1]; var n=slopes[i];
            double dt=b.time-a.time;
            float u=(float)((t-a.time)/dt);
            float blend=u*u*(3-2*u);
            float from=(float)dt*u*(1-u)*(1-u), to=(float)dt*u*u*(u-1);
            return new Rotation(weight*(a.pitch+blend*(b.pitch-a.pitch)+from*m.pitch+to*n.pitch),
                    mirror*weight*(a.yaw+blend*(b.yaw-a.yaw)+from*m.yaw+to*n.yaw),
                    mirror*weight*(a.roll+blend*(b.roll-a.roll)+from*m.roll+to*n.roll));
        }
    }

    private static Key rest(double t) { return new Key(t,0,0,0); }
    private static final Key REST=rest(0);
    // The head leads the turn. The far shoulder catches up as the gaze settles.
    private static final IdleClips LOOK=new IdleClips("look",
        new Track(rest(.18),new Key(.93,-2,12,4),new Key(1.95,-1,10,3),new Key(2.78,1,-1,-1),rest(3.28)),
        new Track(new Key(.43,-3,19,-4),new Key(1.04,-6,13,-8),new Key(1.82,-4,14,-7),new Key(2.47,-1,-4,2),rest(3.06)),
        new Track(rest(.22),new Key(.92,12,-3,-5),new Key(2.02,9,0,-4),new Key(2.85,-3,0,-1),rest(3.45)),
        new Track(rest(.28),new Key(1.1,-13,0,7),new Key(2.1,-9,0,5),new Key(2.9,4,0,1),rest(3.5)));
    // Bend from the waist, letting the hands trail behind the hips.
    private static final IdleClips PEEK=new IdleClips("peek",
        new Track(new Key(.34,2,0,-2),new Key(1.12,-14,4,6),new Key(2.08,-11,3,5),new Key(2.93,2,0,-1),rest(3.52)),
        new Track(new Key(.45,-4,-3,1),new Key(1.17,10,-4,8),new Key(1.78,14,-5,4),new Key(2.8,-4,0,-2),rest(3.46)),
        new Track(new Key(.26,5,0,-4),new Key(1.24,-20,0,-8),new Key(2.18,-16,0,-6),new Key(3.03,7,0,-3),rest(3.75)),
        new Track(new Key(.36,4,0,3),new Key(1.34,-24,0,5),new Key(2.26,-18,0,4),new Key(3.16,6,0,3),rest(3.82)));
    // Open the shoulders on an inhale, then release one arm before the other.
    private static final IdleClips STRETCH=new IdleClips("stretch",
        new Track(new Key(.46,-5,0,1),new Key(1.58,7,-4,8),new Key(2.5,5,-2,6),new Key(3.48,-4,1,-2),rest(4.28)),
        new Track(new Key(.38,-7,0,3),new Key(1.68,9,5,8),new Key(2.55,7,3,5),new Key(3.63,-6,0,-2),rest(4.36)),
        new Track(new Key(.42,10,0,-3),new Key(1.55,-22,0,-38),new Key(2.28,-18,0,-31),new Key(3.38,12,0,-5),new Key(3.87,-4,0,-3),rest(4.42)),
        new Track(new Key(.51,7,0,4),new Key(1.72,12,0,124),new Key(2.47,8,0,116),new Key(3.61,10,0,5),new Key(4.06,-3,0,2),rest(4.55)));

    // Let the shoulders settle at different times. Never key the resting gaze direction.
    private static final IdleClips RELAX=new IdleClips("relax",
        new Track(new Key(2.6,-1,1.8f,1.1f),new Key(5.3,-.4f,1.4f,.7f),
                new Key(8.8,.7f,-1.6f,-1.2f),new Key(11.9,-.6f,-1,-.8f),rest(15)),
        new Track(new Key(3.1,.55f,0,-.8f),new Key(5.9,.2f,0,-.5f),
                new Key(9.2,-.55f,0,.9f),new Key(12.4,.45f,0,.6f),rest(15)),
        new Track(new Key(2.8,3,0,-1.8f),new Key(5.8,2,0,-1),
                new Key(9.1,-2,0,-.5f),new Key(12.3,-1,0,-1.2f),rest(15)),
        new Track(new Key(3.2,-2,0,.7f),new Key(5.5,-1,0,.4f),
                new Key(9.4,3.4f,0,2),new Key(12.6,1,0,1.3f),rest(15)));

    // Look up, follow something briefly, then bring the chin back down.
    private static final IdleClips SKY=new IdleClips("sky",
        new Track(rest(.18),new Key(1,4,3,-2),new Key(2.6,3,-4,1),rest(3.9)),
        new Track(new Key(.86,17,9,-4),new Key(1.48,18,8,-3),new Key(2.58,13,-12,3),rest(3.6)),
        new Track(new Key(1.2,-6,0,-4),new Key(2.65,-3,0,-3),rest(4)),
        new Track(new Key(1.38,-3,0,3),new Key(2.87,-7,0,4),rest(4.12)));
    // Long exhale. The chin drops just after the shoulders release.
    private static final IdleClips SIGH=new IdleClips("sigh",
        new Track(new Key(1,4,0,0),new Key(2.03,-7,0,-2),new Key(2.68,-6,0,-2),rest(3.85)),
        new Track(new Key(.94,6,0,1),new Key(2.24,-12,3,-3),new Key(2.78,-9,4,-2),rest(3.96)),
        new Track(new Key(1.12,-6,0,-12),new Key(2.29,10,0,-1),new Key(3,-2,0,-3),rest(4)),
        new Track(new Key(.98,-5,0,10),new Key(2.14,9,0,1),new Key(2.87,-2,0,3),rest(3.93)));
    // Lift a hand into view and turn the head towards it.
    private static final IdleClips HAND=new IdleClips("hand",
        new Track(new Key(.92,-3,-6,-3),new Key(2.22,-2,-4,-1),rest(3.57)),
        new Track(new Key(.82,-12,-12,-6),new Key(1.8,-9,-9,4),new Key(2.48,-12,-14,2),rest(3.42)),
        new Track(new Key(1.14,-9,0,-5),new Key(2.48,-6,0,-4),rest(3.64)),
        new Track(new Key(.94,65,0,16),new Key(1.84,75,3,9),new Key(2.46,63,0,14),
                new Key(3.57,-5,0,4),rest(4.16)));

    // A sound catches the eye first. A second tilt follows after a short listening pause.
    private static final IdleClips LISTEN=new IdleClips("listen",
        new Track(rest(.12),new Key(.74,-3,8,-3),new Key(1.35,-5,9,-5),new Key(2.14,-6,5,-2),
                new Key(2.73,-4,3,-1),new Key(3.44,1,-1,1),rest(3.96)),
        new Track(new Key(.29,2,14,-4),new Key(.82,4,8,-12),new Key(1.41,3,6,-10),
                new Key(1.98,-2,10,6),new Key(2.53,-1,8,5),new Key(3.17,1,-2,-2),rest(3.72)),
        new Track(rest(.23),new Key(.92,-9,0,-9),new Key(2.26,-6,0,-5),new Key(3.42,3,0,-3),rest(4)),
        new Track(rest(.18),new Key(.83,12,0,4),new Key(2.06,9,-4,7),new Key(3.52,-4,0,2),rest(4.12)));

    // Balance on one foot, then the other. The trailing arm finishes last.
    private static final IdleClips SWAY=new IdleClips("sway",
        new Track(new Key(.38,-2,-3,-2),new Key(1.16,2,5,8),new Key(1.63,1,6,7),
                new Key(2.66,3,-6,-7),new Key(3.09,2,-5,-6),new Key(3.97,-2,2,2),rest(4.68)),
        new Track(new Key(.34,-4,4,3),new Key(1.03,6,-7,-4),new Key(1.56,4,-6,-4),
                new Key(2.49,7,8,5),new Key(3.12,3,6,4),new Key(3.83,-3,-2,-2),rest(4.46)),
        new Track(new Key(.28,5,0,-3),new Key(1.31,-9,4,-24),new Key(1.86,-6,0,-28),
                new Key(2.87,12,0,-48),new Key(3.22,9,0,-44),new Key(4.25,-5,0,-2),rest(4.84)),
        new Track(new Key(.44,6,0,4),new Key(1.34,13,0,49),new Key(1.79,9,0,45),
                new Key(2.97,-8,-3,23),new Key(3.33,-5,0,18),new Key(4.08,5,0,4),rest(4.62)));

    // Deliberate social gestures only play on request.
    private static final IdleClips WAVE=new IdleClips("wave",
        new Track(new Key(.24,-4,3,-2),new Key(.81,3,-7,5),new Key(1.33,1,-5,3),
                new Key(1.95,2,-4,4),new Key(2.64,-3,2,-2),rest(3.23)),
        new Track(new Key(.23,-6,-2,2),new Key(.64,4,7,-10),new Key(1.17,1,5,-7),
                new Key(1.78,3,4,-9),new Key(2.45,-5,-3,3),new Key(2.91,1,0,-1),rest(3.31)),
        new Track(new Key(.29,7,0,-3),new Key(.92,-12,0,-14),new Key(1.94,-9,0,-10),
                new Key(2.72,6,0,-3),rest(3.36)),
        new Track(new Key(.21,-9,0,5),new Key(.5,25,0,57),new Key(.8,31,3,120),
                new Key(1.12,22,2,87),new Key(1.42,30,4,119),new Key(1.72,23,1,93),
                new Key(2.01,29,3,116),new Key(2.32,24,0,75),new Key(2.74,7,0,6),
                new Key(3.05,-5,0,3),rest(3.45)));

    private static final IdleClips BOW=new IdleClips("bow",
        new Track(new Key(.37,3,0,0),new Key(.76,-15,0,0),new Key(1.16,-29,0,0),
                new Key(1.78,-27,0,0),new Key(2.47,2,0,0),rest(3.1)),
        new Track(new Key(.23,2,0,0),new Key(.69,-9,0,0),new Key(1.24,-6,0,0),
                new Key(1.88,-5,0,0),new Key(2.61,3,0,0),rest(3.24)),
        new Track(new Key(.4,-4,0,-3),new Key(1.23,22,0,-2),new Key(1.81,20,0,-2),
                new Key(2.62,-5,0,-4),rest(3.26)),
        new Track(new Key(.44,-4,0,3),new Key(1.27,22,0,2),new Key(1.86,20,0,2),
                new Key(2.67,-5,0,4),rest(3.32)));

    private static final List<IdleClips> CLIPS=List.of(LOOK,PEEK,SKY,SIGH,HAND,STRETCH,LISTEN,SWAY,WAVE,BOW);
    private static final List<IdleClips> AUTO=CLIPS.stream().filter(c->c!=WAVE && c!=BOW).toList();
    static final List<String> NAMES=CLIPS.stream().map(c->c.name).toList();

    private boolean needsHands() { return this==STRETCH || this==HAND || this==SWAY || this==WAVE; }

    record Hands(boolean leftFree,boolean rightFree) {
        static final Hands EMPTY=new Hands(true,true), FULL=new Hands(false,false);
        boolean bothBusy() { return !leftFree && !rightFree; }
        boolean available(float side) { return side>0 ? rightFree : leftFree; }
    }

    record Pose(Rotation waist,Rotation head,Rotation left,Rotation right) {
        static final Pose NONE=new Pose(Rotation.ZERO,Rotation.ZERO,Rotation.ZERO,Rotation.ZERO);
        // Let vanilla / the model keep its grip. Counter a portion of the torso
        // swing so an item does not point at the visitor during a bow.
        Pose protect(Hands hands,boolean carryingPose) {
            if (hands.leftFree && hands.rightFree) return this;
            // Keep held tools slightly raised and angled away from the torso.
            float raise=carryingPose ? 12 : 0;
            float pitch=raise-.65f*waist.pitch, yaw=-.4f*waist.yaw, roll=-.7f*waist.roll;
            return new Pose(waist,head,
                    hands.leftFree ? left : new Rotation(pitch,yaw+raise,roll-raise*.35f),
                    hands.rightFree ? right : new Rotation(pitch,yaw-raise,roll+raise*.35f));
        }
        Pose plus(Pose b) {
            if (b==NONE) return this;
            return new Pose(waist.plus(b.waist),head.plus(b.head),left.plus(b.left),right.plus(b.right));
        }
    }
    private final Track waist,head,left,right;
    private final double duration;
    private final String name;
    private IdleClips(String name,Track waist,Track head,Track left,Track right) {
        this.name=name;
        this.waist=waist; this.head=head; this.left=left; this.right=right;
        double end=0;
        for (Track track:List.of(waist,head,left,right)) end=Math.max(end,track.keys[track.keys.length-1].time);
        duration=end;
    }

    private Pose pose(double t,float weight,float side) {
        Rotation a=left.at(t,weight,side), b=right.at(t,weight,side);
        return new Pose(waist.at(t,weight,side),head.at(t,weight,side),side>0?a:b,side>0?b:a);
    }

    static Pose relax(double seconds,float weight) {
        return RELAX.pose(seconds%RELAX.duration,weight,1);
    }

    static final class Player {
        private final Random random;
        private final List<IdleClips> remaining=new ArrayList<>();
        private IdleClips previous;
        private IdleClips clip;
        private IdleClips requested;
        private String reason="ожидание первого кадра";
        private double start,last=Double.NaN,rate;
        private float side,weight,strength;
        private boolean manual;
        private Hands hands=Hands.EMPTY,performing=Hands.EMPTY;
        Rotation gaze=Rotation.ZERO;
        Player(int seed) { random=new Random(Integer.toUnsignedLong(seed)*0x9e3779b9L); }

        String status() {
            if (reason!=null) return "пауза — "+reason;
            if (requested!=null) return "в очереди "+requested.name;
            if (clip==null) return "ожидание";
            return last<start ? String.format(java.util.Locale.ROOT,"спокойная поза, %s через %.1f с",clip.name,start-last)
                    : "выполняется "+clip.name;
        }

        String request(String id) {
            if (reason!=null) return status();
            int index=NAMES.indexOf(id);
            if (index<0) return "доступны "+String.join(", ",NAMES);
            if (hands.bothBusy() && CLIPS.get(index).needsHands()) return "руки заняты";
            requested=CLIPS.get(index);
            return status();
        }

        private void choose(boolean carrying) {
            if (carrying) remaining.removeIf(IdleClips::needsHands);
            if (remaining.isEmpty()) {
                remaining.addAll(AUTO);
                if (carrying) remaining.removeIf(IdleClips::needsHands);
            }
            int index=random.nextInt(remaining.size());
            if (remaining.size()>1 && remaining.get(index)==previous) index=(index+1)%remaining.size();
            clip=remaining.remove(index);
            manual=false;
            side=random.nextBoolean() ? 1 : -1;
            rate=.84+random.nextDouble()*.12;
            strength=.78f+random.nextFloat()*.22f;
        }

        Pose sample(double now,String blocked,boolean carrying,MotionProfile profile,float room) {
            return sample(now,blocked,carrying ? Hands.FULL : Hands.EMPTY,profile,room);
        }

        Pose sample(double now,String blocked,Hands hands,MotionProfile profile,float room) {
            gaze=Rotation.ZERO;
            double dt=now-last;
            last=now;
            reason=blocked;
            this.hands=hands;
            boolean carrying=hands.bothBusy();
            if (blocked!=null || (carrying && requested!=null && requested.needsHands())) requested=null;
            if (!(dt>=0 && dt<=.5)) { clip=null; weight=0; dt=0; }
            if (requested!=null && (clip==null || now<start || weight==0)) {
                clip=requested;
                requested=null;
                start=now;
                rate=profile.tempo();
                manual=true;
                strength=1;
                side=hands.rightFree ? 1 : -1;
                weight=1;
            }
            // Choose the free side before the first key. A pickup mid-gesture
            // fades the gesture out instead of teleporting it to the other arm.
            boolean occupied=clip!=null && clip.needsHands() && !hands.available(side) && now>=start;
            boolean available=blocked==null && requested==null && !occupied;
            weight=Math.clamp(weight+(float)(dt*(available ? 3 : -5)),0,1);
            if (!available && (clip==null || now<start || weight==0)) {
                clip=null;
                return Pose.NONE;
            }
            if (clip==null || (now-start)*rate>=clip.duration) {
                if (!available) { clip=null; return Pose.NONE; }
                start=clip==null ? now+(4+random.nextDouble()*4)*profile.pause() :
                        start+clip.duration/rate+(9+random.nextDouble()*9)*profile.pause();
                choose(carrying);
                rate*=profile.tempo();
            }
            if (carrying && clip.needsHands() && now<start) {
                choose(true);
                rate*=profile.tempo();
            }
            if (now<start) {
                if (!carrying && !hands.available(side)) side=-side;
                return Pose.NONE;
            }
            previous=clip;
            double t=(now-start)*rate;
            float w=weight*weight*(3-2*weight);
            float amplitude=Math.min(clip==STRETCH ? 1.06f : 1.25f,strength*profile.amplitude());
            if (clip==WAVE) amplitude=Math.clamp(amplitude,.91f,1.035f);
            if (clip==BOW) amplitude=Math.clamp(amplitude,.82f,1.06f)*(.22f+.78f*room);
            if (!manual) amplitude*=.6f+.4f*room;
            // Read the same curve a little ahead of the neck for independently rigged eyes.
            float lead=(float)Math.clamp((now-start)/.09,0,1);
            gaze=clip.head.at(t+.14*rate,w*amplitude*lead*lead*(3-2*lead),side);
            if (!occupied) performing=hands;
            var pose=clip.pose(t,w*amplitude,side).protect(performing,false);
            if (manual || room>=1) return pose;
            // Keep the hands and glance visible without leaning into the visitor.
            var waist=pose.waist();
            if (waist.pitch()>=0) return pose;
            return new Pose(new Rotation(waist.pitch()*room,waist.yaw(),waist.roll()),
                    pose.head(),pose.left(),pose.right());
        }
    }
}
