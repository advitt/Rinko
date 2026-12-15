package dev.byakushiki.avatar.client;

import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import net.minecraft.util.math.RotationAxis;
import java.util.Locale;
import java.util.Map;
import java.util.EnumMap;

/** One winning attachment per physical arm, in the coordinates of the rendered model. */
public final class HandAnchors {
    private record Anchor(int rank,MatrixStack.Entry transform) {}
    private final Map<Arm,Anchor> hands=new EnumMap<>(Arm.class);

    public void clear() { hands.clear(); }

    public MatrixStack.Entry get(Arm side) {
        Anchor anchor=hands.get(side);
        return anchor==null ? null : anchor.transform;
    }

    public static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replace("_","").replace(" ","").replace("-","");
    }

    private static int rank(String name,boolean left) {
        if (!name.contains(left ? "left" : "right")) return 0;
        String side=left ? "left" : "right";
        if (name.equals(side+"itempivot") || name.equals(side+"handlocator") ||
                name.equals(side+"helditem") || name.equals(side+"item") ||
                name.equals("item"+side) || name.equals("item"+side+"hand")) return 3;
        if (name.equals(side+"hand") || name.equals("hand"+side)) return 2;
        if (name.equals(side+"arm") || name.equals("arm"+side) || name.equals("biped"+side+"arm")) return 1;
        return 0;
    }

    public void capture(String key,MatrixStack matrices,float x,float y,float z,
                        boolean explicitLeft,boolean explicitRight) {
        int left=explicitLeft ? 4 : rank(key,true);
        int right=explicitRight ? 4 : rank(key,false);
        if (left==0 && right==0) return;
        Arm side=left>right ? Arm.LEFT : Arm.RIGHT;
        int rank=Math.max(left,right);
        Anchor old=hands.get(side);
        if (old!=null && old.rank>=rank) return;
        matrices.push();
        try {
            // Approximate a standard hand only if the pack supplies no wrist or locator.
            if (rank==1) { y-=10; z-=2; }
            matrices.translate(x,y,z);
            matrices.scale(16,16,16);
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-90));
            hands.put(side,new Anchor(rank,matrices.peek().copy()));
        } finally {
            matrices.pop();
        }
    }

    public boolean push(Arm side,MatrixStack stack) {
        var anchor=get(side);
        if (anchor==null) return false;
        stack.push();
        stack.peek().getPositionMatrix().set(anchor.getPositionMatrix());
        stack.peek().getNormalMatrix().set(anchor.getNormalMatrix());
        return true;
    }

    public static boolean mainHand(Arm arm,Arm dominant) { return arm==dominant; }
}
