package dev.byakushiki.avatar.client;

import org.junit.Test;
import static org.junit.Assert.*;

public class WheelLayoutTest {
    @Test public void captionHasNoTransparentSeam() {
        for (int h:new int[]{14,26,41,60,120}) {
            var image=WheelCaption.raster(4*h,h);
            assertEquals(0,image.getRGB(0,0)>>>24);
            for (int x=1;x<image.getWidth()-1;x++)
                assertEquals(255,image.getRGB(x,h/2)>>>24);
        }
    }

    @Test public void glyphsUseIntegerPixelScaleInsideCapsule() {
        for (int height:new int[]{480,720,1080,1440,2160}) {
            float scale=WheelLayout.captionScale(height*16/9,height);
            int pixel=WheelCaption.pixelScale(scale,9);
            assertTrue(pixel>=1);
            assertTrue(8*pixel<=Math.round(44*scale)-6);
            assertTrue(8*pixel>=Math.round(44*scale)/3);
        }
    }

    @Test public void pointerAndCaptionStayAlignedAcrossGuiScales() {
        for (int[] size:new int[][]{{1280,720},{1920,1080},{2560,1440},{3840,2160},
                {3440,1440},{1024,768},{853,481},{720,1280}}) {
            for (int gui=1;size[0]/gui>=320 && size[1]/gui>=240;gui++) {
                int w=Math.ceilDiv(size[0],gui), h=Math.ceilDiv(size[1],gui);
                var layout=WheelLayout.fit(w,h);
                assertEquals(Math.min(h*.4f/343f,w/1100f),layout.scale(),.00001f);
                assertEquals(h-343*layout.scale(),layout.centerY(),.001f);
                assertTrue(WheelLayout.captionScale(w,h)<layout.scale());
                var motion=new WheelMotion();
                for (int i=0;i<4;i++) {
                    double a=WheelMotion.angle(i);
                    int x=(int)(layout.centerX()+Math.cos(a)*124*layout.scale());
                    int y=(int)(layout.centerY()+Math.sin(a)*124*layout.scale());
                    assertEquals(i,motion.hit(layout.localX(x),layout.localY(y)));
                }
                assertTrue(layout.centerY()+256*layout.scale()<=h-22);
                for (float x:new float[]{-450,450})
                    assertTrue((Math.abs(layout.captionX(x,210))+210)*layout.scale()<w*.5f);
            }
        }
    }
}
