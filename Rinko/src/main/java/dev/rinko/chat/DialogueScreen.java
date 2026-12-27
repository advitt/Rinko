package dev.rinko.chat;

import dev.rinko.Conversation;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatInputSuggestor;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.StackLayout;
import io.wispforest.owo.ui.core.*;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import static dev.rinko.chat.ChatHud.*;

public final class DialogueScreen extends BaseOwoScreen<StackLayout> {
    private final String initial;
    private TextFieldWidget field;
    private ChatInputSuggestor hints;
    private int history;
    private final Composer composer=new Composer();
    private final HistoryToggle toggle=new HistoryToggle();
    private static final int LIMIT=252;
    private boolean clipped;
    private String draft="";
    private static final int STEP=MessageBubble.STEP;
    private static final int SINGLE=MessageBubble.SINGLE;
    private double extra;
    private InputLines rows;
    private int first;
    private long blink;
    private boolean selecting;
    private long last=System.nanoTime();

    public DialogueScreen(String initial) {
        super(Text.literal("Rintawa"));
        this.initial=initial;
    }

    @Override public boolean shouldPause() { return false; }

    @Override protected OwoUIAdapter<StackLayout> createAdapter() {
        return OwoUIAdapter.create(this,Containers::stack);
    }

    @Override protected void build(StackLayout root) {
        composer.positioning(Positioning.relative(50,100));
        toggle.positioning(Positioning.relative(0,100)).sizing(Sizing.fixed(SINGLE));
        root.child(composer).child(toggle);
    }

    @Override protected void init() {
        int inset=height-inputY(client,height)-SINGLE;
        int w=Math.clamp(width/3,164,252);
        composer.sizing(Sizing.fixed(Math.min(w,width-72)),Sizing.fixed(SINGLE)).margins(Insets.bottom(inset));
        toggle.margins(Insets.of(0,inset,8,0));
        super.init();
        if (invalid) return;
        String value=field==null?initial:field.getText();
        field=new TextFieldWidget(textRenderer,composer.x()+8,composer.y()+MessageBubble.textInset(textRenderer.fontHeight),composer.width()-29,10,Text.literal("Сообщение"));
        field.setMaxLength(LIMIT);
        field.setDrawsBackground(false);
        field.setEditableColor(0xfffaf6ff);
        field.setFocusUnlocked(false);
        field.setFocused(true);
        hints=new ChatInputSuggestor(client,this,field,textRenderer,false,false,1,6,true,0xee17141e);
        rows=InputLines.wrap("",field.getWidth(),textRenderer::getWidth);
        field.setChangedListener(s->{
            blink=System.nanoTime();
            clipped=false;
            if (!s.equals(rows.text())) rows=InputLines.wrap(s,field.getWidth()-2,textRenderer::getWidth);
            hints.setWindowActive(s.startsWith("/"));
            if (s.startsWith("/")) hints.refresh();
            else { hints.clearWindow(); field.setSuggestion(null); }
        });
        field.setText(value);
        history=client.inGameHud.getChatHud().getMessageHistory().size();
        first=0;
        layout(1);
        if (command()) hints.refresh();
    }

    boolean command() { return field.getText().stripLeading().startsWith("/"); }

    int top() { return composer.y(); }

    private void layout(double dt) {
        int visible=Math.min(rows.size(),5);
        int row=rows.row(field.getCursor());
        first=Math.clamp(first,Math.max(0,row-visible+1),Math.min(row,rows.size()-visible));
        extra+=((visible-1)*STEP-extra)*(1-Math.exp(-dt*26));
        int height=SINGLE+(int)Math.round(extra);
        if (composer.height()!=height) composer.verticalSizing(Sizing.fixed(height));
        field.setY(top()+MessageBubble.textInset(textRenderer.fontHeight));
    }

    private int column(int row,int pos) {
        return textRenderer.getWidth(rows.text().substring(rows.start(row),Math.clamp(pos,rows.start(row),rows.end(row))));
    }

