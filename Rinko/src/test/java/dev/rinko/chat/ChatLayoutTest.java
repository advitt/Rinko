package dev.rinko.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatLayoutTest {
    @Test public void previewFitsAboveHotbarAndLeavesCrosshairClear() {
        for (int w:new int[]{320,433,500,960,1920}) for (int h:new int[]{240,300,520,1080}) {
            int bottom=h-81;
            assertTrue(ChatLayout.previewWidth(w)+8<w/2);
            int rows=ChatLayout.previewRows(h,bottom);
            assertTrue(rows>=1 && rows<=6 && rows*10+8<=h/4);
            assertTrue(ChatLayout.historyWidth(w)+12<=w);
            assertTrue(ChatLayout.historyHeight(h,bottom)<=bottom-23);
        }
        assertEquals(5,ChatLayout.previewRows(240,159));
        assertTrue(ChatLayout.historyWidth(433)>240);
    }
}
