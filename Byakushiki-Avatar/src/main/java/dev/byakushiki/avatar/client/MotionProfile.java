package dev.byakushiki.avatar.client;

import java.util.Map;

/** Persistent traits in [0,1]. Half is the original neutral motion. */
public record MotionProfile(float energy,float shyness,float expressiveness,float confidence) {
    public static final MotionProfile BALANCED=new MotionProfile(.5f,.5f,.5f,.5f);
    public static final Map<String,MotionProfile> PRESETS=Map.of(
            "balanced",BALANCED,
            "calm",new MotionProfile(.16f,.24f,.27f,.76f),
            "energetic",new MotionProfile(.94f,.12f,.93f,.84f),
            "shy",new MotionProfile(.36f,.95f,.32f,.16f));

    public MotionProfile {
        energy=unit(energy);
        shyness=unit(shyness);
        expressiveness=unit(expressiveness);
        confidence=unit(confidence);
    }

    private static float unit(float value) {
        return Float.isFinite(value) ? Math.clamp(value,0,1) : .5f;
    }

    float tempo() { return .75f+.5f*energy; }
    float amplitude() { return .6f+.8f*expressiveness; }
    float reserve() { return shyness-confidence; }
    float pause() { return 1.4f-.8f*energy; }
    float contactSeconds() { return 3.8f-2.9f*reserve(); }

    MotionProfile toward(MotionProfile to,float f) {
        if (equals(to) || f>=1) return to;
        return new MotionProfile(energy+(to.energy-energy)*f,shyness+(to.shyness-shyness)*f,
                expressiveness+(to.expressiveness-expressiveness)*f,confidence+(to.confidence-confidence)*f);
    }
}
