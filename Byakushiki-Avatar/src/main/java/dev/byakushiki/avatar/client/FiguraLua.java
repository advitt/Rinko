package dev.byakushiki.avatar.client;

import org.luaj.vm2.ast.*;
import org.luaj.vm2.parser.*;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.luaj.vm2.Lua.*;
import static dev.byakushiki.avatar.client.Rig.Point;

/** Interpret a bounded subset of the syntax tree. No VM, imports, loops or user calls. */
final class FiguraLua {
    private final List<Block> scripts = new ArrayList<>();
    final PhysicsBindings physics=new PhysicsBindings();
    final String model;
    private FiguraLua(String model) { this.model = model; }

    static FiguraLua read(Map<String,byte[]> files, String dir, String model) {
        var lua = new FiguraLua(model);
        int remaining = 262144;
        for (var entry : files.entrySet()) {
            String path = entry.getKey();
            if (!path.startsWith(dir) || !path.substring(dir.length()).matches("(?i)(script|scripts/[^/]+)\\.lua")) continue;
            if ((remaining -= entry.getValue().length) < 0 || lua.scripts.size() >= 32) break;
            try {
                String source = new String(entry.getValue(),StandardCharsets.UTF_8).replace("\uFEFF","");
                var block=new LuaParser(new StringReader(source)).Chunk().block;
                lua.scripts.add(block);
                lua.physics.read(block);
            } catch (ParseException | TokenMgrError | RuntimeException | StackOverflowError ignored) {
                // Invalid optional scripts should not prevent loading geometry.
            }
        }
        return lua;
    }

    static final class Part {
        boolean visible = true, detached;
        String attachment;
        Point scale, pos, rot, offset;
    }
    static final class Animation {
        float speed = 1, elapsed, blendIn=.16f, blendOut=.16f;
        Boolean playing;
    }
    record Item(String id,String action,boolean offhand) {}
    record Equipment(Item main,Item off,boolean using,boolean activeOff,boolean leftHanded) {
        static final Item EMPTY=new Item("minecraft:air","NONE",false);
        static final Equipment NONE=new Equipment(EMPTY,new Item("minecraft:air","NONE",true),false,false,false);
        static Equipment empty(boolean leftHanded) {
            return leftHanded ? new Equipment(NONE.main,NONE.off,false,false,true) : NONE;
        }
    }

    static final class Frame {
        Equipment equipment=Equipment.NONE;
        final Set<String> hiddenVanilla = new HashSet<>();
        final Map<String,Part> parts = new HashMap<>();
        final Map<String,Animation> animations = new HashMap<>();
        final String model;
        final Map<String,Point> rotations;
        final String pose;
        float time;
        AvatarState.Playback playback,outgoing;
        InteractionPose interaction=InteractionPose.NONE;
        net.minecraft.util.Arm heldArm;
        Map<Rig.Bone,org.joml.Vector3f> palms;
        HandAnchors hands;
        final Map<Rig.Bone,AvatarRenderer.Pose> poses=new IdentityHashMap<>();
        final Map<String,AvatarMixer.Layer> layers=new HashMap<>();
        boolean leftBusy,rightBusy;
        float nod,tilt,earDrop;
        IdleMotion.Pose idle=IdleMotion.Pose.REST;
        StrideMotion stride;
        private int budget = 8192;

        Frame(String model,String pose, Map<String,Point> rotations) {
            this.model = model;
            this.pose = pose;
            this.rotations = rotations;
        }

        private void block(Block block, Map<String,Object> vars, int depth) {
            if (block == null || depth > 16) return;
            for (var s : block.stats) {
                if (--budget < 0 || s instanceof Stat.Return) break;
                if (s instanceof Stat.LocalAssign a && a.values != null) {
                    for (int i=0; i<Math.min(a.names.size(),a.values.size()); i++)
                        vars.put(((Name)a.names.get(i)).name,eval(a.values.get(i),vars,0));
                } else if (s instanceof Stat.Assign a && a.vars.size()==1 && a.vars.getFirst() instanceof Exp.NameExp name) {
                    vars.put(name.name.name,eval(a.exps.getFirst(),vars,0));
                } else if (s instanceof Stat.FuncDef f && f.name.name.name.equals("events") && f.name.dots != null
                        && f.name.dots.size()==1 && Set.of("render","tick").contains(f.name.dots.getFirst().toString().toLowerCase(Locale.ROOT))) {
                    var scope = new HashMap<>(vars);
                    scope.put("context","RENDER");
                    block(f.body.block,scope,depth+1);
                } else if (s instanceof Stat.IfThenElse branch) {
                    Object test = eval(branch.ifexp,vars,0);
                    if (test instanceof Boolean ok && (ok || branch.elseifexps == null))
                        block(ok ? branch.ifblock : branch.elseblock,new HashMap<>(vars),depth+1);
                } else if (s instanceof Stat.FuncCallStat call && call.funccall instanceof Exp.MethodCall method) {
                    apply(method,vars);
                }
            }
        }

