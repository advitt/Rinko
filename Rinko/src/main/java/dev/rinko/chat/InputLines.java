package dev.rinko.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** Visual wrapping only. Indices always refer to the unmodified message. */
record InputLines(String text,List<Integer> starts) {
    static InputLines wrap(String text,int width,ToIntFunction<String> measure) {
        var starts=new ArrayList<Integer>();
        starts.add(0);
        int start=0,space=-1;
        for (int i=0;i<text.length();) {
            int next=text.offsetByCodePoints(i,1);
            if (i>start && measure.applyAsInt(text.substring(start,next))>width) {
                start=space>start?space:i;
                starts.add(start);
                i=start;
                space=-1;
                continue;
            }
            if (text.charAt(i)==' ') space=next;
            i=next;
        }
        return new InputLines(text,List.copyOf(starts));
    }
    int size() { return starts.size(); }
    int start(int row) { return starts.get(row); }
    int end(int row) { return row+1<size()?start(row+1):text.length(); }
    int row(int cursor) {
        int i=size()-1;
        while (i>0 && start(i)>cursor) i--;
        return i;
    }
    int hit(int row,int x,ToIntFunction<String> measure) {
        int start=start(row),end=end(row),left=0;
        for (int i=start;i<end;) {
            int next=text.offsetByCodePoints(i,1);
            int right=measure.applyAsInt(text.substring(start,next));
            if (x<(left+right)*.5 || next==end && row+1<size()) return i;
            left=right;
            i=next;
        }
        return end;
    }
}
