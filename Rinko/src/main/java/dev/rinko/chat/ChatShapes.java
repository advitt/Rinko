package dev.rinko.chat;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;

/** Alpha masks in framebuffer pixels. Stretch only the straight middle of long messages. */
final class ChatShapes {
    enum Shape { ROUND, LEFT, RIGHT, TAIL_LEFT, TAIL_RIGHT, SEND, HISTORY }
    private record Mask(Shape shape,int width,int height,int radius,int scale) {}
    private static final LinkedHashMap<Mask,Identifier> textures=new LinkedHashMap<>(64,.75f,true);
    private ChatShapes() {}

    static void reset() {
        var manager=MinecraftClient.getInstance().getTextureManager();
        textures.values().forEach(manager::destroyTexture);
        textures.clear();
    }

    static BufferedImage raster(Shape shape,int w,int h,int radius,int scale) {
        int pad=shape==Shape.TAIL_LEFT || shape==Shape.TAIL_RIGHT?4:0;
        var image=new BufferedImage((w+2*pad)*scale,h*scale,BufferedImage.TYPE_INT_ARGB);
        var g=image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,RenderingHints.VALUE_STROKE_PURE);
            g.setColor(Color.WHITE);
            g.scale(scale,scale);
            g.translate(pad,0);
            if (shape==Shape.SEND) {
                var arrow=new Path2D.Float();
                arrow.moveTo(6,9.5); arrow.lineTo(6,2.5);
                arrow.moveTo(2.8,5.7); arrow.lineTo(6,2.5); arrow.lineTo(9.2,5.7);
                g.setStroke(new BasicStroke(1.55f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
                g.draw(arrow);
            } else if (shape==Shape.HISTORY) {
                g.fillRoundRect(1,1,10,8,4,4);
                g.fillPolygon(new int[]{3,3,6},new int[]{8,11,8},3);
                g.setComposite(java.awt.AlphaComposite.Clear);
                g.fillRoundRect(3,3,6,1,1,1);
                g.fillRoundRect(3,5,4,1,1,1);
            } else {
                g.fillRoundRect(0,0,w,h,2*radius,2*radius);
                if (shape==Shape.LEFT || shape==Shape.RIGHT)
                    g.fillRoundRect(shape==Shape.LEFT?0:w-8,h-9,8,9,6,6);
                if (pad!=0) {
                    if (shape==Shape.TAIL_RIGHT) { g.translate(w,0); g.scale(-1,1); }
                    var tail=new Path2D.Float();
                    tail.moveTo(2,h-11);
                    tail.quadTo(0,h-8,-4,h-6);
                    tail.quadTo(0,h-5,5,h-4);
                    g.fill(tail);
                }
            }
        } finally { g.dispose(); }
        return image;
    }

    private static Identifier upload(Mask mask) {
        var image=raster(mask.shape,mask.width,mask.height,mask.radius,mask.scale);
        var pixels=new NativeImage(image.getWidth(),image.getHeight(),false);
        for (int y=0;y<image.getHeight();y++) for (int x=0;x<image.getWidth();x++)
            pixels.setColor(x,y,image.getRGB(x,y)|0xffffff);
        var manager=MinecraftClient.getInstance().getTextureManager();
        if (textures.size()>=64) manager.destroyTexture(textures.pollFirstEntry().getValue());
        return manager.registerDynamicTexture("rinko_chat",new NativeImageBackedTexture(pixels));
    }

    static void draw(DrawContext c,Shape shape,int x,int y,int w,int h,int radius,int color) {
        if (w<=0 || h<=0) return;
        int scale=(int)Math.round(MinecraftClient.getInstance().getWindow().getScaleFactor());
        int strip=Math.min(h,Math.max(22,2*radius+2));
        var key=new Mask(shape,w,strip,radius,scale);
        var id=textures.get(key);
        if (id==null) { id=upload(key); textures.put(key,id); }
        if (shape==Shape.TAIL_LEFT || shape==Shape.TAIL_RIGHT) { x-=4; w+=8; }
        var m=c.getMatrices();
        m.push();
        m.translate(x,y,0);
        m.scale(1f/scale,1f/scale,1);
        c.draw();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor((color>>16&255)/255f,(color>>8&255)/255f,(color&255)/255f,(color>>>24)/255f);
        try {
            int width=w*scale, height=strip*scale;
            if (strip==h) c.drawTexture(id,0,0,0,0,width,height,width,height);
            else {
                int cap=(strip/2-1)*scale;
                c.drawTexture(id,0,0,0,0,width,cap,width,height);
                c.drawTexture(id,0,h*scale-cap,0,height-cap,width,cap,width,height);
                m.translate(0,cap,0);
                m.scale(1,(h*scale-2f*cap)/(height-2*cap),1);
                c.drawTexture(id,0,0,0,cap,width,height-2*cap,width,height);
            }
        } finally {
            RenderSystem.setShaderColor(1,1,1,1);
            m.pop();
        }
    }
}
