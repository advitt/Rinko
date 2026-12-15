package dev.rinko;

import org.junit.Test;
import static org.junit.Assert.*;

public class MomentsTest {
    @Test public void burstPreservesImportanceAndItemIdentity() {
        var m=new Moments();
        m.note("gift","poppy",true,1);
        m.note("gift","poppy",false,101);
        m.note("gift","apple",true,102);
        var events=m.recent(121);
        assertEquals(2,events.size());
        assertEquals("apple",events.getFirst().detail());
        assertEquals(2,events.getLast().occurrences());
        assertTrue(events.getLast().important());
        assertEquals(1,events.getLast().secondsAgo());
    }

    @Test public void noiseCannotDisplaceImportantEvents() {
        var m=new Moments();
        m.note("self_hurt","fall",true,0);
        for(int i=1;i<=30;i++) m.note("ambient",""+i,false,i);
        assertEquals(6,m.recent(30).size());
        assertEquals("self_hurt",m.recent(30).getFirst().event());
        assertEquals("30",m.recent(30).get(1).detail());
        assertEquals(1,m.recent(431).size());
        assertTrue(m.recent(2401).isEmpty());
    }

    @Test public void laterApproachIsSeparate() {
        var m=new Moments();
        m.note("player_nearby","",false,0);
        m.note("player_nearby","",false,101);
        assertEquals(2,m.recent(101).size());
    }
}
