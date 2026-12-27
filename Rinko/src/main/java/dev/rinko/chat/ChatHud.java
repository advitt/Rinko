package dev.rinko.chat;

import dev.rinko.Conversation;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.StackLayout;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;
import org.joml.Vector4f;
import java.util.List;
import java.util.WeakHashMap;

public final class ChatHud implements ClientModInitializer {
    static final int ACCENT=0xffd5baff;
    private static final MinecraftClient MC=MinecraftClient.getInstance();
    private static final WeakHashMap<Conversation.Line,Row> rows=new WeakHashMap<>();
    private static final WeakHashMap<Conversation.Line,Row> previews=new WeakHashMap<>();
    static int bubbleLeft=Integer.MAX_VALUE,bubbleTop;
    private Conversation.Line seen;
    private OwoUIAdapter<StackLayout> speech;
    private MessageBubble preview;
    private float screenX,screenY;
    record Row(List<OrderedText> lines,int width,int limit) {
        int size() { return lines.size(); }
    }

    static int inputY(MinecraftClient mc,int h) {
        return h-(mc.interactionManager!=null && mc.interactionManager.hasStatusBars()?74:47);
    }
    static int panelWidth(int w) { return Math.clamp((int)(w*.30),118,224); }

    static Row wrap(Conversation.Line line,int limit) {
        return wrap(line,limit,rows);
    }

    private static Row wrap(Conversation.Line line,int limit,WeakHashMap<Conversation.Line,Row> cache) {
        var row=cache.get(line);
        if (row==null || row.limit()!=limit) {
            String text=!line.mine() && !line.name().isBlank() && (cache==rows || line.bot()==null)
                    ? line.name()+" · "+line.text() : line.text();
            var lines=MC.textRenderer.wrapLines(Text.literal(text),limit);
            row=new Row(lines,lines.stream().mapToInt(MC.textRenderer::getWidth).max().orElse(0),limit);
            cache.put(line,row);
        }
        return row;
    }

    static void round(DrawContext c,int x,int y,int w,int h,int radius,int color) {
        ChatShapes.draw(c,ChatShapes.Shape.ROUND,x,y,w,h,radius,color);
    }

    private Conversation.Line recent() {
        var list=Conversation.LOCAL.history();
        if (list.isEmpty()) return null;
        var line=list.getLast();
        if (line.mine() || System.nanoTime()-line.received()>Math.clamp(4+line.text().length()/14,5,16)*1_000_000_000L)
            return null;
        return line;
    }

    @Override public void onInitializeClient() {
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register(
                (handler,mc)->mc.execute(()->{
                    History.reset();
                    ChatShapes.reset();
                    if (speech!=null) speech.dispose();
                    speech=null;
                    preview=null;
                    seen=null;
                }));
        WorldRenderEvents.AFTER_ENTITIES.register(ctx->{
            seen=null;
            var line=recent();
            if (line==null || line.bot()==null || MC.player==null) return;
            var bot=ctx.world().getPlayerByUuid(line.bot());
            if (bot==null || !bot.isAlive() || bot.isInvisibleTo(MC.player)) return;
            var from=ctx.camera().getPos();
            var head=bot.getLerpedPos(ctx.tickCounter().getTickDelta(false)).add(0,bot.getStandingEyeHeight(),0);
            var d=head.subtract(from);
            var point=new Vector4f((float)d.x,(float)d.y,(float)d.z,1);
            ctx.positionMatrix().transform(point);
            ctx.projectionMatrix().transform(point);
            if (point.w<=0 || Math.abs(point.x)>point.w || Math.abs(point.y)>point.w || point.z>point.w) return;
            if (ctx.world().raycast(new RaycastContext(from,head,RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,MC.player)).getType()!=HitResult.Type.MISS) return;
            seen=line;
            screenX=.5f+.5f*point.x/point.w;
            screenY=.5f-.5f*point.y/point.w;
        });
        HudRenderCallback.EVENT.register((c,tick)->{
            bubbleLeft=Integer.MAX_VALUE;
            if (!MC.options.hudHidden && MC.currentScreen instanceof dev.byakushiki.avatar.client.ActionWheel) {
                History.draw(c,Math.min(inputY(MC,c.getScaledWindowHeight())-7,c.getScaledWindowHeight()*2/3));
                return;
            }
            if (MC.options.hudHidden || MC.currentScreen!=null && !(MC.currentScreen instanceof DialogueScreen)) return;
            var line=recent();
            int historyBottom=inputY(MC,c.getScaledWindowHeight())-7;
            if (line==null) {
                if (MC.currentScreen==null) History.draw(c,historyBottom);
                return;
            }
            int w=c.getScaledWindowWidth(),h=c.getScaledWindowHeight();
            int base=MC.currentScreen instanceof DialogueScreen dialog?dialog.bubbleBase():historyBottom;
            var row=wrap(line,Math.min(164,w/2-18),previews);
            int bw=MessageBubble.bubbleWidth(row,true);
            int bh=MessageBubble.bubbleHeight(Math.min(row.size(),4));
            int x=(w-bw)/2,y=base-bh;
            boolean side=seen==line;
            int px=Math.round(screenX*w),py=Math.round(screenY*h);
            if (side) {
                int gap=Math.clamp(w/16,18,55);
                boolean right=px+gap+bw<=w-5;
                x=right?px+gap:px-gap-bw;
                y=Math.clamp(py-bh-4,5,Math.max(5,base-bh));
                if (x<5 || History.visible && !Conversation.LOCAL.history().isEmpty() && x<panelWidth(w)+12) {
                    side=false;x=(w-bw)/2;y=base-bh;
                }
            }
            if (MC.currentScreen instanceof DialogueScreen dialog && dialog.command()) return;
            bubbleLeft=x; bubbleTop=y;
            if (MC.currentScreen==null) History.draw(c,x<panelWidth(w)+12?Math.min(historyBottom,y-5):historyBottom);
            int age=(int)((System.nanoTime()-line.received())/1_000_000);
            y+=(int)(6*Math.exp(-age/70.0));
            if (speech==null) {
                preview=new MessageBubble(true);
                speech=OwoUIAdapter.createWithoutScreen(x-4,y,bw+8,bh,Containers::stack);
                speech.rootComponent.child(preview);
                speech.inflateAndMount();
            } else if (speech.x()!=x-4 || speech.y()!=y || speech.width()!=bw+8 || speech.height()!=bh) {
                speech.moveAndResize(x-4,y,bw+8,bh);
            }
            preview.content(row,false,side?(x>px?-1:1):0);
            speech.render(c,-1,-1,0);
        });
    }
}
