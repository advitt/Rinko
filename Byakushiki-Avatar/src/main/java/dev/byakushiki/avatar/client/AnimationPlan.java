package dev.byakushiki.avatar.client;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import java.util.function.Function;

/** Shared priorities. A model has one base pose and independent face, speech and action layers. */
public record AnimationPlan(String base, String face, String speech, String action, boolean standing,
                            boolean expressive, boolean manual) {
    public static String posture(AbstractClientPlayerEntity entity, boolean grounded) {
        if (!entity.isAlive()) return "DYING";
        if (entity.isSleeping()) return "SLEEPING";
        if (entity.hasVehicle()) return "SITTING";
        if (entity.isClimbing()) {
            double speed=entity.getY()-entity.prevY;
            return speed>.02 ? "LADDER_UP" : speed<-.02 ? "LADDER_DOWN" : "LADDER_STILLNESS";
        }
        if (entity.isSwimming()) return "SWIMMING";
        if (entity.isTouchingWater()) return "WATER";
        if (!grounded) return "AIRBORNE";
        if (entity.isInSneakingPose() || entity.isSneaking()) return "CROUCHING";
        return entity.getPose().name();
    }

    private static String first(Function<String,String> clip,String... names) {
        for (var name:names) {
            if (name==null || name.isBlank()) continue;
            var found=clip.apply(name);
            if (found!=null && !found.isEmpty()) return found;
        }
        return "";
    }

    public static AnimationPlan select(Function<String,String> clip, String posture, float walk, boolean sprint,
                                       String mood, String custom, boolean speaking, boolean manual,
                                       boolean hurt, boolean using, boolean offhand, boolean swing) {
        boolean standing="STANDING".equals(posture);
        boolean expressive=!posture.equals("SLEEPING") && !posture.equals("DYING");
        // The default integration also exposes its live emotion as a pose. A preview
        // or contact must never turn that older emotion into a second base clip.
        String alternate=custom==null ? "" : switch (custom) {
            case "happy","angry","fear","neutral","talk" -> "";
            default -> custom;
        };
        String base=manual ? "" : switch (posture) {
            case "DYING" -> first(clip,"death");
            case "SLEEPING" -> first(clip,"sleep");
            case "SITTING" -> first(clip,"ride","sit");
            case "LADDER_UP","LADDER_DOWN","LADDER_STILLNESS" ->
                    first(clip,posture.toLowerCase(java.util.Locale.ROOT),"climb","climbing");
            case "SWIMMING" -> first(clip,"swim");
            case "WATER" -> first(clip,"swim_stand","swim");
            case "AIRBORNE" -> first(clip,"jump","fly");
            case "CROUCHING" -> first(clip,walk>.12f ? "sneaking" : "","sneak","crouch");
            case "STANDING" -> walk>.12f ? first(clip,sprint ? "run" : "","walk")
                    : first(clip,alternate,"idle");
            default -> "";
        };
        String face=!expressive || manual ? "" : switch (mood) {
            case "happy" -> first(clip,"happy","smile","joy");
            case "angry" -> first(clip,"angry","anger");
            case "fear" -> first(clip,"fear","scared");
            default -> "";
        };
        String speech=expressive && !manual && (speaking || mood.equals("talk"))
                ? first(clip,"talk","speak","talking") : "";
        String action=!expressive || manual ? "" : first(clip,hurt ? "attacked" : "",
                using ? offhand ? "use_offhand" : "use_mainhand" : "", using ? "use_item" : "",
                using ? "use" : "",swing ? "swing_hand" : "",swing ? "swing" : "");
        return new AnimationPlan(base,face.equals(base) ? "" : face,speech,action,standing,expressive,manual);
    }

    public float restWeight(float walk) {
        return standing && !manual && action.isEmpty() && (base.isEmpty() || walk<=.12f)
                ? Math.clamp(1-Math.max(0,walk-.12f)/.88f,0,1) : 0;
    }

    public boolean free(boolean handsBusy) {
        return standing && !manual && action.isEmpty() && !handsBusy;
    }
}
