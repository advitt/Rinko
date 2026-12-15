package dev.rinko;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Bounded, server-tick time. Frequent background events cannot evict important ones. */
final class Moments {
    record Entry(String kind,String detail,boolean important,long tick,int count) {}
    record Memory(String event,String detail,boolean important,long secondsAgo,int occurrences) {}
    private final List<Entry> events=new ArrayList<>();

    private void expire(long tick) {
        events.removeIf(e->tick-e.tick()>(e.important()?2400:400));
    }

    void note(String kind,String detail,boolean important,long tick) {
        expire(tick);
        int count=1;
        for (var it=events.iterator();it.hasNext();) {
            var e=it.next();
            if (e.kind().equals(kind) && e.detail().equals(detail) && tick-e.tick()<=100) {
                count+=e.count();
                important|=e.important();
                it.remove();
            }
        }
        events.add(new Entry(kind,detail,important,tick,count));
        if (events.size()>12) events.remove(events.stream().min(Comparator.comparing(Entry::important)
                .thenComparingLong(Entry::tick)).orElseThrow());
    }

    List<Memory> recent(long tick) {
        expire(tick);
        return events.stream().sorted(Comparator.comparing(Entry::important).thenComparingLong(Entry::tick).reversed())
                .limit(6).map(e->new Memory(e.kind(),e.detail(),e.important(),(tick-e.tick())/20,e.count())).toList();
    }
}
