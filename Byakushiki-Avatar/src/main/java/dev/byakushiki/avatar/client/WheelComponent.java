package dev.byakushiki.avatar.client;

import com.mojang.blaze3d.systems.RenderSystem;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Identifier;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

final class WheelComponent extends BaseComponent {
    private static final Identifier MASK=Identifier.of("byakushiki_avatar","textures/gui/actions.png");
    final WheelCaption caption=new WheelCaption();
    private final IntFunction<String> label;
    private final IntConsumer choose;
    private final boolean gift;
    private final WheelMotion motion=new WheelMotion();
    private long last=System.nanoTime();
    private int keyboard=-1;

    WheelComponent(IntFunction<String> label, IntConsumer choose, boolean gift) {
        this.label=label;
        this.choose=choose;
        this.gift=gift;
        sizing(Sizing.fill(100));
    }

    void pointerMoved() { keyboard=-1; }

    void step(int direction) {
        int current=keyboard<0?motion.active:keyboard;
        keyboard=current<0?1:Math.floorMod(current+direction,4);
    }

    void confirm() { choose.accept(keyboard<0?motion.active:keyboard); }

    @Override public boolean onMouseDown(double x,double y,int button) {
        if (button!=0) return false;
        var layout=WheelLayout.fit(width,height);
        choose.accept(motion.hit(layout.localX(x),layout.localY(y)));
        return true;
    }

    @Override public void draw(OwoUIDrawContext c,int mx,int my,float partialTicks,float delta) {
        long now=System.nanoTime();
        float dt=Math.clamp((now-last)/1e9f,0f,.05f); last=now;
        var layout=WheelLayout.fit(width,height);
        float x=layout.localX(mx-this.x),y=layout.localY(my-this.y);
        var m=c.getMatrices();
        m.push();
        m.translate(this.x+layout.centerX(),this.y+layout.centerY(),0);
        m.scale(layout.scale(),layout.scale(),1);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        try {
            int next=keyboard<0?motion.hit(x,y):keyboard;
            if (keyboard>=0) {
                x=(float)Math.cos(WheelMotion.angle(next))*124;
                y=(float)Math.sin(WheelMotion.angle(next))*124;
            }
            var window=MinecraftClient.getInstance().getWindow();
            float pixelsPerUnit=layout.scale()*window.getFramebufferHeight()/window.getScaledHeight();
            float captionScale=WheelLayout.captionScale(width,height)/layout.scale();
            float captionWidth=next<0?0:caption.prepare(label.apply(next),pixelsPerUnit,captionScale);
            motion.update(next,x,y,captionWidth,dt);
            float reveal=.82f+.18f*motion.open.value;
            float alpha=Math.clamp(motion.open.value,0f,1f);
            for (int i=0;i<4;i++) {
                float w=motion.sectors[i].value, t=Math.clamp(w,0f,1f);
                mask(c,0,0,512/1.36f*reveal*(1+w*17/174),512*i,0,512,
                        mix(0,0xd1bcff,t),alpha);
                float r=(115+12*w)*reveal;
                if (gift && i==3) {
                    RenderSystem.setShaderColor(1,1,1,1);
                    m.push();
                    m.translate(r*Math.cos(WheelMotion.angle(i)),r*Math.sin(WheelMotion.angle(i)),0);
                    m.scale(reveal,reveal,1);
                    int ink=(Math.round(alpha*255)<<24)|mix(0xf7f5fb,0x211038,t);
                    c.fill(-16,-5,-2,2,ink); c.fill(2,-5,16,2,ink);
                    c.fill(-14,4,-2,16,ink); c.fill(2,4,14,16,ink);
                    for (int j=0;j<2;j++) {
                        c.fill(0,-9,10,-6,ink); c.fill(9,-15,12,-8,ink);
                        c.fill(5,-16,10,-13,ink); c.fill(3,-14,6,-11,ink); c.fill(0,-12,4,-9,ink);
                        m.scale(-1,1,1);
                    }
                    c.draw();
                    m.pop();
                    continue;
                }
                mask(c,r*(float)Math.cos(WheelMotion.angle(i)),r*(float)Math.sin(WheelMotion.angle(i)),
                        (44+6*w)*reveal,128*i,512,128,mix(0xf7f5fb,0x211038,t),alpha);
            }
            if (motion.label>=0 && motion.opacity.value>.03f)
                caption.draw(c,layout,motion,pixelsPerUnit);
        } finally {
            RenderSystem.setShaderColor(1,1,1,1);
            RenderSystem.disableBlend();
            m.pop();
        }
    }

    private static int mix(int a,int b,float f) {
        int color=0;
        for (int i=0;i<24;i+=8)
            color|=Math.round(((a>>i)&255)*(1-f)+((b>>i)&255)*f)<<i;
        return color;
    }
    private static void mask(DrawContext c,float x,float y,float size,int u,int v,int tile,int color,float alpha) {
        var m=c.getMatrices();m.push();
        m.translate(x,y,0);m.scale(size/tile,size/tile,1);
        RenderSystem.enableBlend();
        RenderSystem.setShaderColor(((color>>16)&255)/255f,((color>>8)&255)/255f,(color&255)/255f,alpha);
        c.drawTexture(MASK,-tile/2,-tile/2,u,v,tile,tile,2048,640);
        m.pop();
    }
}
