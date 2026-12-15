package dev.byakushiki.avatar.client;

import com.google.gson.*;
import java.util.*;

record Rig(String format, List<byte[]> images, Bone root, FiguraLua lua, dev.byakushiki.avatar.client.model.BedrockAsset bedrock,
           List<String> textureNames) {
    Rig(String format,List<byte[]> images,Bone root,FiguraLua lua,dev.byakushiki.avatar.client.model.BedrockAsset bedrock) {
        this(format,images,root,lua,bedrock,List.of());
    }
    Rig(String format, List<byte[]> images, Bone root) { this(format,images,root,null,null); }
    record Point(float x, float y, float z) {}
    record Face(int side, int texture, float u, float v, float endU, float endV, int turn) {}
    record Vertex(Point position, float u, float v) {}
    record Polygon(int texture, Point normal, List<Vertex> vertices) {}
    record Mesh(String key,Point pivot,Point rotation,List<Polygon> faces) {}
    record Cube(String key,Point pivot, Point rotation, Point from, Point to, List<Face> faces) {}
    record Bone(String name, String key, Point pivot, Point rotation, List<Cube> cubes, List<Mesh> meshes, List<Bone> children, List<PoseTrack> tracks) {
        Bone(JsonObject b, String pivotKey) {
            this(str(b,"name",""), HandAnchors.key(str(b,"name","")),
                    point(b,pivotKey), point(b,"rotation"), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }
        int textures() {
            int mask=0;
            for (var c:cubes) for (var f:c.faces) mask |= 1<<f.texture;
            for (var m:meshes) for (var f:m.faces) mask |= 1<<f.texture;
            for (var child:children) mask |= child.textures();
            return mask;
        }
        int count() { return cubes.size() + meshes.size() + children.stream().mapToInt(Bone::count).sum(); }
    }
    private static final String[] SIDES = {"north","east","south","west","up","down"};
    private record Sheet(float w, float h) {
        Sheet {
            if (!(w > 0 && h > 0)) throw new IllegalArgumentException("Некорректный размер UV");
        }
    }
    private static String str(JsonObject o, String k, String def) {
        return o.has(k) ? o.get(k).getAsString() : def;
    }
    private static float num(JsonObject o, String k, float def) {
        return o.has(k) ? scalar(o.get(k)) : def;
    }
    private static float scalar(JsonElement e) {
        float f = e.getAsFloat();
        if (!Float.isFinite(f) || Math.abs(f) > 65536) throw new IllegalArgumentException("Координата вне диапазона");
        return f;
    }
    private static Point point(JsonObject o, String key) {
        if (!o.has(key)) return new Point(0,0,0);
        var a = o.getAsJsonArray(key);
        return new Point(scalar(a.get(0)), scalar(a.get(1)), scalar(a.get(2)));
    }
    private static JsonArray array(JsonObject o, String key) {
        return o.has(key) ? o.getAsJsonArray(key) : new JsonArray();
    }
    private static boolean visible(JsonObject o) {
        return (!o.has("visibility") || o.get("visibility").getAsBoolean())
                && (!o.has("export") || o.get("export").getAsBoolean());
    }

    private static final class Builder {
        final Bone root = new Bone(new JsonObject(), "origin");
        final List<Sheet> sheets = new ArrayList<>();
        int cubes, groups, polygons;

        void mesh(Bone bone, JsonObject o) {
            if (!visible(o)) return;
            var faces=new ArrayList<Polygon>();
            for (var entry : o.getAsJsonObject("faces").entrySet()) {
                if (++polygons>16384) throw new IllegalArgumentException("Слишком много граней");
                var f=entry.getValue().getAsJsonObject();
                var ids=array(f,"vertices");
                if (ids.size()<3 || ids.size()>4 || !f.has("texture") || f.get("texture").isJsonNull()) continue;
                int texture=f.get("texture").getAsInt();
                var sheet=sheets.get(texture);
                var vertices=new ArrayList<Vertex>();
                for (var id : ids) {
                    var v=point(o.getAsJsonObject("vertices"),id.getAsString());
                    var uv=f.getAsJsonObject("uv").getAsJsonArray(id.getAsString());
                    vertices.add(new Vertex(v,scalar(uv.get(0))/sheet.w,scalar(uv.get(1))/sheet.h));
                }
                // Blockbench stores the first three vertices in winding order, but the
                // fourth may belong between any pair. Find the diagonal through v0.
                if (vertices.size()==4) {
                    var a=vector(vertices.get(0));
                    var b=vector(vertices.get(1));
                    var c=vector(vertices.get(2));
                    var d=vector(vertices.get(3));
                    if (opposite(a,b,c,d)) Collections.rotate(vertices.subList(1,4),1);
                    else if (!opposite(a,c,b,d)) Collections.swap(vertices,2,3);
                }
                var a=vector(vertices.get(0));
                var normal=vector(vertices.get(1)).sub(a).cross(vector(vertices.get(2)).sub(a)).normalize();
                if (!normal.isFinite()) continue;
                if (vertices.size()==3) vertices.add(vertices.getLast());
                faces.add(new Polygon(texture,new Point(normal.x,normal.y,normal.z),vertices));
            }
            if (!faces.isEmpty()) bone.meshes.add(new Mesh(HandAnchors.key(str(o,"name","")),point(o,"origin"),point(o,"rotation"),faces));
        }

        static org.joml.Vector3f vector(Vertex v) {
            var p=v.position;
            return new org.joml.Vector3f(p.x,p.y,p.z);
        }

        static boolean opposite(org.joml.Vector3f a,org.joml.Vector3f b,org.joml.Vector3f c,org.joml.Vector3f d) {
            var axis=new org.joml.Vector3f(b).sub(a);
            return new org.joml.Vector3f(c).sub(a).cross(axis).dot(new org.joml.Vector3f(d).sub(a).cross(axis))<0;
        }
        void group(int depth) {
            if (++groups > 2048 || depth > 64) throw new IllegalArgumentException("Слишком сложный скелет");
        }

        void cube(Bone bone, JsonObject o) {
            if (!visible(o)) return;
            if (++cubes > 4096) throw new IllegalArgumentException("Больше 4096 кубов");
            Point a = point(o, "from"), b = point(o, "to");
            float i = num(o,"inflate",0);
            var faces = new ArrayList<Face>();
            var uv = o.getAsJsonObject("faces");
            if (uv == null) return;
            for (int side=0; side<6; side++) {
                var f = uv.getAsJsonObject(SIDES[side]);
                if (f==null || !f.has("uv") || !f.has("texture") || f.get("texture").isJsonNull()) continue;
                var r = f.getAsJsonArray("uv");
                face(faces,side,f.get("texture").getAsInt(),scalar(r.get(0)),scalar(r.get(1)),
                        scalar(r.get(2)),scalar(r.get(3)),(int)num(f,"rotation",0)/90);
            }
            if (!faces.isEmpty()) bone.cubes.add(new Cube(HandAnchors.key(str(o,"name","")),point(o,"origin"),point(o,"rotation"),
                    new Point(a.x-i,a.y-i,a.z-i),new Point(b.x+i,b.y+i,b.z+i),faces));
        }

        void face(List<Face> list,int side,int t,float u,float v,float u2,float v2,int turn) {
            var s = sheets.get(t);
            list.add(new Face(side,t,u/s.w,v/s.h,u2/s.w,v2/s.h,turn));
        }

        final Map<String,JsonObject> elements = new HashMap<>(), groupsById = new HashMap<>();
        final Map<String,Bone> byId = new HashMap<>();
        void outline(Bone parent, JsonArray outline, int depth) {
            for (var entry : outline) {
                if (entry.isJsonPrimitive()) {
                    var e = elements.get(entry.getAsString());
                    if (e != null && str(e,"type","cube").equals("cube")) {
                        // Some Figura eye controllers target named cubes directly.
                        if (parent.key.equals("eyes") && str(e,"name","").matches("(?i)[lr]eye") && visible(e)) {
                            group(depth);
                            var group=new JsonObject();
                            group.add("name",e.get("name"));
                            var eye=new Bone(group,"origin");
                            parent.children.add(eye);
                            cube(eye,e);
                        } else cube(parent,e);
                    }
                    else if (e!=null && str(e,"type","").equals("mesh")) mesh(parent,e);
                } else {
                    var node = entry.getAsJsonObject();
                    var g = groupsById.getOrDefault(str(node,"uuid",""),node);
                    String name = str(g,"name","").toLowerCase(Locale.ROOT);
                    if (!visible(node) || !visible(g) || name.matches("(portrait|skull|hud|gui|paperdoll|leftelytra|rightelytra)[0-9]*")
                            || (depth == 1 && (name.startsWith("item") || name.equals("arrow")))) continue;
                    group(depth);
                    var child = new Bone(g,"origin");
                    if (node.has("uuid")) byId.put(node.get("uuid").getAsString(),child);
                    parent.children.add(child);
                    outline(child,array(node,"children"),depth+1);
                }
            }
        }
        Rig finish(String format,List<byte[]> images) {
            if (root.count()==0) throw new IllegalArgumentException("Нет видимых кубов с UV");
            return new Rig(format,images,root);
        }
    }

    static Rig figura(JsonObject model,List<byte[]> images) {
        var b = new Builder();
        var res = model.getAsJsonObject("resolution");
        for (var entry : model.getAsJsonArray("textures")) {
            var t = entry.getAsJsonObject();
            b.sheets.add(new Sheet(num(t,"uv_width",num(res,"width",64)),num(t,"uv_height",num(res,"height",64))));
        }
        for (var e : array(model,"elements")) b.elements.put(e.getAsJsonObject().get("uuid").getAsString(),e.getAsJsonObject());
        for (var g : array(model,"groups")) b.groupsById.put(g.getAsJsonObject().get("uuid").getAsString(),g.getAsJsonObject());
        b.outline(b.root,model.getAsJsonArray("outliner"),1);
        PoseTrack.read(model,b.byId);
        return b.finish("Figura",images);
    }

    int count() {
        return bedrock==null ? root.count() : bedrock.geometry.bonesByName.values().stream().mapToInt(b->b.cubes.size()).sum();
    }
}
