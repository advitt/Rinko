package dev.rinko.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.rinko.Awareness;
import dev.byakushiki.avatar.client.BotModels;
import dev.byakushiki.avatar.client.HandLink;
import dev.byakushiki.avatar.client.InteractionPose;
import dev.byakushiki.avatar.client.Petting;
import dev.tungstenbot.bot.BotManager;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.*;

@Environment(EnvType.CLIENT)
final class Presence {
    private static final Map<AbstractClientPlayerEntity,Presence> states=new WeakHashMap<>();
    private static final Properties descriptions=new Properties();
    private static final java.nio.file.Path file=FabricLoader.getInstance().getConfigDir().resolve("rinko/appearance.properties");
    private boolean held,touch,rejected;
    private String previous="";

    static void register() {
        if (Files.isRegularFile(file)) try (var in=Files.newBufferedReader(file)) {
            descriptions.load(in);
        } catch (Exception e) { org.slf4j.LoggerFactory.getLogger("Rinko").warn("Cannot read appearance descriptions",e); }
        ClientCommandRegistrationCallback.EVENT.register((dispatcher,registry)->dispatcher.register(literal("rin-look")
                .then(argument("target",StringArgumentType.word()).then(argument("description",StringArgumentType.greedyString())
                        .executes(ctx->{
                            var mc=ctx.getSource().getClient();
                            String name=StringArgumentType.getString(ctx,"target");
                            var target="self".equalsIgnoreCase(name)?mc.player:mc.world.getPlayers().stream()
                                    .filter(p->name.equalsIgnoreCase(p.getGameProfile().getName()) && BotManager.getBot(name)!=null)
                                    .findFirst().orElse(null);
                            String value=StringArgumentType.getString(ctx,"description").strip();
                            if (target==null || value.length()>180 || value.isBlank()) {
                                ctx.getSource().sendError(Text.literal("Укажи self или имя бота рядом и описание до 180 символов"));
                                return 0;
                            }
                            var key=key(target);
                            if (value.equals("clear")) descriptions.remove(key); else descriptions.setProperty(key,value);
                            try {
                                Files.createDirectories(file.getParent());
                                try (var out=Files.newBufferedWriter(file)) { descriptions.store(out,"Rinko appearance"); }
                            } catch (java.io.IOException e) {
                                ctx.getSource().sendError(Text.literal("Не удалось сохранить описание")); return 0;
                            }
                            ctx.getSource().sendFeedback(Text.literal(value.equals("clear")?"Описание удалено":"Описание внешности сохранено"));
                            return 1;
                        })))));
    }

    private static String key(AbstractClientPlayerEntity p) {
        var model=BotModels.modelKey(p);
        String id=model==null?p.getSkinTextures().texture().toString():model;
        return UUID.nameUUIDFromBytes((p.getUuid()+"/"+id).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String describe(AbstractClientPlayerEntity p) {
        String kind=BotModels.modelKey(p)==null?"Minecraft "+p.getSkinTextures().model().name():
                BotModels.bedrock(p)==null?"Figura":"Bedrock";
        return kind+" · "+descriptions.getProperty(key(p),"appearance unknown");
    }

    static void tick(MinecraftClient mc) {
        if (mc.world==null || mc.player==null || mc.getServer()==null) return;
        for (var bot:BotManager.getBots()) {
            if (!(mc.world.getPlayerByUuid(bot.getUuid()) instanceof AbstractClientPlayerEntity target)) continue;
            var state=states.computeIfAbsent(target,k->new Presence());
            if (state.previous.isEmpty() || mc.player.age%20==0) {
                String body=describe(target),playerBody=describe(mc.player);
                String pair=body+"\n"+playerBody;
                if (!state.previous.equals(pair)) {
                    state.previous=pair;
                    send(target,"appearance",body,playerBody);
                }
            }
            boolean held=InteractionPose.holding(target) && (state.held || HandLink.occupied(target)!=null);
            if (held!=state.held) send(target,held?"holding_hands":"released");
            state.held=held;
            boolean touch=Petting.touching(target);
            if (touch!=state.touch) send(target,touch?"petted":"petting_ended");
            state.touch=touch;
            boolean rejected=Petting.rejected(target);
            if (rejected && !state.rejected) send(target,"petting_rejected");
            state.rejected=rejected;
        }
    }

    static void send(AbstractClientPlayerEntity bot,String action) { send(bot,action,"",""); }
    private static void send(AbstractClientPlayerEntity bot,String action,String body,String playerBody) {
        var mc=MinecraftClient.getInstance();
        var server=mc.getServer();
        if (server==null || mc.player==null) return;
        var owner=mc.player.getUuid();
        String name=bot.getGameProfile().getName();
        var id=bot.getUuid();
        var offered=action.equals("gift")?mc.player.getMainHandStack().copyWithCount(1):ItemStack.EMPTY;
        server.execute(()->Awareness.interact(server,owner,name,id,action,offered,body,playerBody));
    }
}
