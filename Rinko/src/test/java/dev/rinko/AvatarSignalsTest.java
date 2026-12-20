package dev.rinko;

import java.util.UUID;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class AvatarSignalsTest {
    private final UUID bot=UUID.randomUUID(), session=UUID.randomUUID(), conversation=UUID.randomUUID();
    private final AvatarSignals.Traits traits=new AvatarSignals.Traits(.36f,.95f,.32f,.16f);
    @After public void cleanup() { AvatarSignals.clear(); }

    @Test public void onlyCurrentActorDrivesTheBoundBot() {
        AvatarSignals.start(session,conversation,bot,"A",traits,0);
        assertTrue(AvatarSignals.matches(session,conversation,bot,"A"));
        assertFalse(AvatarSignals.matches(session,conversation,bot,"B"));
        assertNull(AvatarSignals.traits(UUID.randomUUID(),0));
        AvatarSignals.react(new AvatarSignals.Cue("happy",.7f,3000,"player"),0);
        assertEquals(.7f,AvatarSignals.cue(bot,1).intensity(),0);
        assertNull(AvatarSignals.cue(bot,3_000_000_000L));
        AvatarSignals.react(new AvatarSignals.Cue("fear",1,4000,"player"),0);
        AvatarSignals.start(UUID.randomUUID(),conversation,bot,"B",null,1);
        assertFalse(AvatarSignals.matches(session,conversation,bot,"A"));
        assertNull(AvatarSignals.cue(bot,2));
        assertNull(AvatarSignals.traits(bot,2));
    }

    @Test public void timeoutAndLegacySpeech() {
        AvatarSignals.start(session,conversation,bot,"A",traits,0);
        AvatarSignals.heartbeat(session,10_000_000_000L);
        assertEquals(traits,AvatarSignals.traits(bot,21_000_000_000L));
        AvatarSignals.heartbeat(UUID.randomUUID(),22_000_000_000L);
        assertNull(AvatarSignals.traits(bot,30_000_000_000L));
        AvatarSignals.clear();
        AvatarSignals.say(bot,10);
        assertEquals("talk",AvatarSignals.emotion(bot,9));
        assertEquals("",AvatarSignals.emotion(bot,10));
    }
}
