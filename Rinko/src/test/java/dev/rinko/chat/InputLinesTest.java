package dev.rinko.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class InputLinesTest {
    @Test public void wrapsAtSpacesWithoutEditingTheMessage() {
        var lines=InputLines.wrap("Рин,  идём к реке?",8,String::length);
        StringBuilder all=new StringBuilder();
        for (int i=0;i<lines.size();i++) {
            assertEquals(i,lines.row(lines.start(i)));
            assertTrue(lines.end(i)-lines.start(i)<=8);
            all.append(lines.text(),lines.start(i),lines.end(i));
        }
        assertEquals(6,lines.start(1));
        assertEquals(lines.text(),all.toString());
    }

    @Test public void cursorAndLongWordsRespectCodePoints() {
        var lines=InputLines.wrap("ab🌸cdef",3,String::length);
        assertEquals(2,lines.start(1));
        assertEquals(4,lines.hit(1,2,String::length));
        assertEquals(8,lines.hit(2,50,String::length));
        assertEquals(0,InputLines.wrap("",3,String::length).hit(0,50,String::length));
    }
}
