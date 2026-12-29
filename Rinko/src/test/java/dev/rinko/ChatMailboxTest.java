package dev.rinko;

import java.util.List;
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

    @Test public void archivedPagesAreAtomicSilentAndSeparateFromTheLiveMailbox() {
        var log=new Conversation();
        long now=System.nanoTime();
        box.open(route,session,now);
        log.resume(world,id,now,0);
        var accepted=box.offer("accepted",now);
        var waiting=box.offer("waiting",now);
        log.add(accepted.id(),null,true,"Alex",accepted.text(),null);
        log.add(waiting.id(),null,true,"Alex",waiting.text(),null);
        var cursor=UUID.randomUUID();
        var user=new Conversation.Archived(UUID.randomUUID(),true,"Alex","accepted");
        var reply=new Conversation.Archived(UUID.randomUUID(),false,"Rin","reply");
        var first=new Conversation.Archive(null,cursor,0,false,List.of(user),accepted.id());
        var last=new Conversation.Archive(null,cursor,1,true,List.of(reply),accepted.id());
        assertFalse(log.restore(last,box.messages()));
        assertTrue(log.restore(first,box.messages()));
        assertEquals(accepted.id(),log.history().getFirst().id());
        assertTrue(log.restore(last,box.messages()));
        assertEquals(List.of(user.id(),reply.id(),waiting.id()),log.history().stream().map(Conversation.Line::id).toList());
        assertEquals(0,log.history().get(1).received());
        assertNull(log.history().get(1).bot());
        assertEquals(2,box.size());
        assertNull(log.historyRequest());
        var old=new Conversation.Archived(UUID.randomUUID(),false,"Rin","old");
        var page=new Conversation.Archive(cursor,null,0,true,List.of(old,user),null);
        assertFalse(log.restore(page,box.messages()));
        log.loadEarlier();
        assertEquals(cursor,log.historyRequest());
        assertTrue(log.restore(page,box.messages()));
        assertEquals(List.of("old","accepted","reply","waiting"),log.history().stream().map(Conversation.Line::text).toList());
        assertFalse(log.restore(page,box.messages()));
        log.loadEarlier();
        assertNull(log.historyRequest());
        log.resume(world,id,now,0);
        assertTrue(log.restore(first,box.messages()));
        log.resume(UUID.randomUUID(),id,now,0);
        assertFalse(log.restore(last,List.of()));
        assertTrue(log.history().isEmpty());
    }

    @Test public void historyPacketsCannotStartSpeechOrImpersonateLiveChat() {
        var gson=new com.google.gson.Gson();
        var json=new com.google.gson.JsonObject();
        json.addProperty("sessionId",session.toString());
        json.addProperty("conversationId",id.toString());
        json.addProperty("player","Alex");
        json.addProperty("role","history");
        var line=new Conversation.Archived(UUID.randomUUID(),false,"Rin","text");
        json.add("archive",gson.toJsonTree(new Conversation.Archive(null,null,0,true,List.of(line),null)));
        var chat=gson.fromJson(json,RintawaBridge.Chat.class);
        assertTrue(chat.valid());
        assertFalse(chat.startsSpeech());
        json.add("speech",gson.toJsonTree(new RintawaBridge.Speech(bot,0,1,4)));
        assertFalse(gson.fromJson(json,RintawaBridge.Chat.class).valid());
        json.remove("speech");
        json.addProperty("role","assistant");
        assertFalse(gson.fromJson(json,RintawaBridge.Chat.class).valid());
        assertFalse(new Conversation.Archived(id,false,"Rin","a".repeat(32769)).valid());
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
