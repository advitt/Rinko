package dev.byakushiki.avatar.client;

import net.minecraft.util.math.Vec3d;
import net.minecraft.util.Arm;
import org.joml.Quaternionf;

/** World-space geometry shared by the first-person arm and both character rigs. */
final class HandMotion {
    private HandMotion() {}

    static double lift(double seconds) {
        if (seconds<=0 || seconds>=.65) return 0;
        double phase=Math.min(1,Math.min(seconds/.18,(.65-seconds)/.35));
        return phase*phase*(3-2*phase);
    }

    static Vec3d right(float yaw) {
        double a=Math.toRadians(yaw);
        return new Vec3d(-Math.cos(a),0,-Math.sin(a));
    }

    // Aim from the hanging pose. Mapping +Y straight to a downward wrist instead
    // has an ambiguous roll exactly where the hand passes under the shoulder.
    static Quaternionf sleeve(Vec3d reach,float bodyYaw) {
        var n=reach.normalize();
        return new Quaternionf().rotateTo(0,-1,0,(float)n.x,(float)n.y,(float)n.z)
                .rotateY((float)Math.toRadians(-bodyYaw)).rotateX((float)Math.PI);
    }

    // Keep the two palm centres slightly apart so their cuffs cannot occupy the same space.
    static Vec3d gripPoint(Vec3d shoulder,Vec3d palm) {
        return palm.add(shoulder.subtract(palm).normalize().multiply(.075));
    }

    static Vec3d sleeveOrigin(float yaw,float pitch,Arm arm) {
        var side=right(yaw).multiply(arm==Arm.RIGHT?.39:-.39);
        var down=Vec3d.fromPolar(pitch+90,yaw);
        // Keep the shoulder below and behind the near plane, even while looking straight down.
        return side.add(down.multiply(.42)).subtract(Vec3d.fromPolar(pitch,yaw).multiply(.10));
    }

    static Arm nearest(Vec3d towards,float yaw,Arm previous) {
        double dot=right(yaw).dotProduct(towards);
        if (previous!=null && Math.abs(dot)<.30) return previous;
        return dot>=0?Arm.RIGHT:Arm.LEFT;
    }

    static Arm partner(Vec3d offset,float ourYaw,Arm ours,float theirYaw,Arm previous) {
        Vec3d relative=right(ourYaw).multiply(ours==Arm.RIGHT?.30:-.30).subtract(offset);
        double dot=right(theirYaw).dotProduct(relative);
        return previous!=null && Math.abs(dot)<.16?previous:dot>=0?Arm.RIGHT:Arm.LEFT;
    }

    static Vec3d shoulder(Vec3d pos,float yaw,Arm side,double height) {
        return pos.add(0,height,0).add(right(yaw).multiply(side==Arm.RIGHT?.30:-.30));
    }

    // Lower intersection of two reach spheres. Let the wrists swing forward together.
    static Vec3d meet(Vec3d a,Vec3d b,double ra,double rb,Vec3d forward,double swing) {
        Vec3d span=b.subtract(a);
        double d=Math.max(.001,span.length());
        Vec3d axis=span.multiply(1/d);
        // Share a transient overreach between both arms instead of pinning one wrist.
        if (d>=ra+rb) return a.lerp(b,ra/(ra+rb));
        double along=Math.clamp((d*d+ra*ra-rb*rb)/(2*d),-ra,ra);
        double drop=Math.sqrt(Math.max(0,ra*ra-along*along));
        var down=forward.multiply(swing+Math.abs(axis.y)*.45).add(0,-1,0);
        var normal=down.subtract(axis.multiply(down.dotProduct(axis))).normalize();
        return a.add(axis.multiply(along)).add(normal.multiply(drop));
    }
}
