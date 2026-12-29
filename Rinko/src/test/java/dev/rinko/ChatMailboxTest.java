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

    @Test public void scopedActionsCloseBeforeChatAndCannotResumeOnLateHeartbeat() {
        var close=com.google.gson.JsonParser.parseString("{\"closeSession\":true}").getAsJsonObject();
        var request=new com.google.gson.JsonObject();
        box.open(route,session,0);
        assertTrue(box.matchesSession(session.toString()));
        assertTrue(box.toolRequest(close,true,"Alex",1).toString().contains("operations"));
        assertTrue(box.toolRequest(request,true,"Alex",1).toString().contains("stale-session"));
        assertTrue(box.heartbeat(session,null,2));
        box.close();
        assertTrue(box.toolRequest(close,true,"Alex",3).toString().contains("operations"));
        box.open(route,UUID.randomUUID(),4);
        assertFalse(box.matchesSession(session.toString()));
        assertFalse(box.heartbeat(session,null,5));
        assertFalse(box.heartbeat(null,null,5));
        box.tick(ChatMailbox.LEASE+4);
        assertTrue(box.toolRequest(request,true,"Alex",ChatMailbox.LEASE+5).toString().contains("stale-session"));
    }

    @Test public void speechMetadataDistinguishesContinuationFromANewNeutralLine() {
        var gson=new com.google.gson.Gson();
        var json=new com.google.gson.JsonObject();
        json.addProperty("sessionId",session.toString());
        json.addProperty("conversationId",id.toString());
        json.addProperty("player","Alex");
        json.addProperty("character","Rin");
        json.addProperty("messageId",bot.toString());
        json.addProperty("text","я".repeat(20000));
        json.add("speech",gson.toJsonTree(new RintawaBridge.Speech(bot,0,2,20001)));
        var first=gson.fromJson(json,RintawaBridge.Chat.class);
        assertTrue(first.valid() && first.startsSpeech());
        assertEquals(20001,first.speechLength());
        json.addProperty("messageId",UUID.randomUUID().toString());
        json.addProperty("text","я");
        assertFalse(gson.fromJson(json,RintawaBridge.Chat.class).valid());
        json.add("speech",gson.toJsonTree(new RintawaBridge.Speech(bot,1,2,20001)));
        var rest=gson.fromJson(json,RintawaBridge.Chat.class);
        assertTrue(rest.valid());
        assertFalse(rest.startsSpeech());
        json.remove("speech");
        var neutral=gson.fromJson(json,RintawaBridge.Chat.class);
        assertTrue(neutral.valid() && neutral.startsSpeech());
        assertEquals(1,neutral.speechLength());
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
