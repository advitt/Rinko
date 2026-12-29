package dev.byakushiki.avatar.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.byakushiki.bot.BotManager;
import dev.byakushiki.avatar.client.model.BedrockEntityRenderer;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.command.CommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.*;

public final class BotModels {
    private static final List<BotModels> integrations = new ArrayList<>();
    private final AvatarIntegration integration;
    private final Path packsDir;
    private final Path settings;
    private final Map<String,String> automatic = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Properties assignments = new Properties();
    private final Properties styles = new Properties();
    private static final List<String> MOODS=List.of("happy","fear","angry","clear");
    private final Map<String,Loaded> active = new HashMap<>();
    private static final Map<AbstractClientPlayerEntity,AvatarState> states = new WeakHashMap<>();
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger("Byakushiki/Models");

    public static void register(AvatarIntegration integration) {
        var models = new BotModels(integration);
        if (integrations.isEmpty()) ActionWheel.register(integration.id());
        integrations.add(models);
    }

    static void tick(MinecraftClient client) {
        for (var models : integrations) models.integration.tick(client);
    }

    // A bound character owns its renderer. Otherwise prefer an explicit assignment.
    private static BotModels owner(AbstractClientPlayerEntity player) {
        for (var models : integrations)
            if (models.integration.profile(player.getUuid()) != null) return models;
        for (var models : integrations)
            if (models.assignments.containsKey(player.getGameProfile().getName())) return models;
        for (var models : integrations)
            if (!models.integration.automaticModels()) return models;
        return integrations.getFirst();
    }

    public static AvatarIntegration integration(AbstractClientPlayerEntity player) {
        return owner(player).integration;
    }

    static MotionProfile motion(AbstractClientPlayerEntity player) {
        var models=owner(player);
        var linked=models.integration.linkedMotion(player.getUuid());
        if (linked!=null) return linked;
        var preset=MotionProfile.PRESETS.get(models.styles.getProperty(player.getGameProfile().getName(),"auto"));
        return preset!=null ? preset : models.integration.motion(player.getUuid());
    }

    private Path stylePath() { return settings.resolveSibling("motion.properties"); }

    private record Loaded(Rig rig, List<Identifier> textures,Set<String> hidden) {
        void close() {
            textures.forEach(MinecraftClient.getInstance().getTextureManager()::destroyTexture);
        }
    }

