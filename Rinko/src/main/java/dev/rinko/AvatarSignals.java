package dev.rinko;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived visual cues from delivered dialogue. No message content is retained. */
public final class AvatarSignals {
    private static final ConcurrentHashMap<UUID,Long> speaking=new ConcurrentHashMap<>();
    private AvatarSignals() {}
    public static String dialogue(String name,String message) { return "rin-to "+name+" "+message; }

    static void say(UUID bot,long tick) { speaking.put(bot,tick+48); }
    static void clear() { speaking.clear(); }

    public static String emotion(UUID bot,long tick) {
        Long until=speaking.get(bot);
        if (until==null) return "";
        if (tick<until) return "talk";
        speaking.remove(bot,until);
        return "";
    }
}
