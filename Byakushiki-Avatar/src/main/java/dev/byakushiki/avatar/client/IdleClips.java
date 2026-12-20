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
        void apply(MatrixStack m,float x,float y,float z) {
            if (pitch==0 && yaw==0 && roll==0) return;
            float rad=(float)Math.PI/180;
            m.translate(x,y,z);
            m.multiply(new Quaternionf().rotationZYX(roll*rad,yaw*rad,pitch*rad));
            m.translate(-x,-y,-z);
        }
    }

    private record Track(Key... keys) {
        Rotation at(double t,float weight,float mirror) {
            if (t<=0 || t>=keys[keys.length-1].time) return Rotation.ZERO;
            Key a=REST;
            for (var b:keys) {
                if (t<=b.time) {
                    float u=(float)((t-a.time)/(b.time-a.time));
                    // Zero velocity and acceleration at both ends of a held pose.
                    u=u*u*u*(10+u*(6*u-15));
                    return new Rotation(weight*(a.pitch+u*(b.pitch-a.pitch)),
                            mirror*weight*(a.yaw+u*(b.yaw-a.yaw)),
                            mirror*weight*(a.roll+u*(b.roll-a.roll)));
                }
                a=b;
            }
            return Rotation.ZERO;
        }
    }

    private static Key rest(double t) { return new Key(t,0,0,0); }
    private static final Key REST=rest(0);
    // The head leads the turn. The far shoulder catches up as the gaze settles.
    private static final IdleClips LOOK=new IdleClips(
        new Track(rest(.18),new Key(.93,-2,12,4),new Key(1.95,-1,10,3),new Key(2.78,1,-1,-1),rest(3.28)),
        new Track(new Key(.43,-3,19,-4),new Key(1.04,-6,13,-8),new Key(1.82,-4,14,-7),new Key(2.47,-1,-4,2),rest(3.06)),
        new Track(rest(.22),new Key(.92,12,-3,-5),new Key(2.02,9,0,-4),new Key(2.85,-3,0,-1),rest(3.45)),
        new Track(rest(.28),new Key(1.1,-13,0,7),new Key(2.1,-9,0,5),new Key(2.9,4,0,1),rest(3.5)));
    // Bend from the waist, letting the hands trail behind the hips.
    private static final IdleClips PEEK=new IdleClips(
        new Track(new Key(.34,2,0,-2),new Key(1.12,-14,4,6),new Key(2.08,-11,3,5),new Key(2.93,2,0,-1),rest(3.52)),
        new Track(new Key(.45,-4,-3,1),new Key(1.17,10,-4,8),new Key(1.78,14,-5,4),new Key(2.8,-4,0,-2),rest(3.46)),
        new Track(new Key(.26,5,0,-4),new Key(1.24,-20,0,-8),new Key(2.18,-16,0,-6),new Key(3.03,7,0,-3),rest(3.75)),
        new Track(new Key(.36,4,0,3),new Key(1.34,-24,0,5),new Key(2.26,-18,0,4),new Key(3.16,6,0,3),rest(3.82)));
    // Open the shoulders on an inhale, then release one arm before the other.
    private static final IdleClips STRETCH=new IdleClips(
        new Track(new Key(.46,-5,0,1),new Key(1.58,7,-4,8),new Key(2.5,5,-2,6),new Key(3.48,-4,1,-2),rest(4.28)),
        new Track(new Key(.38,-7,0,3),new Key(1.68,9,5,8),new Key(2.55,7,3,5),new Key(3.63,-6,0,-2),rest(4.36)),
        new Track(new Key(.42,10,0,-3),new Key(1.55,-22,0,-38),new Key(2.28,-18,0,-31),new Key(3.38,12,0,-5),new Key(3.87,-4,0,-3),rest(4.42)),
        new Track(new Key(.51,7,0,4),new Key(1.72,12,0,124),new Key(2.47,8,0,116),new Key(3.61,10,0,5),new Key(4.06,-3,0,2),rest(4.55)));

    // Let the shoulders settle at different times. Never key the resting gaze direction.
    private static final IdleClips RELAX=new IdleClips(
        new Track(new Key(2.6,-1,1.8f,1.1f),new Key(5.3,-.4f,1.4f,.7f),
                new Key(8.8,.7f,-1.6f,-1.2f),new Key(11.9,-.6f,-1,-.8f),rest(15)),
        new Track(new Key(3.1,.55f,0,-.8f),new Key(5.9,.2f,0,-.5f),
                new Key(9.2,-.55f,0,.9f),new Key(12.4,.45f,0,.6f),rest(15)),
        new Track(new Key(2.8,3,0,-1.8f),new Key(5.8,2,0,-1),
                new Key(9.1,-2,0,-.5f),new Key(12.3,-1,0,-1.2f),rest(15)),
        new Track(new Key(3.2,-2,0,.7f),new Key(5.5,-1,0,.4f),
                new Key(9.4,3.4f,0,2),new Key(12.6,1,0,1.3f),rest(15)));

    // Look up, follow something briefly, then bring the chin back down.
    private static final IdleClips SKY=new IdleClips(
        new Track(rest(.18),new Key(1,4,3,-2),new Key(2.6,3,-4,1),rest(3.9)),
        new Track(new Key(.86,17,9,-4),new Key(1.48,18,8,-3),new Key(2.58,13,-12,3),rest(3.6)),
        new Track(new Key(1.2,-6,0,-4),new Key(2.65,-3,0,-3),rest(4)),
        new Track(new Key(1.38,-3,0,3),new Key(2.87,-7,0,4),rest(4.12)));
    // Long exhale. The chin drops just after the shoulders release.
    private static final IdleClips SIGH=new IdleClips(
        new Track(new Key(1,4,0,0),new Key(2.03,-7,0,-2),new Key(2.68,-6,0,-2),rest(3.85)),
        new Track(new Key(.94,6,0,1),new Key(2.24,-12,3,-3),new Key(2.78,-9,4,-2),rest(3.96)),
        new Track(new Key(1.12,-6,0,-12),new Key(2.29,10,0,-1),new Key(3,-2,0,-3),rest(4)),
        new Track(new Key(.98,-5,0,10),new Key(2.14,9,0,1),new Key(2.87,-2,0,3),rest(3.93)));
    // Lift a hand into view and turn the head towards it.
    private static final IdleClips HAND=new IdleClips(
        new Track(new Key(.92,-3,-6,-3),new Key(2.22,-2,-4,-1),rest(3.57)),
        new Track(new Key(.82,-12,-12,-6),new Key(1.8,-9,-9,4),new Key(2.48,-12,-14,2),rest(3.42)),
        new Track(new Key(1.14,-9,0,-5),new Key(2.48,-6,0,-4),rest(3.64)),
        new Track(new Key(.94,65,0,16),new Key(1.84,75,3,9),new Key(2.46,63,0,14),
                new Key(3.57,-5,0,4),rest(4.16)));

    private static final List<IdleClips> CLIPS=List.of(LOOK,PEEK,SKY,SIGH,HAND,STRETCH);
    static final List<String> NAMES=List.of("look","peek","sky","sigh","hand","stretch");

    record Pose(Rotation waist,Rotation head,Rotation left,Rotation right) {
        static final Pose NONE=new Pose(Rotation.ZERO,Rotation.ZERO,Rotation.ZERO,Rotation.ZERO);
    }
    private final Track waist,head,left,right;
    private final double duration;
    private IdleClips(Track waist,Track head,Track left,Track right) {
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
        Player(int seed) { random=new Random(Integer.toUnsignedLong(seed)*0x9e3779b9L); }

        private String name(IdleClips value) {
            return NAMES.get(CLIPS.indexOf(value));
        }

        String status() {
            if (reason!=null) return "пауза — "+reason;
            if (requested!=null) return "в очереди "+name(requested);
            if (clip==null) return "ожидание";
            return last<start ? String.format(java.util.Locale.ROOT,"спокойная поза, %s через %.1f с",name(clip),start-last)
                    : "выполняется "+name(clip);
        }

        String request(String id) {
            if (reason!=null) return status();
            int index=NAMES.indexOf(id);
            if (index<0) return "доступны "+String.join(", ",NAMES);
            requested=CLIPS.get(index);
            return status();
        }

        private void choose(boolean carrying) {
            if (carrying) remaining.removeIf(c->c==STRETCH || c==HAND);
            if (remaining.isEmpty()) {
                remaining.addAll(CLIPS);
                if (carrying) remaining.removeIf(c->c==STRETCH || c==HAND);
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
            double dt=now-last;
            last=now;
            reason=blocked;
            if (blocked!=null) requested=null;
            if (!(dt>=0 && dt<=.5)) { clip=null; weight=0; dt=0; }
            if (requested!=null && (clip==null || now<start || weight==0)) {
                clip=requested;
                requested=null;
                start=now;
                rate=profile.tempo();
                manual=true;
                strength=1;
                side=1;
                weight=1;
            }
            boolean available=blocked==null && requested==null;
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
            if (!manual && carrying && (clip==HAND || clip==STRETCH) && previous!=clip) {
                choose(true);
                rate*=profile.tempo();
            }
            if (now<start) return Pose.NONE;
            previous=clip;
            double t=(now-start)*rate;
            float w=weight*weight*(3-2*weight);
            float amplitude=Math.min(clip==STRETCH ? 1.06f : 1.25f,strength*profile.amplitude());
            if (manual || room>=1) return clip.pose(t,w*amplitude,side);
            // Keep the hands and glance visible without leaning into the visitor.
            var pose=clip.pose(t,w*amplitude*(.6f+.4f*room),side);
            var waist=pose.waist();
            if (waist.pitch()>=0) return pose;
            return new Pose(new Rotation(waist.pitch()*room,waist.yaw(),waist.roll()),
                    pose.head(),pose.left(),pose.right());
        }
    }
}
