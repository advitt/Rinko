package dev.byakushiki.avatar.client.model;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Optional model.json descriptor allowing external customization without touching code.
 */
public class BedrockModelConfig {
    public float scale = 1.0f;
    public float yOffset = 0.0f;
    public String geometry = "";
    public String animation = "";
    public String texture = "";
    public String heldItemRightBone = "";
    public String heldItemLeftBone = "";
    public Set<String> hiddenBones = new LinkedHashSet<>();
    public Map<String, Double> defaultVars = new LinkedHashMap<>();

    public void applyDefaults() {
        if (geometry==null) geometry="";
        if (texture==null) texture="";
        if (animation==null) animation="";
        if (heldItemRightBone==null) heldItemRightBone="";
        if (heldItemLeftBone==null) heldItemLeftBone="";
        if (!Float.isFinite(yOffset)) yOffset=0;
        if (hiddenBones==null) hiddenBones=new LinkedHashSet<>();
        if (defaultVars==null) defaultVars=new LinkedHashMap<>();
        if (!Float.isFinite(this.scale) || this.scale <= 0.0f) {
            this.scale = 1.0f;
        }
        this.defaultVars.putIfAbsent("v.player_size", 1.0);
        this.defaultVars.putIfAbsent("v.roaming.a", 0.0);
        this.defaultVars.putIfAbsent("v.roaming.b", 0.0);
        this.defaultVars.putIfAbsent("v.exp", 0.0);
        this.defaultVars.putIfAbsent("v.foxeye", 0.0);
        this.defaultVars.putIfAbsent("v.s", 72.0);
        this.defaultVars.putIfAbsent("v.f", 1.0);
    }
}
