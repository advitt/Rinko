package dev.byakushiki.avatar.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import java.util.UUID;

/** Add-on behaviour injected into the common renderer and action wheel. */
public interface AvatarIntegration {
    String id();
    String modelCommand();
    String emotion(UUID bot, long tick);
    default MotionProfile motion(UUID bot) { return MotionProfile.BALANCED; }
    default MotionProfile linkedMotion(UUID bot) { return null; }
    default float intensity(UUID bot) { return 1; }
    default boolean avertGaze(UUID bot) { return false; }
    default String identity(UUID bot) { return profile(bot); }
    default float trust(UUID bot) { return .5f; }
    default void contact(AbstractClientPlayerEntity bot,String zone,String type,String result) {}
    default String profile(UUID bot) { return null; }
    default boolean automaticModels() { return false; }
    default int expression(UUID bot) { return 0; }
    default String pose(UUID bot, long tick) { return emotion(bot, tick); }
    default void tick(MinecraftClient client) {}
    default void highFive(AbstractClientPlayerEntity bot) {}
    default boolean hugInRightSector() { return false; }
    default String dialogue(String name, String message) { throw new UnsupportedOperationException(); }
}
