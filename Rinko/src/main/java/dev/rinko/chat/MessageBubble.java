package dev.rinko.chat;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.MinecraftClient;
import static dev.rinko.chat.ChatHud.*;

final class MessageBubble extends BaseComponent {
    static final int STEP=10, SINGLE=18, PAD=7;
    private final boolean preview;
    private Row row;
    private boolean mine;
    private int tail;
    private long received;

    MessageBubble(boolean preview) {
        this.preview=preview;
        sizing(Sizing.fill());
    }

    static int bubbleHeight(int lines) { return SINGLE+STEP*Math.max(0,lines-1); }
    static int bubbleWidth(Row row,boolean preview) {
        return Math.max(SINGLE,row.width()+2*PAD+(preview && row.size()>4?7:0));
    }
    static int textInset(int fontHeight) { return (SINGLE-fontHeight+1)/2; }

    MessageBubble content(Row row,boolean mine,int tail) {
        this.row=row;
        this.mine=mine;
        this.tail=tail;
        return this;
    }

    MessageBubble animate(long received) { this.received=received; return this; }

    @Override public void draw(OwoUIDrawContext c,int mx,int my,float partialTicks,float delta) {
        var font=MinecraftClient.getInstance().textRenderer;
        int w=bubbleWidth(row,preview);
        int left=preview?x+4:mine?x+width-4-w:x;
        int top=y+(received==0?0:(int)(4*Math.exp(-(System.nanoTime()-received)*1e-8)));
        int background=preview?0xf5f2e9ff:mine?ACCENT:0xf015121b;
        int ink=preview?0xff21182d:mine?0xff2b1746:0xfff8f2ff;
        var shape=preview ? (tail<0?ChatShapes.Shape.TAIL_LEFT:tail>0?ChatShapes.Shape.TAIL_RIGHT:ChatShapes.Shape.ROUND)
                : (mine?ChatShapes.Shape.RIGHT:ChatShapes.Shape.LEFT);
        ChatShapes.draw(c,shape,left,top,w,height,8,background);
        int count=preview?Math.min(row.size(),4):row.size();
        int start=top+textInset(font.fontHeight);
        for (int i=Math.max(0,-start/STEP);i<count && start+i*STEP<c.getScaledWindowHeight();i++)
            c.drawText(font,row.lines().get(i),left+PAD,start+i*STEP,ink,false);
        if (row.size()>count) c.drawText(font,"…",left+w-PAD-6,start+(count-1)*STEP,ink,false);
    }
}
