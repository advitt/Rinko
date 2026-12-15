package dev.rinko.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatShapesTest {
    @Test public void masksHaveSmoothEdgesAtEachGuiScale() {
        for (int scale=1;scale<=6;scale++) for (var shape:ChatShapes.Shape.values()) {
            boolean icon=shape==ChatShapes.Shape.HISTORY || shape==ChatShapes.Shape.SEND;
            var image=ChatShapes.raster(shape,icon?12:92,icon?12:18,icon?0:8,scale);
            assertEquals((icon?12:18)*scale,image.getHeight());
            assertEquals(0,image.getRGB(0,0)>>>24);
            boolean smooth=false;
            for (int y=0;y<image.getHeight();y++) for (int x=0;x<image.getWidth();x++) {
                int alpha=image.getRGB(x,y)>>>24;
                if (alpha>0 && alpha<255) smooth=true;
            }
            assertTrue(shape.toString(),smooth);
            if (!icon) for (int y=0;y<image.getHeight();y++)
                assertEquals(255,image.getRGB(image.getWidth()/2,y)>>>24);
        }
    }
}
