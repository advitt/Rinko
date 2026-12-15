package dev.byakushiki.avatar.client.model;

import java.util.Map;
import net.minecraft.util.Identifier;

public final class BedrockAsset {
    public final String id;
    public final BedrockModelConfig config;
    public final BedrockModelData.Geometry geometry;
    public final Map<String,BedrockModelData.AnimationDef> animations;
    public Identifier textureId;

    public BedrockAsset(String id, BedrockModelConfig config, String geometry, String animation) {
        this.id = id;
        this.config = config;
        this.geometry = BedrockModelData.parseGeometry(geometry);
        this.animations = BedrockModelData.parseAnimations(animation);
    }
}
