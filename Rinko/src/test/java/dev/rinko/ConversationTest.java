package dev.rinko;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConversationTest {
    @Test public void onlyHugResultsAreForwardedFromTheExperimentalBranch() {
        var log=new Conversation();
        var bot=UUID.randomUUID();
        log.start(UUID.randomUUID());
        log.contact(bot,"pair","sleep","completed",1);
        assertNull(log.recentGesture(bot,2));
        log.contact(bot,"pair","hug","completed",3);
        assertEquals("hug",log.recentGesture(bot,4).type());
        log.contact(bot,"pair","hug","cancelled",5);
        assertEquals("cancelled",log.recentGesture(bot,6).result());
    }

    @Test public void gesturesOnlyBelongToAnActiveBotAndExpire() {
        var log=new Conversation();
        var bot=UUID.randomUUID();
        var dialog=UUID.randomUUID();
        log.start(dialog);
        log.gesture(bot,"petted",100);
        var event=log.recentGesture(bot,101);
        assertEquals(dialog,event.conversationId());
        assertEquals(event,log.recentGesture(bot,102));
        assertNull(log.recentGesture(UUID.randomUUID(),102));
        assertNull(log.recentGesture(bot,15_000_000_100L));
        log.gesture(bot,"petting_rejected",200);
        assertNotEquals(event.id(),log.recentGesture(bot,201).id());
        log.stop(dialog);
        assertNull(log.recentGesture(bot,202));
        log.start(dialog);
        assertNull(log.recentGesture(bot,203));
        assertTrue(log.history().isEmpty());
    }

    @Test public void sessionBoundaryAndPromptEcho() {
        var log=new Conversation();
        var id=UUID.randomUUID();
        var prompt=UUID.randomUUID();
        log.start(id);
        log.add(prompt,null,true,"","Привет",null);
        var before=log.history();
        log.add(UUID.randomUUID(),prompt,true,"Player","Привет",null);
        assertEquals(1,log.history().size());
        log.add(UUID.randomUUID(),null,true,"Player","Привет",null);
        var bot=UUID.randomUUID();
        log.add(UUID.randomUUID(),null,false,"Рин","Привет!",bot);
        assertEquals(3,log.history().size());
        assertEquals(1,before.size());
        assertEquals(bot,log.history().getLast().bot());
        assertFalse(log.history().getLast().mine());
        log.stop(UUID.randomUUID());
        assertTrue(log.connected());
        log.stop(id);
        assertFalse(log.connected());
        log.start(id);
        assertTrue(log.history().isEmpty());
        log.reset(false);
        assertFalse(log.enabled());
    }
}
