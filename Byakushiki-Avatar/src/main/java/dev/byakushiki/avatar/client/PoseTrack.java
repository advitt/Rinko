package dev.byakushiki.avatar.client;

import com.google.gson.*;
import java.util.*;
import static dev.byakushiki.avatar.client.Rig.Point;

/** Numeric curves only. Never evaluate expressions or animation events. */
record PoseTrack(String channel, float duration, Clip clip, List<Key> keys, String name,String loop) {
    enum Clip {
        IDLE, WALK, RUN, BLINK, CROUCH, SIT, SWIM, JUMP, SLEEP, CUSTOM;

        static Clip parse(String id) {
            String name = id.toLowerCase(Locale.ROOT).replaceFirst("[._-]?[0-9]+$", "");
            return switch (name.substring(name.lastIndexOf('.') + 1)) {
                case "crouch", "sneak" -> CROUCH;
                case "sit", "ride" -> SIT;
                case "swim" -> SWIM;
                case "jump" -> JUMP;
                case "sleep" -> SLEEP;
                case "idle", "i", "stand" -> IDLE;
                case "walk", "walking" -> WALK;
                case "run", "sprint", "running" -> RUN;
                case "blink" -> BLINK;
                default -> null;
            };
        }
    }

    record Key(float time,Point value,String interpolation,Point inTime,Point inValue,Point outTime,Point outValue) {
        private static Point handle(JsonObject f,String name) {
            if (!f.has(name)) return new Point(0,0,0);
            var v=f.getAsJsonArray(name);
            return new Point(number(v.get(0)),number(v.get(1)),number(v.get(2)));
        }
        Key(float time,Point value,JsonObject f) {
            this(time,value,f.has("interpolation") ? f.get("interpolation").getAsString() : "linear",
                    handle(f,"bezier_left_time"),handle(f,"bezier_left_value"),
                    handle(f,"bezier_right_time"),handle(f,"bezier_right_value"));
        }
    }

    static void read(JsonObject model, Map<String,Rig.Bone> bones) {
        if (!model.has("animations")) return;
        int budget = 8192;
        for (var entry : model.getAsJsonArray("animations")) {
            var animation = entry.getAsJsonObject();
            String name = animation.get("name").getAsString();
            Clip parsed = Clip.parse(name);
            Clip clip = parsed == null ? Clip.CUSTOM : parsed;
            if (!animation.has("animators") || !animation.has("length")) continue;
            float duration = animation.get("length").getAsFloat();
            if (!(duration>=0 && duration<=120)) continue;
            for (var animator : animation.getAsJsonObject("animators").entrySet()) {
                var bone = bones.get(animator.getKey());
                var data = animator.getValue().getAsJsonObject();
                if (bone == null || !data.has("keyframes")) continue;
                Map<String,List<Key>> curves = new TreeMap<>();
                for (var frame : data.getAsJsonArray("keyframes")) {
                    if (--budget<0) return;
                    var f = frame.getAsJsonObject();
                    String channel = f.get("channel").getAsString();
                    if (!Set.of("position","rotation","scale").contains(channel)) continue;
                    try {
                        var v = f.getAsJsonArray("data_points").get(0).getAsJsonObject();
                        float t = f.get("time").getAsFloat();
                        if (!(t>=0 && t<=duration)) continue;
                        var point = new Point(number(v,"x"), number(v,"y"), number(v,"z"));
                        curves.computeIfAbsent(channel,k -> new ArrayList<>()).add(new Key(t,point,f));
                    } catch (NumberFormatException ignored) {
                        // Expression-based poses need the original engine.
                    }
                }
                curves.forEach((channel,keys) -> {
                    keys.sort(Comparator.comparingDouble(Key::time));
                    bone.tracks().add(new PoseTrack(channel,duration,clip,keys,name,
                            animation.has("loop") ? animation.get("loop").getAsString() : "loop"));
                });
            }
        }
    }

    private static float number(JsonObject o,String key) {
        return number(o.get(key));
    }

    private static float number(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) throw new NumberFormatException();
        float v = e.getAsFloat();
        if (!Float.isFinite(v) || Math.abs(v)>720) throw new NumberFormatException();
        return v;
    }

    private static float spline(float p,float a,float b,float q,float t) {
        return a + 0.5f*t*((b-p)+t*((2*p-5*a+4*b-q)+t*(3*(a-b)+q-p)));
    }

    private static float cubic(float a,float b,float c,float d,float t) {
        float s=1-t;
        return s*s*s*a+3*s*s*t*b+3*s*t*t*c+t*t*t*d;
    }

    private static float axis(Point v,int i) {
        return i==0 ? v.x() : i==1 ? v.y() : v.z();
    }

    // Blockbench stores independent time handles for each axis.
    private static float bezier(Key a,Key b,float time,int i) {
        float x1=Math.clamp(a.time+axis(a.outTime,i),a.time,b.time);
        float x2=Math.clamp(b.time+axis(b.inTime,i),a.time,b.time);
        float lo=0, hi=1;
        for (int j=0;j<14;j++) {
            float t=(lo+hi)*.5f;
            if (cubic(a.time,x1,x2,b.time,t)<time) lo=t; else hi=t;
        }
        float y1=axis(a.value,i), y2=axis(b.value,i);
        return cubic(y1,y1+axis(a.outValue,i),y2+axis(b.inValue,i),y2,(lo+hi)*.5f);
    }

    // A looping blink can include several seconds at rest after the lids reopen.
    // Use the first excursion from the resting key, not half the loop duration.
    float closedTime() {
        var rest=keys.getFirst().value;
        float start=0;
        boolean moving=false;
        for(var key:keys) {
            if(!key.value.equals(rest)) moving=true;
            else if(moving) return (start+key.time)*.5f;
            else start=key.time;
        }
        return duration*.5f;
    }

    Point sample(float seconds) {
        return sample(seconds,false);
    }

    Point sample(float seconds,boolean manual) {
        if (duration == 0) return keys.getFirst().value;
        float t = manual ? switch (loop) {
            case "once" -> seconds;
            case "hold" -> Math.min(seconds,duration);
            default -> seconds%duration;
        } : clip == Clip.BLINK ? seconds : seconds % duration;
        if (t>duration) return null;
        Key left = keys.getFirst();
        if (t<=left.time) return left.value;
        for (int i=1;i<keys.size();i++) {
            var right = keys.get(i);
            if (t<=right.time) {
                if (t==right.time) return right.value;
                if (left.interpolation.equals("step")) return left.value;
                float f = (t-left.time)/(right.time-left.time);
                var a = left.value;
                var b = right.value;
                if (left.interpolation.equals("bezier") || right.interpolation.equals("bezier"))
                    return new Point(bezier(left,right,t,0),bezier(left,right,t,1),bezier(left,right,t,2));
                if (left.interpolation.equals("catmullrom") || right.interpolation.equals("catmullrom")) {
                    var p = keys.get(Math.max(0,i-2)).value;
                    var q = keys.get(Math.min(keys.size()-1,i+1)).value;
                    return new Point(spline(p.x(),a.x(),b.x(),q.x(),f),spline(p.y(),a.y(),b.y(),q.y(),f),
                            spline(p.z(),a.z(),b.z(),q.z(),f));
                }
                return new Point(a.x()+(b.x()-a.x())*f,a.y()+(b.y()-a.y())*f,a.z()+(b.z()-a.z())*f);
            }
            left=right;
        }
        return left.value;
    }
}
