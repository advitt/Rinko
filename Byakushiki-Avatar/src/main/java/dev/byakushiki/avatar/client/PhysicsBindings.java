package dev.byakushiki.avatar.client;

import org.luaj.vm2.ast.*;
import java.util.*;
import static org.luaj.vm2.Lua.OP_UNM;

/** Read declarations from the Lua syntax tree once. Library code is never invoked. */
final class PhysicsBindings {
    record Limits(float minX,float maxX,float minY,float maxY,float minZ,float maxZ) {}
    static final Limits HAIR = new Limits(-28,14,-10,10,-22,22);
    final Map<String,Limits> hair = new HashMap<>();
    final Set<String> ears = new HashSet<>();
    final Set<String> accessories = new HashSet<>();
    final Map<String,Float> skirts = new HashMap<>();
    final Map<String,Tail> tails = new HashMap<>();

    static final class Tail {
        float pitch=5,yaw=5,pitchPeriod=60,yawPeriod=80,offset=1.5f,decay=8,turn=.1f,velocity=2;
        void set(String key,float value) {
            switch (key) {
                case "idleXIntensity" -> yaw=Math.clamp(value,0,20);
                case "idleYIntensity" -> pitch=Math.clamp(value,0,20);
                case "idleXPeriod" -> yawPeriod=Math.clamp(value,5,600);
                case "idleYPeriod" -> pitchPeriod=Math.clamp(value,5,600);
                case "segmentOffset" -> offset=Math.clamp(value,-20,20);
                case "segmentDecay" -> decay=Math.clamp(value,1,100);
                case "rotIntensity" -> turn=Math.clamp(value,0,2);
                case "velIntensity" -> velocity=Math.clamp(value,0,8);
            }
        }
    }

    private static float number(Object e,float fallback) {
        boolean minus=e instanceof Exp.UnopExp u && u.op==OP_UNM;
        if (minus) e=((Exp.UnopExp)e).rhs;
        if (e instanceof Exp.Constant c && c.value.isnumber()) {
            float n=c.value.tofloat();
            if (Float.isFinite(n)) return minus ? -n : n;
        }
        return fallback;
    }

    private static Limits limits(Object e,boolean reversed) {
        if (!(e instanceof TableConstructor t) || t.fields==null || t.fields.size()!=6) return HAIR;
        float[] v=new float[6];
        for (int i=0;i<6;i++) {
            float n=number(((TableField)t.fields.get(reversed ? i^1 : i)).rhs,Float.NaN);
            if (!Float.isFinite(n)) return HAIR;
            v[i]=Math.clamp(n,-90,90);
            if (i%2==1 && v[i]<v[i-1]) return HAIR;
        }
        return new Limits(v[0],v[1],v[2],v[3],v[4],v[5]);
    }

    private static String path(Object e,Map<String,String> aliases) {
        String suffix="";
        while (e instanceof Exp.FieldExp f) {
            if (suffix.length()+f.name.name.length()>512) return "";
            suffix="."+f.name.name+suffix;
            e=f.lhs;
        }
        if (!(e instanceof Exp.NameExp n)) return "";
        String base=aliases.getOrDefault(n.name.name,n.name.name);
        return base.length()+suffix.length()<=512 ? base+suffix : "";
    }

    private static Object arg(Exp.FuncCall call,int i) {
        var args=call.args.exps;
        return args!=null && args.size()>i ? args.get(i) : null;
    }

    void read(Block block) {
        var aliases=new HashMap<String,String>();
        var controllers=new HashMap<String,Tail>();
        read(block,aliases,controllers,false);
    }

    private void read(Block block,Map<String,String> aliases,Map<String,Tail> controllers,boolean init) {
        for (var s:block.stats) {
            String name="";
            Object expr;
            if (s instanceof Stat.LocalAssign a && a.values!=null && !a.values.isEmpty()) {
                name=((Name)a.names.getFirst()).name;
                expr=a.values.getFirst();
            } else if (s instanceof Stat.Assign a && a.vars.size()==1) {
                expr=a.exps.getFirst();
                if (a.vars.getFirst() instanceof Exp.FieldExp f) {
                    var tail=controllers.get(path(f.lhs,aliases));
                    float value=number(expr,Float.NaN);
                    if (tail!=null && Float.isFinite(value)) tail.set(f.name.name,value);
                    continue;
                }
                if (a.vars.getFirst() instanceof Exp.NameExp n) name=n.name.name;
            } else if (s instanceof Stat.FuncCallStat c) {
                expr=c.funccall;
            } else if (!init && s instanceof Stat.FuncDef f && f.name.name.name.equals("events")
                    && f.name.dots!=null && f.name.dots.equals(List.of("entity_init"))) {
                read(f.body.block,new HashMap<>(aliases),controllers,true);
                continue;
            } else continue;

            if (!(expr instanceof Exp.FuncCall call)) {
                String ref=path(expr,aliases);
                if (!name.isEmpty() && ref.startsWith("models.")) aliases.put(name,ref);
                continue;
            }
            while (call instanceof Exp.MethodCall m && m.lhs instanceof Exp.FuncCall inner) call=inner;
            String api=path(call.lhs,aliases);
            if (call instanceof Exp.MethodCall m && m.name.equals("newPhysBone") && api.startsWith("models.")) {
                hair.put(api.substring(7),HAIR);
                continue;
            }
            String target=path(arg(call,0),aliases);
            if (!target.startsWith("models.")) continue;
            String part=target.substring(7);
            if (api.endsWith(".swingOnHead")) hair.put(part,limits(arg(call,2),false));
            else if (api.endsWith(".SwingPhysics")) hair.put(part,limits(arg(call,2),true));
            else if (api.endsWith(".ear")) {
                ears.add(part);
                String other=path(arg(call,1),aliases);
                if (other.startsWith("models.")) ears.add(other.substring(7));
            } else if (api.endsWith(".Tail.new")) {
                var tail=new Tail();
                tails.put(part,tail);
                controllers.put(name,tail);
            } else if (api.endsWith(".Skirt.new") || api.endsWith("skirtPhysics.new")) {
                skirts.put(part,Math.clamp(number(arg(call,3),1),0,1.5f));
            } else if (api.endsWith(".BouncyPart.new") && part.endsWith(".Quiver")) accessories.add(part);
        }
    }
}