    private BotModels(AvatarIntegration integration) {
        this.integration=integration;
        var root=FabricLoader.getInstance().getConfigDir().resolve(integration.id());
        packsDir=root.resolve("models");
        settings=root.resolve("models.properties");
        try {
            Files.createDirectories(packsDir);
        } catch (IOException e) {
            LOG.error("Cannot create {}", packsDir, e);
        }
        ClientPlayConnectionEvents.JOIN.register((handler,sender,client) -> {
            if (client.getServer()!=null) reload(null);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler,client) -> clearCache());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher,registry) -> {
            var name = StringArgumentType.word();
            dispatcher.register(literal(integration.modelCommand()).executes(c -> reload(c.getSource()))
                    .then(literal("list").executes(c -> {
                        c.getSource().sendFeedback(Text.literal(packsDir + "\n" + String.join(", ",packs().keySet())));
                        return 1;
                    }))
                    .then(literal("reload").executes(c -> reload(c.getSource())))
                    .then(literal("motion").then(argument("bot",name)
                            .executes(c -> control(c,"motion",null))
                            .then(argument("preset",StringArgumentType.word())
                                    .suggests((c,b) -> CommandSource.suggestMatching(List.of("auto","balanced","calm","energetic","shy"),b))
                                    .executes(c -> control(c,"motion",StringArgumentType.getString(c,"preset"))))))
                    .then(literal("mood").then(argument("bot",name)
                            .then(argument("emotion",StringArgumentType.word())
                                    .suggests((c,b) -> CommandSource.suggestMatching(MOODS,b))
                                    .executes(c -> control(c,"mood",StringArgumentType.getString(c,"emotion"))))))
                    .then(literal("idle").then(argument("bot",name)
                            .executes(c -> control(c,"idle",null))
                            .then(argument("gesture",StringArgumentType.word())
                                    .suggests((c,b) -> CommandSource.suggestMatching(IdleClips.NAMES,b))
                                    .executes(c -> control(c,"idle",StringArgumentType.getString(c,"gesture"))))))
                    .then(literal("animations").then(argument("bot",name)
                            .executes(c -> control(c,"list",null))))
                    .then(literal("play").then(argument("bot",name).then(argument("clip",StringArgumentType.greedyString())
                            .suggests((c,b) -> {
                                var target=target(c);
                                return CommandSource.suggestMatching(target==null ? List.<String>of() : target.names(),b);
                            })
                            .executes(c -> control(c,"play",StringArgumentType.getString(c,"clip"))))))
                    .then(literal("stop").then(argument("bot",name)
                            .executes(c -> control(c,"stop",null))))
                    .then(literal("outfit").then(argument("bot",name)
                            .executes(c -> control(c,"outfit",null))
                            .then(argument("texture",StringArgumentType.greedyString())
                                    .executes(c -> control(c,"outfit",StringArgumentType.getString(c,"texture"))))))
                    .then(literal("glow").then(argument("bot",name)
                            .then(literal("on").executes(c -> control(c,"glow","on")))
                            .then(literal("off").executes(c -> control(c,"glow","off")))))
                    .then(literal("physics").then(argument("bot",name)
                            .then(literal("on").executes(c -> control(c,"physics","on")))
                            .then(literal("off").executes(c -> control(c,"physics","off")))))
                    .then(literal("clear").then(argument("bot",name)
                            .executes(c -> set(c.getSource(),StringArgumentType.getString(c,"bot"),null))))
                    .then(literal("set").then(argument("bot",name)
                            .suggests((c,b) -> CommandSource.suggestMatching(BotManager.getBots().stream().map(p -> p.getGameProfile().getName()),b))
                            .then(argument("model",StringArgumentType.greedyString())
                                    .suggests((c,b) -> CommandSource.suggestMatching(packs().keySet(),b))
                                    .executes(c -> set(c.getSource(),StringArgumentType.getString(c,"bot"),StringArgumentType.getString(c,"model")))))));
        });
    }

    private static AvatarState state(AbstractClientPlayerEntity player,Rig rig) {
        var state=states.get(player);
        if (state==null || state.rig!=rig) {
            state=new AvatarState(rig,player.getUuid().hashCode());
            states.put(player,state);
        }
        return state;
    }

    private record Target(AbstractClientPlayerEntity player,Rig rig) {
        Set<String> names() {
            if (rig.bedrock()==null) return state(player,rig).clips.keySet();
            var names=new TreeSet<>(rig.bedrock().animations.keySet());
            names.removeIf(k->k.startsWith("parallel") || k.startsWith("pre_parallel") || k.equals("gui"));
            return names;
        }
    }

    private Target target(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> c) {
        var bot=BotManager.getBot(StringArgumentType.getString(c,"bot"));
        var world=c.getSource().getWorld();
        if (bot==null || world==null ||
                !(world.getPlayerByUuid(bot.getUuid()) instanceof AbstractClientPlayerEntity player)) return null;
        var loaded=lookup(player);
        return loaded==null ? null : new Target(player,loaded.rig);
    }

    private int control(com.mojang.brigadier.context.CommandContext<FabricClientCommandSource> c,
                               String action,String value) {
        var src=c.getSource();
        var target=target(c);
        if (target==null) {
            src.sendError(Text.literal("Нужен бот с назначенной моделью в зоне видимости клиента."));
            return 0;
        }
        var player=target.player();
        String name=player.getGameProfile().getName();
        double now=(player.age+(double)src.getClient().getRenderTickCounter().getTickDelta(false))/20.0;
        var bedrock=target.rig().bedrock();
        if (action.equals("motion")) {
            if (value!=null) {
                if (!value.equals("auto") && !MotionProfile.PRESETS.containsKey(value)) {
                    src.sendError(Text.literal("Доступны auto, balanced, calm, energetic, shy"));
                    return 0;
                }
                Properties next=new Properties();
                next.putAll(styles);
                if (value.equals("auto")) next.remove(name); else next.setProperty(name,value);
                try (var writer=Files.newBufferedWriter(stylePath())) {
                    next.store(writer,"Motion presets by bot name");
                } catch (IOException e) { return error(src,e); }
                styles.clear();
                styles.putAll(next);
            }
            var profile=motion(player);
            src.sendFeedback(Text.literal(String.format(Locale.ROOT,
                    "%s → %s · энергия %.2f · застенчивость %.2f · выразительность %.2f · уверенность %.2f",
                    name,integration.linkedMotion(player.getUuid())!=null ? "Rintawa" : styles.getProperty(name,"auto"),profile.energy(),profile.shyness(),
                    profile.expressiveness(),profile.confidence())));
            return 1;
        }
        if (action.equals("idle") || action.equals("mood")) {
            var idle=bedrock==null ? state(player,target.rig()).idle :
                    BedrockEntityRenderer.idle(player.getUuid(),bedrock);
            if (action.equals("mood")) {
                if (!MOODS.contains(value)) {
                    src.sendError(Text.literal("Доступны "+String.join(", ",MOODS)));
                    return 0;
                }
                idle.style.preview(value.equals("clear") ? "" : value,now);
                src.sendFeedback(Text.literal(name+" → "+(value.equals("clear")?"эмоция сброшена":value+" · 4 с")));
                return 1;
            }
            src.sendFeedback(Text.literal(name+" → "+idle.control(value)));
            return 1;
        }
        if (bedrock!=null) {
            if (action.equals("list")) {
                src.sendFeedback(Text.literal(name+" → "+String.join(", ",target.names())));
                return 1;
            }
            if (!action.equals("play") && !action.equals("stop")) {
                src.sendError(Text.literal("Эта команда доступна для Figura."));
                return 0;
            }
            String clip=action.equals("stop") ? "" : value;
            if (!clip.isEmpty() && !target.names().contains(clip)) {
                src.sendError(Text.literal("Не найдена анимация "+clip));
                return 0;
            }
            BedrockEntityRenderer.play(player.getUuid(),bedrock,clip,now);
            src.sendFeedback(Text.literal(name+" → "+(clip.isEmpty() ? "автоматические анимации" : clip)));
            return 1;
        }
        var state=state(player,target.rig());
        String message;
        switch (action) {
            case "play" -> {
                if (!state.play(value,now)) {
                    src.sendError(Text.literal("Не найдена анимация "+value+". Доступны "+state.clips.keySet()));
                    return 0;
                }
                message="анимация "+value;
            }
            case "stop" -> {
                state.stop(now);
                message="автоматические анимации";
            }
            case "outfit" -> {
                if (value==null) message="текстуры "+state.outfits.keySet();
                else if (state.outfit(value)) message="текстура "+value;
                else {
                    src.sendError(Text.literal("Доступные текстуры "+state.outfits.keySet()));
                    return 0;
                }
            }
            case "glow" -> {
                if (state.emissive.isEmpty()) {
                    src.sendError(Text.literal("У модели нет текстур с суффиксом _e."));
                    return 0;
                }
                state.glow="on".equals(value);
                message="свечение "+value;
            }
            case "physics" -> {
                state.physics("on".equals(value));
                message="физика "+value;
            }
            default -> message=state.clips.isEmpty() ? "нет анимаций" : String.join(", ",state.clips.keySet());
        }
        src.sendFeedback(Text.literal(name+" → "+message));
        return 1;
    }

    private Map<String,Path> packs() {
        Map<String,Path> result = new TreeMap<>();
        try (var stream = Files.list(packsDir)) {
            stream.filter(p -> !Files.isSymbolicLink(p)).forEach(p -> {
                String filename = p.getFileName().toString();
                if (Files.isDirectory(p)) result.put(filename,p);
                else if (filename.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    result.put(filename,p);
                    result.putIfAbsent(filename.substring(0,filename.length()-4),p);
                }
            });
        } catch (IOException e) {
            LOG.warn("Cannot list models",e);
        }
        return result;
    }

    private void clearCache() {
        active.values().forEach(Loaded::close);
        states.clear();
        automatic.clear();
        active.clear();
        dev.byakushiki.avatar.client.model.BedrockEntityRenderer.clearStates();
        assignments.clear();
        styles.clear();
    }

    private int reload(FabricClientCommandSource src) {
        clearCache();
        if (Files.isRegularFile(stylePath())) {
            try (var in=Files.newBufferedReader(stylePath())) { styles.load(in); }
            catch (IOException | IllegalArgumentException e) { error(src,e); }
        }
        if (Files.isRegularFile(settings)) {
            try (var in = Files.newBufferedReader(settings)) {
                assignments.load(in);
            } catch (IOException | IllegalArgumentException e) {
                return error(src,e);
            }
        }
        for (String id : new HashSet<>(assignments.stringPropertyNames().stream().map(assignments::getProperty).toList())) {
            try { load(id); } catch (Exception e) { error(src,e); }
        }
        if (integration.automaticModels()) {
            var paths=packs();
            for (var entry : paths.entrySet()) {
                String id=entry.getKey();
                if (id.toLowerCase(Locale.ROOT).endsWith(".zip") && paths.containsKey(id.substring(0,id.length()-4))) continue;
                try {
                    load(id);
                    automatic.put(id,id);
                } catch (Exception e) { error(src,e); }
            }
        }
        if (src!=null) src.sendFeedback(Text.literal("Загружено моделей: " + active.size()+" "+active.keySet()));
        return active.size();
    }

    private int set(FabricClientCommandSource src, String bot, String id) {
        if (src.getClient().getServer()==null || (id!=null && BotManager.getBot(bot)==null)) {
            src.sendError(Text.literal("Нужен бот Byakushiki в локальном мире."));
            return 0;
        }
        try {
            var loaded = id == null ? null : load(id);
            Properties updated = new Properties();
            updated.putAll(assignments);
            if (id==null) updated.remove(bot); else updated.setProperty(bot,id);
            try (var out = Files.newBufferedWriter(settings)) {
                updated.store(out,"Local Byakushiki bot names and model packs");
            }
            assignments.clear();
            assignments.putAll(updated);
            var entity=BotManager.getBot(bot);
            if (entity!=null) BedrockEntityRenderer.forget(entity.getUuid());
            states.keySet().removeIf(p->p.getGameProfile().getName().equals(bot));
            active.entrySet().removeIf(entry -> {
                if (automatic.containsValue(entry.getKey()) || assignments.containsValue(entry.getKey())) return false;
                entry.getValue().close();
                return true;
            });
            src.sendFeedback(Text.literal(bot + " → " + (loaded==null ? "обычная модель" :
                    id + " (" + loaded.rig.format() + ", элементов: " + loaded.rig.count() + ")")));
            return 1;
        } catch (Exception e) { return error(src,e); }
    }

    private static int error(FabricClientCommandSource src, Exception ex) {
        LOG.warn("Model loading failed", ex);
        if (src!=null) src.sendError(Text.literal("Ошибка загрузки модели: " + ex.getMessage()));
        return 0;
    }

    private Loaded load(String id) throws IOException {
        if (active.containsKey(id)) return active.get(id);
        var path = packs().get(id);
        if (path == null) throw new IOException("Нет модели " + id + " в " + packsDir);
        var rig = ModelPack.load(path);
        if (rig.images().size()>16) throw new IOException("Больше 16 текстур");
        var loaded = new Loaded(rig,new ArrayList<>(),rig.lua()==null ? Set.of() : rig.lua().hiddenVanilla());
        try {
            long pixels = 0;
            for (byte[] bytes : rig.images()) {
                var png = ByteBuffer.wrap(bytes);
                if (bytes.length<24 || png.getLong()!=0x89504e470d0a1a0aL || png.getInt(12)!=0x49484452)
                    throw new IOException("Ожидалась текстура PNG");
                int w = png.getInt(16), h = png.getInt(20);
                if (w<1 || h<1 || w>4096 || h>4096 || (pixels+=(long)w*h)>16777216)
                    throw new IOException("Слишком большая текстура");
                var key = Identifier.of(integration.id(),"models/" + UUID.randomUUID());
                var texture = new NativeImageBackedTexture(NativeImage.read(bytes));
                MinecraftClient.getInstance().getTextureManager().registerTexture(key,texture);
                loaded.textures.add(key);
            }
            if (rig.bedrock()!=null) rig.bedrock().textureId=loaded.textures.getFirst();
            active.put(id,loaded);
            return loaded;
        } catch (IOException | RuntimeException e) {
            loaded.close();
            throw e;
        }
    }

    public static String modelKey(AbstractClientPlayerEntity player) {
        return assigned(player)==null?null:owner(player).assignments.getProperty(player.getGameProfile().getName());
    }

    public static boolean hasModel(AbstractClientPlayerEntity player) {
        return assigned(player)!=null;
    }

    private static Loaded assigned(AbstractClientPlayerEntity player) {
        if (integrations.isEmpty()) return null;
        return owner(player).lookup(player);
    }

    private Loaded lookup(AbstractClientPlayerEntity player) {
        if (active.isEmpty() || MinecraftClient.getInstance().getServer()==null) return null;
        String name=player.getGameProfile().getName();
        var bot=BotManager.getBot(name);
        if (bot==null || !bot.getUuid().equals(player.getUuid())) return null;
        var loaded=active.get(assignments.getProperty(name));
        if (loaded!=null || !integration.automaticModels()) return loaded;
        String id=integration.profile(player.getUuid());
        if (id==null || "off".equalsIgnoreCase(id) || "vanilla".equalsIgnoreCase(id)) return null;
        String fallback=automatic.getOrDefault(name,automatic.get("default"));
        return active.get("auto".equalsIgnoreCase(id) ? fallback : automatic.getOrDefault(id,fallback));
    }

    public static dev.byakushiki.avatar.client.model.BedrockAsset bedrock(AbstractClientPlayerEntity player) {
        var loaded=assigned(player);
        return loaded==null ? null : loaded.rig.bedrock();
    }

    public static void beginRender(AbstractClientPlayerEntity player) {
        var state=states.get(player);
        if (state!=null) state.hands.clear();
    }

    public static boolean pushHand(AbstractClientPlayerEntity player,net.minecraft.util.Arm arm,MatrixStack matrices) {
        var state=states.get(player);
        return state!=null && !player.isInvisible() && state.hands.push(arm,matrices);
    }

    public static boolean hidden(AbstractClientPlayerEntity player,String layer) {
        var loaded=assigned(player);
        return loaded!=null && loaded.hidden.contains(layer);
    }

    private static FiguraLua.Item item(net.minecraft.item.ItemStack stack,boolean offhand) {
        return new FiguraLua.Item(net.minecraft.registry.Registries.ITEM.getId(stack.getItem()).toString(),
                stack.getUseAction().name(),offhand);
    }

    public static boolean render(AbstractClientPlayerEntity player, BipedEntityModel<?> pose, MatrixStack matrices,
                                 VertexConsumerProvider buffers, int light, int overlay, int color) {
        var loaded=assigned(player);
        if (player.isInvisible() || loaded==null || loaded.rig.bedrock()!=null) return false;
        var bot=BotManager.getBot(player.getGameProfile().getName());
        if (bot==null) return false;
        float delta=MinecraftClient.getInstance().getRenderTickCounter().getTickDelta(false);
        double seconds=(player.age+(double)delta)/20;
        var look=dev.byakushiki.client.BotLook.sample(player,delta);
        if (look==null) return false;
        var state=state(player,loaded.rig);
        var position=player.getLerpedPos(delta);
        state.heldArm=HandLink.occupied(player);
        boolean paired=HugScreen.hideItems(player);
        state.equipment=paired ? FiguraLua.Equipment.empty(player.getMainArm()==net.minecraft.util.Arm.LEFT)
                : new FiguraLua.Equipment(
                item(state.heldArm==player.getMainArm()?net.minecraft.item.ItemStack.EMPTY:player.getMainHandStack(),false),
                item(state.heldArm==player.getMainArm().getOpposite()?net.minecraft.item.ItemStack.EMPTY:player.getOffHandStack(),true),
                player.isUsingItem(),player.getActiveHand()==net.minecraft.util.Hand.OFF_HAND,
                player.getMainArm()==net.minecraft.util.Arm.LEFT);
        var actionHand=player.isUsingItem() ? player.getActiveHand() : player.preferredHand;
        var actionArm=actionHand==net.minecraft.util.Hand.OFF_HAND ? player.getMainArm().getOpposite() : player.getMainArm();
        state.interaction=InteractionPose.get(player);
        state.customPose=integration(player).pose(player.getUuid(),player.getWorld().getTime());
        float together=HugScreen.paired(player);
        if(together>0) { pose.head.yaw*=1-together; pose.head.pitch*=1-together; }
        String mood=state.idle.observe(player,look,delta,state.interaction);
        state.mixer.inputs(mood,
                !paired && player.isUsingItem(),!paired && player.handSwinging,actionHand==net.minecraft.util.Hand.OFF_HAND,
                actionArm==net.minecraft.util.Arm.LEFT);
        var movement=new AvatarPhysics.Input(seconds,position.x,position.y,position.z,
                look.body(),look.head()+(state.interaction.pet()==null?0:state.interaction.pet().yaw()),
                look.pitch()+(state.interaction.pet()==null?0:state.interaction.pet().pitch()),(float)Math.toDegrees(-pose.leftLeg.pitch),(float)Math.toDegrees(-pose.rightLeg.pitch),
                player.isInSneakingPose(),player.isSwimming());
        boolean grounded=player.isOnGround() || bot.isOnGround();
        AvatarRenderer.render(loaded.rig,loaded.textures,pose,matrices,buffers,light,overlay,color,new AvatarRenderer.Motion((float)seconds,
                grounded && !player.hasVehicle()
                        ? Math.clamp(player.limbAnimator.getSpeed(delta)*3f,0f,1f) : -1f, player.isSprinting(),
                look.gazeX(),look.gazeY(),player.getPose().name(),player.hasVehicle(),
                !grounded && !player.isSwimming() && !player.hasVehicle(),
                AnimationPlan.posture(player,grounded),player.hurtTime>0),state,movement);
        return true;
    }
}