    private void drawLines(DrawContext c,long now) {
        int cursor=field.getCursor(),anchor=((dev.rinko.chat.mixin.Selection)field).rinko$anchor();
        int x=field.getX();
        c.enableScissor(composer.x()+6,top()+3,composer.buttonX()-10,composer.bottom()-3);
        for (int i=first;i<Math.min(rows.size(),first+5);i++) {
            int y=field.getY()+(i-first)*STEP;
            int lo=column(i,Math.min(cursor,anchor)),hi=column(i,Math.max(cursor,anchor));
            if (hi>lo) c.fill(x+lo,y-1,x+hi,y+9,0xff654b8c);
            c.drawText(textRenderer,rows.text().substring(rows.start(i),rows.end(i)),x,y,0xfffaf6ff,false);
            if (rows.row(cursor)==i && (now-blink)/500_000_000%2==0) {
                int caret=x+column(i,cursor);
                c.fill(caret,y-1,caret+1,y+9,ACCENT);
            }
        }
        c.disableScissor();
    }

    private void point(double x,double y,boolean extend) {
        int row=Math.clamp(first+(int)Math.floor((y-field.getY()+1)/STEP),0,rows.size()-1);
        field.setCursor(rows.hit(row,(int)(x-field.getX()),textRenderer::getWidth),extend);
    }

    private boolean ready() {
        return !field.getText().isBlank() && (command() || (Conversation.LOCAL.connected() && !Conversation.LOCAL.full()));
    }

    private void submit() {
        if (!ready()) return;
        if (clipped) {
            clipped=false;
            return; // Never send a truncated paste on the first Enter.
        }
        var network=client.getNetworkHandler();
        if (network==null) return;
        String raw=field.getText().strip();
        if (command()) {
            if (raw.length()==1) return;
            client.inGameHud.getChatHud().addToMessageHistory(raw);
            network.sendChatCommand(raw.substring(1));
        } else network.sendChatCommand("rin "+raw);
        close();
    }

    @Override public boolean keyPressed(int key,int scan,int mods) {
        if (command() && hints.keyPressed(key,scan,mods)) return true;
        if (key==GLFW.GLFW_KEY_ENTER || key==GLFW.GLFW_KEY_KP_ENTER) { submit(); return true; }
        if (key==GLFW.GLFW_KEY_UP || key==GLFW.GLFW_KEY_DOWN) {
            if (rows.size()>1 && !hasControlDown()) {
                int row=rows.row(field.getCursor());
                int next=Math.clamp(row+(key==GLFW.GLFW_KEY_UP?-1:1),0,rows.size()-1);
                if (row!=next) field.setCursor(rows.hit(next,column(row,field.getCursor()),textRenderer::getWidth),hasShiftDown());
                return true;
            }
            var entries=client.inGameHud.getChatHud().getMessageHistory();
            if (history==entries.size()) draft=field.getText();
            history=Math.clamp(history+(key==GLFW.GLFW_KEY_UP?-1:1),0,entries.size());
            field.setText(history==entries.size()?draft:entries.get(history));
            return true;
        }
        if (key==GLFW.GLFW_KEY_PAGE_UP || key==GLFW.GLFW_KEY_PAGE_DOWN)
            return mouseScrolled(0,0,0,key==GLFW.GLFW_KEY_PAGE_UP?5:-5);
        if (isPaste(key)) {
            int available=LIMIT-field.getText().length()+field.getSelectedText().length();
            boolean overflow=client.keyboard.getClipboard().length()>available;
            boolean handled=field.keyPressed(key,scan,mods);
            clipped=overflow;
            return handled;
        }
        return field.keyPressed(key,scan,mods) || super.keyPressed(key,scan,mods);
    }

    @Override public boolean charTyped(char character,int modifiers) {
        if (field.getText().length()==LIMIT && field.getSelectedText().isEmpty()) clipped=true;
        return field.charTyped(character,modifiers);
    }

    private int shift() { return height-top()-9; }