        private void apply(Exp.MethodCall call, Map<String,Object> vars) {
            if (call.lhs instanceof Exp.MethodCall) {
                var chain=new ArrayDeque<Exp.MethodCall>();
                Exp current=call;
                while (current instanceof Exp.MethodCall m && chain.size()<16) {
                    chain.push(m);
                    current=m.lhs;
                }
                if (eval(current,vars,0) instanceof Ref ref)
                    while (!chain.isEmpty()) applyTo(chain.pop(),vars,ref);
                return;
            }
            if (eval(call.lhs,vars,0) instanceof Ref ref) applyTo(call,vars,ref);
        }

        private void applyTo(Exp.MethodCall call, Map<String,Object> vars,Ref ref) {
            String name = ref.path;
            var args = call.args.exps;
            Object arg = args == null || args.isEmpty() ? null : eval(args.getFirst(),vars,0);
            if (name.startsWith("vanilla_model.") && call.name.equals("setVisible") && arg instanceof Boolean visible) {
                if (visible) hiddenVanilla.remove(name.substring(14)); else hiddenVanilla.add(name.substring(14));
            } else if (name.startsWith("animations.")) {
                var clip = animations.computeIfAbsent(name.substring(11),k -> new Animation());
                switch (call.name) {
                    case "setSpeed" -> { if (arg instanceof Float f && f>=0 && f<=16) clip.speed=f; }
                    case "setBlendTime" -> {
                        if (arg instanceof Float f) {
                            clip.blendIn=clip.blendOut=Math.clamp(f/20,0,2);
                            if (args.size()>1 && eval(args.get(1),vars,0) instanceof Float out)
                                clip.blendOut=Math.clamp(out/20,0,2);
                        }
                    }
                    case "play" -> clip.playing=true;
                    case "stop" -> clip.playing=false;
                    case "setPlaying" -> { if (arg instanceof Boolean b) clip.playing=b; }
                }
            } else if (name.startsWith("models.")) {
                var part = parts.computeIfAbsent(name.substring(7),k -> new Part());
                if (call.name.equals("setVisible") && arg instanceof Boolean b) part.visible=b;
                if (call.name.equals("setParentType") && arg instanceof String type) {
                    var key=HandAnchors.key(type);
                    if (key.equals("none")) part.detached=true;
                    if (key.equals("leftitempivot") || key.equals("rightitempivot")) part.attachment=key;
                }
                Point v = arg instanceof Point p ? p : arg instanceof Float f ? new Point(f,f,f) : null;
                if (args != null && args.size()==3) {
                    Object y=eval(args.get(1),vars,0), z=eval(args.get(2),vars,0);
                    if (!(arg instanceof Float x) || !(y instanceof Float b) || !(z instanceof Float c)) return;
                    v=new Point(x,b,c);
                }
                if (v==null || !(Math.max(Math.abs(v.x()),Math.max(Math.abs(v.y()),Math.abs(v.z())))<=720)) return;
                switch (call.name) {
                    case "setPos" -> part.pos=v;
                    case "setRot" -> part.rot=v;
                    case "setOffsetRot" -> part.offset=v;
                    case "setScale" -> { if (Math.max(Math.abs(v.x()),Math.max(Math.abs(v.y()),Math.abs(v.z())))<=8) part.scale=v; }
                }
            }
        }

