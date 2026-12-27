package dev.rinko;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChatMailboxTest {
    private final UUID id=UUID.randomUUID(), world=UUID.randomUUID(), bot=UUID.randomUUID(), session=UUID.randomUUID();
    private final ChatMailbox.Route route=new ChatMailbox.Route(world,id,bot,"Rin");
    private final ChatMailbox box=new ChatMailbox();

    @Test public void oldTextAndStopCannotCrossSessionsIncludingTextOnly() {
        box.open(route,session,0);
        var other=UUID.randomUUID();
        assertFalse(box.owns(session,other));
        var replacement=UUID.randomUUID();
        box.open(new ChatMailbox.Route(world,id,bot,null),replacement,1);
        assertFalse(box.owns(session,id));
        assertFalse(box.owns(null,id));
        assertFalse(box.heartbeat(session,null,10));
        assertTrue(box.owns(replacement,id));
        box.close();
        assertFalse(box.owns(replacement,id));
    }

    @Test public void acknowledgementsAreOrderedAndIdempotent() {
        box.open(route,session,0);
        var first=box.offer("1",0);
        var second=box.offer("2",0);
        for(int n=3;n<=16;n++) assertNotNull(box.offer(""+n,0));
        assertNull(box.offer("17",0));
        assertFalse(box.heartbeat(UUID.randomUUID(),first.id(),1));
        assertTrue(box.heartbeat(session,second.id(),1));
        assertEquals(first,box.messages().getFirst());
        box.heartbeat(session,first.id(),2);
        box.heartbeat(session,first.id(),2);
        assertEquals(15,box.size());
        assertEquals(second,box.messages().getFirst());
        assertNotNull(box.offer("17",2));
    }

    @Test public void unconfirmedTextCannotMoveToAnotherWorldOrExecutor() {
        box.open(route,session,0);
        box.offer("local",0);
        assertNull(box.offer("expired",ChatMailbox.LEASE));
        assertFalse(box.canOpen(new ChatMailbox.Route(UUID.randomUUID(),id,bot,"Rin")));
        assertFalse(box.canOpen(new ChatMailbox.Route(world,id,bot,null)));
        box.close();
        assertFalse(box.canOpen(new ChatMailbox.Route(world,id,UUID.randomUUID(),"Rin")));
        box.open(route,UUID.randomUUID(),100);
        assertEquals("local",box.messages().getFirst().text());
    }

    @Test public void historySurvivesSameWorldAndExpiresIndependently() {
        var log=new Conversation();
        log.resume(world,id,System.nanoTime()-ChatMailbox.LEASE,0);
        assertFalse(log.connected());
        log.heartbeat(System.nanoTime(),16);
        assertTrue(log.connected());
        assertTrue(log.full());
        log.add(UUID.randomUUID(),null,false,"Rin","text",bot);
        log.stop(id);
        log.resume(world,id,System.nanoTime(),0);
        assertEquals(1,log.history().size());
        assertFalse(log.full());
        log.resume(UUID.randomUUID(),id,System.nanoTime(),0);
        assertTrue(log.history().isEmpty());
    }
}
