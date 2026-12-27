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
        if (visible && adapter!=null) adapter.rootComponent.scrollLines(vertical);
    }

    static void draw(DrawContext c,int bottom) {
        if (!visible) return;
        var lines=Conversation.LOCAL.history();
        if (lines.isEmpty()) { reset(); return; }
        int width=panelWidth(c.getScaledWindowWidth())+4;
        int available=Math.min(bottom-23,Math.min(202,(int)(c.getScaledWindowHeight()*.48)));
        if (available<38) return;
        if (adapter==null || adapter.width()!=width || displayed!=lines) {
            boolean keep=adapter!=null && adapter.rootComponent.fromBottom()>1 && !displayed.isEmpty()
                    && lines.size()>=displayed.size() && displayed.getFirst()==lines.getFirst();
            double offset=keep ? adapter.rootComponent.position() : 0;
            int count=keep ? unread+lines.size()-displayed.size() : 0;
            reset();
            unread=count;
            var children=new ArrayList<Component>();
            contentHeight=0;
            for (int i=0;i<lines.size();i++) {
                var line=lines.get(i);
                int gap=i==0?0:lines.get(i-1).mine()==line.mine()?3:6;
                var row=wrap(line,width-26);
                int h=MessageBubble.bubbleHeight(row.size());
                children.add(new MessageBubble(false).content(row,line.mine(),0).animate(i==lines.size()-1?line.received():0)
                        .sizing(Sizing.fill(),Sizing.fixed(h)).margins(Insets.top(gap)));
                contentHeight+=h+gap;
            }
            int height=Math.min(available,contentHeight);
            adapter=OwoUIAdapter.createWithoutScreen(8,bottom-height,width,height,Panel::new);
            adapter.rootComponent.child().children(children);
            adapter.inflateAndMount();
            if (keep) adapter.rootComponent.restore(offset);
            else adapter.rootComponent.anchor(0);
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
        void scrollLines(double amount) { scrollBy(-amount*20,true,true); }
    }
}