        private record Ref(String path) {}
        private Object eval(Object e, Map<String,Object> vars, int depth) {
            if (--budget < 0 || depth>32) return null;
            if (e instanceof Exp.Constant c) {
                if (c.value.isboolean()) return c.value.toboolean();
                if (c.value.isnil()) return 0f;
                if (c.value.isnumber()) return c.value.tofloat();
                return c.value.tojstring();
            }
            if (e instanceof Exp.NameExp n) {
                String key=n.name.name;
                return switch (key) {
                    case "models","animations","player","vanilla_model","math","world","vec" -> new Ref(key);
                    default -> vars.get(key);
                };
            }
            if (e instanceof Exp.ParensExp p) return eval(p.exp,vars,depth+1);
            if (e instanceof Exp.FieldExp f) {
                Object base=eval(f.lhs,vars,depth+1);
                if (base instanceof Ref r && r.path.length()<512) return new Ref(r.path+"."+f.name.name);
                if (base instanceof Item item && f.name.name.equals("id")) return item.id;
                if (base instanceof Point p) return switch (f.name.name) {
                    case "x" -> p.x(); case "y" -> p.y(); case "z" -> p.z(); default -> null;
                };
            }
            if (e instanceof Exp.FuncCall c) {
                Object target=eval(c.lhs,vars,depth+1);
                if (target instanceof Item item && c instanceof Exp.MethodCall m) return switch (m.name) {
                    case "getUseAction" -> item.action;
                    case "getID" -> item.id;
                    case "isEmpty" -> item.id.equals("minecraft:air");
                    default -> null;
                };
                if (!(target instanceof Ref r)) return null;
                if (c instanceof Exp.MethodCall m) {
                    if (r.path.equals("player")) {
                        switch (m.name) {
                            case "getPose": return pose;
                            case "isUsingItem": return equipment.using;
                            case "isLeftHanded": return equipment.leftHanded;
                            case "getActiveItem": return !equipment.using ? Equipment.EMPTY :
                                    equipment.activeOff ? equipment.off : equipment.main;
                            case "getHeldItem": {
                                if (c.args.exps==null || c.args.exps.isEmpty()) return equipment.main;
                                Object off=eval(c.args.exps.getFirst(),vars,depth+1);
                                if (off instanceof Boolean flag) return flag ? equipment.off : equipment.main;
                                return null;
                            }
                        }
                    }
                    if (r.path.equals("world") && m.name.equals("getTime")) return time*20;
                    if (r.path.equals("player") && m.name.equals("isSneaking")) return pose.equals("CROUCHING");
                    if (r.path.equals("player") && m.name.equals("isSwimming")) return pose.equals("SWIMMING");
                    if (m.name.equals("getOriginRot")) return rotations.get(r.path);
                } else if (r.path.equals("vec") && c.args.exps!=null && c.args.exps.size()==3) {
                    var args=c.args.exps;
                    if (eval(args.get(0),vars,depth+1) instanceof Float x &&
                            eval(args.get(1),vars,depth+1) instanceof Float y &&
                            eval(args.get(2),vars,depth+1) instanceof Float z) return new Point(x,y,z);
                } else if (c.args.exps!=null && c.args.exps.size()==1 && eval(c.args.exps.getFirst(),vars,depth+1) instanceof Float f) {
                    return switch (r.path) {
                        case "math.abs" -> Math.abs(f); case "math.sin" -> (float)Math.sin(f);
                        case "math.cos" -> (float)Math.cos(f); default -> null;
                    };
                }
            }
            if (e instanceof Exp.UnopExp u) {
                Object v=eval(u.rhs,vars,depth+1);
                if (u.op==OP_NOT && v instanceof Boolean b) return !b;
                if (u.op==OP_UNM) return multiply(v,-1);
            }
            if (e instanceof Exp.BinopExp b) {
                Object x=eval(b.lhs,vars,depth+1), y=eval(b.rhs,vars,depth+1);
                if (x==null || y==null) return null;
                if (x instanceof Point a && y instanceof Point p) {
                    if (b.op==OP_ADD) return new Point(a.x()+p.x(),a.y()+p.y(),a.z()+p.z());
                    if (b.op==OP_SUB) return new Point(a.x()-p.x(),a.y()-p.y(),a.z()-p.z());
                }
                if (b.op==OP_EQ) return x.equals(y);
                if (b.op==OP_NEQ) return !x.equals(y);
                if (x instanceof Boolean a && y instanceof Boolean f) {
                    if (b.op==OP_AND) return a && f;
                    if (b.op==OP_OR) return a || f;
                }
                if (b.op==OP_MUL && y instanceof Float f) return multiply(x,f);
                if (x instanceof Float a && y instanceof Float f) return switch (b.op) {
                    case OP_ADD -> a+f; case OP_SUB -> a-f; case OP_DIV -> a/f;
                    case OP_LT -> a<f; case OP_LE -> a<=f; case OP_GT -> a>f; case OP_GE -> a>=f; default -> null;
                };
            }
            return null;
        }
        private Object multiply(Object v,float f) {
            if (v instanceof Float n) return n*f;
            if (v instanceof Point p) return new Point(p.x()*f,p.y()*f,p.z()*f);
            return null;
        }
    }

    Set<String> hiddenVanilla() {
        return frame("STANDING",Map.of()).hiddenVanilla;
    }

    Frame frame(String pose, Map<String,Point> rotations) {
        return frame(pose,rotations,0);
    }

    Frame frame(String pose, Map<String,Point> rotations,float seconds) {
        return frame(pose,rotations,seconds,Equipment.NONE);
    }

    Frame frame(String pose, Map<String,Point> rotations,float seconds,Equipment equipment) {
        var frame = new Frame(model,pose,rotations);
        frame.equipment=equipment;
        frame.time=seconds;
        for (var script : scripts) frame.block(script,new HashMap<>(),0);
        return frame;
    }
}
