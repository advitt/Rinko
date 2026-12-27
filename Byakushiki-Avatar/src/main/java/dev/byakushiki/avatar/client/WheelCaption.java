package dev.byakushiki.avatar.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** One antialiased capsule at framebuffer resolution, reused until the label or pixel size changes. */
final class WheelCaption implements AutoCloseable {
    private String text;
    private int width, height, fontScale, textWidth;
    private Identifier texture;

    static BufferedImage raster(int width,int height) {
        var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        var g=image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.BLACK);
            g.fillRoundRect(0,0,width,height,height,height);
        } finally { g.dispose(); }
        return image;
    }

    static int pixelScale(float pixelsPerUnit,int fontHeight) {
        return Math.max(1,Math.round(20*pixelsPerUnit/(fontHeight-1)));
    }

    float prepare(String label,float pixelsPerUnit,float captionScale) {
        float density=pixelsPerUnit*captionScale;
        var renderer=MinecraftClient.getInstance().textRenderer;
        fontScale=Math.max(pixelsPerUnit>=.45f ? 2 : 1,pixelScale(density,renderer.fontHeight));
        int h=Math.max(14*fontScale,Math.round(44*density));
        int max=Math.max(1,Math.round(440*density));
        text=label;
        textWidth=renderer.getWidth(label);
        while (fontScale>1 && textWidth*fontScale+h>max) fontScale--;
        if (textWidth*fontScale+h>max) {
            text=renderer.trimToWidth(label,Math.max(0,max-h-renderer.getWidth("…")))+"…";
            textWidth=renderer.getWidth(text);
        }
        int w=Math.max(h,textWidth*fontScale+h);
        if (texture==null || height!=h || width!=w) {
            var image=raster(w,h);
            close();
            height=h;
            width=w;
            var pixels=new NativeImage(width,height,false);
            for (int y=0;y<height;y++) for (int x=0;x<width;x++) {
                int argb=image.getRGB(x,y);
                int abgr=(argb&0xff00ff00)|((argb&255)<<16)|((argb>>16)&255);
                pixels.setColor(x,y,abgr);
            }
            texture=MinecraftClient.getInstance().getTextureManager().registerDynamicTexture(
                    "byakushiki_caption",new NativeImageBackedTexture(pixels));
        }
        return width/pixelsPerUnit;
    }

    void draw(DrawContext c,WheelLayout layout,WheelMotion motion,float pixelsPerUnit) {
        if (texture==null) return;
        float w=Math.max(width/pixelsPerUnit,motion.width.value);
        float x=layout.captionX(motion.x.value,w/2);
        var m=c.getMatrices();
        m.push();
        m.translate(x-w/2,motion.tipY-height/(2*pixelsPerUnit),0);
        m.scale(w/width,1/pixelsPerUnit,1);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1,1,1,Math.clamp(motion.opacity.value,0f,1f));
        c.drawTexture(texture,0,0,0,0,width,height,width,height);
        m.pop();
        // Keep the glyphs on the framebuffer pixel grid while the capsule springs.
        RenderSystem.setShaderColor(1,1,1,1);
        int alpha=Math.round(255*Math.clamp(motion.opacity.value,0f,1f));
        if (alpha<4) return;
        var renderer=MinecraftClient.getInstance().textRenderer;
        float left=Math.round(x*pixelsPerUnit-textWidth*fontScale*.5f);
        float top=Math.round(motion.tipY*pixelsPerUnit-(renderer.fontHeight-1)*fontScale*.5f);
        m.push();
        m.translate(left/pixelsPerUnit,top/pixelsPerUnit,0);
        m.scale(fontScale/pixelsPerUnit,fontScale/pixelsPerUnit,1);
        c.drawText(renderer,text,0,0,(alpha<<24)|0xd1bcff,false);
        c.draw();
        m.pop();
    }

    @Override public void close() {
        if (texture!=null) MinecraftClient.getInstance().getTextureManager().destroyTexture(texture);
        texture=null;
    }
}
