package dev.rinko.chat;

import dev.rinko.Conversation;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.*;
import net.minecraft.client.gui.DrawContext;
import java.util.ArrayList;
import java.util.List;
import static dev.rinko.chat.ChatHud.*;

final class History {
    static boolean visible=true;
    private static OwoUIAdapter<Panel> adapter;
    private static List<Conversation.Line> displayed=List.of();
    private static int contentHeight, unread;

    static void reset() {
        if (adapter!=null) adapter.dispose();
        adapter=null;
        displayed=List.of();
        unread=0;
    }

    static void scroll(double vertical) {
        if (!visible) return;
        if (adapter!=null) adapter.rootComponent.scrollLines(vertical);
        if (vertical>0 && (adapter==null || adapter.rootComponent.position()<=1)) Conversation.LOCAL.loadEarlier();
    }

    // A closed chat shows one complete bubble, always starting at the first line.
    static void preview(DrawContext c,int bottom) {
        var lines=Conversation.LOCAL.history();
        if (lines.isEmpty()) return;
        var last=lines.getLast();
        if (last.received()==0) return;
        int seconds=last.mine()?4:Math.clamp(4+last.text().length()/14,5,16);
        if (System.nanoTime()-last.received()>seconds*1_000_000_000L) return;
        var font=net.minecraft.client.MinecraftClient.getInstance().textRenderer;
        int limit=ChatLayout.previewWidth(c.getScaledWindowWidth());
        int dots=font.getWidth("…");
        var row=wrap(last,limit-2*MessageBubble.PAD-dots);
        int n=Math.min(row.size(),ChatLayout.previewRows(c.getScaledWindowHeight(),bottom));
        if (n==0) return;
        int h=MessageBubble.bubbleHeight(n);
        int width=MessageBubble.bubbleWidth(row,false)+(row.size()>n?dots:0);
        int x=8,y=bottom-h;
        round(c,x,y,width,h,8,last.mine()?ACCENT:0xf015121b);
        int ink=last.mine()?0xff2b1746:0xfff8f2ff;
        int top=y+MessageBubble.textInset(font.fontHeight);
        for (int i=0;i<n;i++)
            c.drawText(font,row.lines().get(i),x+MessageBubble.PAD,top+i*MessageBubble.STEP,ink,false);
        if (row.size()>n) c.drawText(font,"…",x+width-MessageBubble.PAD-dots,top+(n-1)*MessageBubble.STEP,ink,false);
    }

    static void draw(DrawContext c,int bottom) {
        if (!visible) return;
        var lines=Conversation.LOCAL.history();
        if (lines.isEmpty()) { reset(); return; }
        int width=ChatLayout.historyWidth(c.getScaledWindowWidth())+4;
        int available=ChatLayout.historyHeight(c.getScaledWindowHeight(),bottom);
        if (available<38) return;
        if (adapter==null || adapter.width()!=width || displayed!=lines) {
            int prepended=displayed.isEmpty()?-1:lines.indexOf(displayed.getFirst());
            boolean keep=adapter!=null && adapter.rootComponent.manual && prepended>=0
                    && (prepended>0 || adapter.rootComponent.fromBottom()>1)
                    && lines.size()>=displayed.size()+prepended && displayed.getFirst()==lines.get(prepended);
            double offset=keep ? adapter.rootComponent.position() : 0;
            int count=keep ? unread+lines.size()-displayed.size()-prepended : 0;
            reset();
            unread=count;
            var children=new ArrayList<Component>();
            contentHeight=0;
            for (int i=0;i<lines.size();i++) {
                var line=lines.get(i);
                int gap=i==0?0:lines.get(i-1).mine()==line.mine()?3:6;
                var row=wrap(line,width-26);
                int h=MessageBubble.bubbleHeight(row.size());
                if (keep && prepended>0 && i==prepended) offset+=contentHeight+gap;
                children.add(new MessageBubble(false).content(row,line.mine(),0).animate(i==lines.size()-1?line.received():0)
                        .sizing(Sizing.fill(),Sizing.fixed(h)).margins(Insets.top(gap)));
                contentHeight+=h+gap;
            }
            int height=Math.min(available,contentHeight);
            adapter=OwoUIAdapter.createWithoutScreen(8,bottom-height,width,height,Panel::new);
            adapter.rootComponent.child().children(children);
            adapter.inflateAndMount();
            if (keep) adapter.rootComponent.restore(offset);
            else adapter.rootComponent.anchor(Math.max(0,MessageBubble.bubbleHeight(wrap(lines.getLast(),width-26).size())-height));
            adapter.rootComponent.manual=keep;
            displayed=lines;
        }
        int height=Math.min(available,contentHeight);
        if (adapter.height()!=height || adapter.y()!=bottom-height) {
            var panel=adapter.rootComponent;
            double offset=panel.fromBottom();
            adapter.moveAndResize(8,bottom-height,width,height);
            panel.anchor(offset);
        }
        adapter.render(c,-1,-1,0);
        if (adapter.rootComponent.fromBottom()<=1) unread=0;
        if (unread>0) {
            var font=net.minecraft.client.MinecraftClient.getInstance().textRenderer;
            String label="↓ Новых — "+unread;
            int x=width-font.getWidth(label), y=bottom-height-16;
            round(c,x-4,y,font.getWidth(label)+8,13,5,ACCENT);
            c.drawText(font,label,x,y+2,0xff291d38,false);
        }
    }

    private static final class Panel extends ScrollContainer<FlowLayout> {
        private boolean manual;
        Panel(Sizing width,Sizing height) {
            super(ScrollDirection.VERTICAL,width,height,Containers.verticalFlow(Sizing.fill(),Sizing.content()));
            scrollbarThiccness(2).fixedScrollbarLength(18);
            scrollbar((c,x,y,w,h,tx,ty,tw,th,time,direction,active)->{
                if (active && fromBottom()>0) round(c,x,y,w,h,1,ACCENT);
            });
        }

        double position() { return scrollOffset; }
        void restore(double offset) { currentScrollPosition=scrollOffset=Math.min(maxScroll,offset); }
        double fromBottom() { return Math.max(0,maxScroll-scrollOffset); }
        void anchor(double offset) { currentScrollPosition=scrollOffset=Math.max(0,maxScroll-offset); }
        void scrollLines(double amount) { manual=true; scrollBy(-amount*20,true,true); }
    }
}