    @Override public boolean mouseClicked(double x,double y,int button) {
        if (command() && hints.mouseClicked(x,y+shift(),button)) return true;
        return super.mouseClicked(x,y,button);
    }

    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        if (button==0 && selecting) { point(x,y,true); return true; }
        return super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int button) {
        selecting=false;
        return super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical) {
        if (command() && hints.mouseScrolled(vertical)) return true;
        History.scroll(vertical);
        return true;
    }

    private String warning() {
        var chat=Conversation.LOCAL;
        int left=LIMIT-field.getText().length();
        return clipped ? "Текст обрезан до 252 знаков. Проверь его."
                : !command() && !chat.connected() ? "Нет связи. Подключи Minecraft в Ринтаве."
                : !command() && chat.full() ? "Очередь заполнена. Черновик сохранён."
                : left<=32 ? "Осталось знаков — "+left
                : !command() && chat.pending()>0 ? "Ожидают доставки — "+chat.pending() : "";
    }

    int bubbleBase() { return top()-(warning().isEmpty()?7:24); }

    @Override public void render(DrawContext c,int mx,int my,float delta) {
        if (invalid) { close(); return; }
        long now=System.nanoTime();
        layout((now-last)*1e-9);
        last=now;
        int x=composer.x(),y=top();
        int limit=bubbleBase();
        if (bubbleLeft<panelWidth(width)+12) limit=Math.min(limit,bubbleTop-5);
        if (command() && x<panelWidth(width)+12) limit=Math.min(limit,y-83);
        String warning=warning();
        History.draw(c,limit);
        super.render(c,mx,my,delta);
        if (command()) {
            c.getMatrices().push();
            c.getMatrices().translate(0,-shift(),0);
            hints.render(c,mx,my+shift());
            c.getMatrices().pop();
        }
        if (!warning.isEmpty()) {
            int w=textRenderer.getWidth(warning);
            round(c,(width-w)/2-5,y-16,w+10,13,5,0xe00b090f);
            c.drawText(textRenderer,warning,(width-w)/2,y-14,clipped?0xffffca8a:ACCENT,false);
        }
    }

    private final class HistoryToggle extends BaseComponent {
        @Override public boolean onMouseDown(double x,double y,int button) {
            if (button!=0) return false;
            History.visible=!History.visible;
            return true;
        }

        @Override public void draw(OwoUIDrawContext c,int mx,int my,float partialTicks,float delta) {
            int bottom=y+height;
            boolean hover=hovered;
            int ink=History.visible?0xff301e4e:ACCENT;
            round(c,x,bottom-SINGLE,SINGLE,SINGLE,9,History.visible?(hover?0xffede0ff:ACCENT):0xf50b090f);
            ChatShapes.draw(c,ChatShapes.Shape.HISTORY,x+3,bottom-15,12,12,0,ink);
            if (hover) c.drawTooltip(textRenderer,Text.literal(History.visible?"Скрыть историю":"Показать историю"),mx,my);
        }
    }

    private final class Composer extends BaseComponent {
        int bottom() { return y+height; }
        int buttonX() { return x+width-9; }
        boolean over(double mx,double my) {
            return Math.hypot(mx-buttonX(),my-bottom()+9)<=9;
        }

        @Override public boolean onMouseDown(double mx,double my,int button) {
            if (button!=0) return false;
            if (over(x+mx,y+my)) submit();
            else if (mx<width-19) {
                selecting=true;
                point(x+mx,y+my,hasShiftDown());
            }
            return true;
        }

        @Override public void draw(OwoUIDrawContext c,int mx,int my,float partialTicks,float delta) {
            int buttonX=buttonX(),buttonY=bottom()-9;
            round(c,x,y,width,height,9,0xf50b090f);
            boolean active=ready();
            round(c,buttonX-7,buttonY-7,14,14,7,active?(over(mx,my)?0xffede0ff:ACCENT):0xff302b39);
            ChatShapes.draw(c,ChatShapes.Shape.SEND,buttonX-6,buttonY-6,12,12,0,active?0xff301e4e:0xffa59aaf);
            if (field.getText().isEmpty()) {
                String hint=Conversation.LOCAL.connected()?"Сообщение…":"Подключи Rintawa";
                c.drawText(textRenderer,hint,field.getX(),field.getY(),0xffb7aebf,false);
            }
            if (rows.size()==1 && command()) field.render(c,mx,my,partialTicks);
            else drawLines(c,System.nanoTime());
        }
    }
}
