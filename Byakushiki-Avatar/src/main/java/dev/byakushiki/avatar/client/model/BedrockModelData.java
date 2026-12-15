package dev.byakushiki.avatar.client.model;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Runtime data structures and JSON parser for Bedrock .geo.json (1.12+) and .animation.json (1.8+).
 */
public final class BedrockModelData {

    private static final Gson GSON = new Gson();

    private BedrockModelData() {}

    public record Vec3Expr(MolangEvaluator.Expr x, MolangEvaluator.Expr y, MolangEvaluator.Expr z) {
        public static final Vec3Expr ZERO = new Vec3Expr(MolangEvaluator.compileConstant(0), MolangEvaluator.compileConstant(0), MolangEvaluator.compileConstant(0));
        public static final Vec3Expr ONE = new Vec3Expr(MolangEvaluator.compileConstant(1), MolangEvaluator.compileConstant(1), MolangEvaluator.compileConstant(1));

        public void eval(MolangEvaluator.Context ctx, float[] out) {
            out[0] = (float) x.eval(ctx);
            out[1] = (float) y.eval(ctx);
            out[2] = (float) z.eval(ctx);
        }
    }

    public record QuadVertex(float x, float y, float z, float u, float v) {}

    public record FaceQuad(QuadVertex[] vertices, float nx, float ny, float nz) {}

    public static final class CubeDef {
        public final float originX, originY, originZ;
        public final float sizeX, sizeY, sizeZ;
        public final float pivotX, pivotY, pivotZ;
        public final float rotX, rotY, rotZ;
        public final boolean hasRotation;
        public final List<FaceQuad> quads;

        public CubeDef(float originX, float originY, float originZ,
                       float sizeX, float sizeY, float sizeZ,
                       float pivotX, float pivotY, float pivotZ,
                       float rotX, float rotY, float rotZ,
                       boolean hasRotation,
                       List<FaceQuad> quads) {
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.pivotZ = pivotZ;
            this.rotX = rotX;
            this.rotY = rotY;
            this.rotZ = rotZ;
            this.hasRotation = hasRotation;
            this.quads = quads;
        }
    }

    public record Locator(String name,float[] position,float[] rotation) {}

    public static final class BoneDef {
        public final List<Locator> locators=new ArrayList<>();
        public final String name;
        public final String parentName;
        public final float pivotX, pivotY, pivotZ;
        public final float rotX, rotY, rotZ;
        public final List<CubeDef> cubes = new ArrayList<>();
        public final List<BoneDef> children = new ArrayList<>();
        public boolean hidden;
        public BoneDef parent;

        public BoneDef(String name, String parentName, float pivotX, float pivotY, float pivotZ, float rotX, float rotY, float rotZ) {
            this.name = name;
            this.parentName = parentName;
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.pivotZ = pivotZ;
            this.rotX = rotX;
            this.rotY = rotY;
            this.rotZ = rotZ;
        }
    }

    public static final class Geometry {
        public final int textureWidth;
        public final int textureHeight;
        public final List<BoneDef> roots = new ArrayList<>();
        public final Map<String, BoneDef> bonesByName = new LinkedHashMap<>();

        public Geometry(int textureWidth, int textureHeight) {
            this.textureWidth = textureWidth;
            this.textureHeight = textureHeight;
        }
    }

    public record Keyframe(float time, Vec3Expr pre, Vec3Expr post, boolean catmullRom) {}

    public static final class BoneChannel {
        public final boolean constant;
        public final Vec3Expr constantValue;
        public final List<Keyframe> keyframes;

        public BoneChannel(Vec3Expr constantValue) {
            this.constant = true;
            this.constantValue = constantValue;
            this.keyframes = Collections.emptyList();
        }

        public BoneChannel(List<Keyframe> keyframes) {
            this.constant = false;
            this.constantValue = null;
            this.keyframes = keyframes;
        }
    }

    public static final class BoneAnimation {
        public BoneChannel rotation;
        public BoneChannel position;
        public BoneChannel scale;
    }

    public enum LoopMode {
        ONCE, LOOP, HOLD_ON_LAST_FRAME
    }

    public static final class AnimationDef {
        public final String name;
        public final float length;
        public final LoopMode loopMode;
        public final Map<String, BoneAnimation> bones = new LinkedHashMap<>();
        public final List<TimedScript> scripts = new ArrayList<>();

        public AnimationDef(String name, float length, LoopMode loopMode) {
            this.name = name;
            this.length = length;
            this.loopMode = loopMode;
        }
    }

    public record TimedScript(float time, MolangEvaluator.Expr expr) {}

    private static boolean visible(JsonObject data) {
        return (!data.has("visibility") || data.get("visibility").getAsBoolean())
                && (!data.has("export") || data.get("export").getAsBoolean())
                && (!data.has("neverRender") || !data.get("neverRender").getAsBoolean());
    }

    public static Geometry parseGeometry(String jsonText) {
        JsonObject root = GSON.fromJson(jsonText, JsonObject.class);
        JsonArray geoArray = root.getAsJsonArray("minecraft:geometry");
        if (geoArray == null || geoArray.isEmpty()) {
            throw new IllegalArgumentException("Missing minecraft:geometry array");
        }
        JsonObject geoObj = geoArray.get(0).getAsJsonObject();
        JsonObject desc = geoObj.getAsJsonObject("description");
        int texW = desc != null && desc.has("texture_width") ? desc.get("texture_width").getAsInt() : 64;
        int texH = desc != null && desc.has("texture_height") ? desc.get("texture_height").getAsInt() : 64;

        Geometry geometry = new Geometry(texW, texH);
        JsonArray bonesArr = geoObj.getAsJsonArray("bones");
        if (bonesArr == null) {
            throw new IllegalArgumentException("Missing bones");
        }

        if (texW<=0 || texH<=0 || bonesArr.size()>2048) throw new IllegalArgumentException("Invalid texture or skeleton size");
        int cubes=0;
        for (JsonElement el : bonesArr) {
            JsonObject b = el.getAsJsonObject();
            String name = b.get("name").getAsString();
            String parent = b.has("parent") && !b.get("parent").isJsonNull() ? b.get("parent").getAsString() : null;
            if (parent != null && parent.isEmpty()) parent = null;
            float[] pivot = readFloat3(b.get("pivot"), 0, 0, 0);
            float[] rot = readFloat3(b.get("rotation"), 0, 0, 0);
            boolean boneMirror = b.has("mirror") && b.get("mirror").getAsBoolean();

            BoneDef bone = new BoneDef(name, parent, pivot[0], pivot[1], pivot[2], rot[0], rot[1], rot[2]);
            bone.hidden = !visible(b);
            if (b.has("locators") && b.get("locators").isJsonObject()) {
                for (var locator:b.getAsJsonObject("locators").entrySet()) {
                    if (bone.locators.size()>=64) break;
                    var value=locator.getValue();
                    var obj=value.isJsonObject() ? value.getAsJsonObject() : null;
                    float[] offset=readFloat3(obj==null ? value : obj.get("offset"),0,0,0);
                    float[] rotation=readFloat3(obj==null ? null : obj.get("rotation"),0,0,0);
                    bone.locators.add(new Locator(locator.getKey(),offset,rotation));
                }
            }
            if (b.has("cubes") && b.get("cubes").isJsonArray()) {
                for (JsonElement ce : b.getAsJsonArray("cubes")) {
                    if (++cubes>4096) throw new IllegalArgumentException("Too many cubes");
                    if (visible(ce.getAsJsonObject())) bone.cubes.add(parseCube(ce.getAsJsonObject(), texW, texH, boneMirror, pivot));
                }
            }
            if (name.isBlank() || geometry.bonesByName.put(name,bone)!=null)
                throw new IllegalArgumentException("Duplicate or empty bone name");
        }

        for (BoneDef bone : geometry.bonesByName.values()) {
            if (bone.parentName != null) {
                BoneDef parent = geometry.bonesByName.get(bone.parentName);
                if (parent == null) throw new IllegalArgumentException("Unknown parent "+bone.parentName);
                bone.parent = parent;
                parent.children.add(bone);
                continue;
            }
            geometry.roots.add(bone);
        }

        for (var bone : geometry.bonesByName.values()) {
            int depth=0;
            for (var b=bone; b!=null; b=b.parent)
                if (++depth>64) throw new IllegalArgumentException("Invalid bone hierarchy");
        }
        if (cubes==0) throw new IllegalArgumentException("No cubes");
        return geometry;
    }

    private static CubeDef parseCube(JsonObject c, int texW, int texH, boolean boneMirror, float[] bonePivot) {
        float[] origin = readFloat3(c.get("origin"), 0, 0, 0);
        float[] size = readFloat3(c.get("size"), 0, 0, 0);
        float inflate = c.has("inflate") ? coordinate(c.get("inflate")) : 0.0f;
        boolean mirror = c.has("mirror") ? c.get("mirror").getAsBoolean() : boneMirror;
        float[] pivot = c.has("pivot") ? readFloat3(c.get("pivot"), bonePivot[0], bonePivot[1], bonePivot[2]) : bonePivot;
        boolean hasRot = c.has("rotation");
        float[] rot = hasRot ? readFloat3(c.get("rotation"), 0, 0, 0) : new float[]{0, 0, 0};

        // Bedrock cube flipped along X into right-handed world space (X_gl = -x_bedrock)
        float minX = -(origin[0] + size[0]) - inflate;
        float maxX = -origin[0] + inflate;
        float minY = origin[1] - inflate;
        float maxY = origin[1] + size[1] + inflate;
        float minZ = origin[2] - inflate;
        float maxZ = origin[2] + size[2] + inflate;

        List<FaceQuad> quads = new ArrayList<>(6);
        JsonElement uvEl = c.get("uv");
        if (uvEl != null && uvEl.isJsonObject()) {
            buildPerFaceQuads(uvEl.getAsJsonObject(), texW, texH, minX, minY, minZ, maxX, maxY, maxZ, quads);
        } else {
            float[] uv = readFloat2(uvEl, 0, 0);
            buildBoxUvQuads(uv[0], uv[1], size[0], size[1], size[2], mirror, texW, texH,
                    minX, minY, minZ, maxX, maxY, maxZ, quads);
        }

        return new CubeDef(origin[0], origin[1], origin[2], size[0], size[1], size[2],
                pivot[0], pivot[1], pivot[2], rot[0], rot[1], rot[2], hasRot, quads);
    }

    private static void buildBoxUvQuads(float u, float v, float sx, float sy, float sz,
                                        boolean mirror, float texW, float texH,
                                        float minX, float minY, float minZ,
                                        float maxX, float maxY, float maxZ,
                                        List<FaceQuad> out) {
        float w = (float) Math.floor(sx);
        float h = (float) Math.floor(sy);
        float d = (float) Math.floor(sz);

        // Bedrock Box UV layout:
        // top:    [u + d,           v]          size [w, d]
        // bottom: [u + d + w,       v]          size [w, d]
        // right (bedrock -X -> gl +X): [u, v + d]              size [d, h]
        // front (bedrock -Z):          [u + d, v + d]          size [w, h]
        // left  (bedrock +X -> gl -X): [u + d + w, v + d]      size [d, h]
        // back  (bedrock +Z):          [u + d + w + d, v + d]  size [w, h]

        // After X_gl = -x_bedrock:
        // GL +X = Bedrock -X (West/Right face of model)
        // GL -X = Bedrock +X (East/Left face of model)
        // GL -Z = Bedrock -Z (North/Front face of model)
        // GL +Z = Bedrock +Z (South/Back face of model)

        addFace(out, Direction.UP, minX, minY, minZ, maxX, maxY, maxZ,
                u + d, v, u + d + w, v + d, mirror, texW, texH);
        addFace(out, Direction.DOWN, minX, minY, minZ, maxX, maxY, maxZ,
                u + d + w, v + d, u + d + w + w, v, mirror, texW, texH);

        float westU1 = mirror ? (u + d + w) : u;
        float westU2 = mirror ? (u + d + w + d) : (u + d);
        float eastU1 = mirror ? u : (u + d + w);
        float eastU2 = mirror ? (u + d) : (u + d + w + d);

        addFace(out, Direction.EAST, minX, minY, minZ, maxX, maxY, maxZ,
                westU1, v + d, westU2, v + d + h, mirror, texW, texH);
        addFace(out, Direction.WEST, minX, minY, minZ, maxX, maxY, maxZ,
                eastU1, v + d, eastU2, v + d + h, mirror, texW, texH);

        addFace(out, Direction.NORTH, minX, minY, minZ, maxX, maxY, maxZ,
                u + d, v + d, u + d + w, v + d + h, mirror, texW, texH);
        addFace(out, Direction.SOUTH, minX, minY, minZ, maxX, maxY, maxZ,
                u + d + w + d, v + d, u + d + w + d + w, v + d + h, mirror, texW, texH);
    }

    private static void buildPerFaceQuads(JsonObject uvObj, float texW, float texH,
                                          float minX, float minY, float minZ,
                                          float maxX, float maxY, float maxZ,
                                          List<FaceQuad> out) {
        addFaceFromObj(uvObj.getAsJsonObject("up"), Direction.UP, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
        addFaceFromObj(uvObj.getAsJsonObject("down"), Direction.DOWN, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
        addFaceFromObj(uvObj.getAsJsonObject("north"), Direction.NORTH, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
        addFaceFromObj(uvObj.getAsJsonObject("south"), Direction.SOUTH, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
        // X flipped: Bedrock west (-X) -> GL EAST (+X), Bedrock east (+X) -> GL WEST (-X)
        addFaceFromObj(uvObj.getAsJsonObject("west"), Direction.EAST, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
        addFaceFromObj(uvObj.getAsJsonObject("east"), Direction.WEST, minX, minY, minZ, maxX, maxY, maxZ, texW, texH, out);
    }

    private static void addFaceFromObj(JsonObject f, Direction dir,
                                       float minX, float minY, float minZ,
                                       float maxX, float maxY, float maxZ,
                                       float texW, float texH, List<FaceQuad> out) {
        if (f == null) return;
        float[] uv = readFloat2(f.get("uv"), 0, 0);
        float width = dir.getAxis()==Direction.Axis.X ? maxZ-minZ : maxX-minX;
        float height = dir.getAxis()==Direction.Axis.Y ? maxZ-minZ : maxY-minY;
        float[] uvSize = readFloat2(f.get("uv_size"), width, height);
        addFace(out, dir, minX, minY, minZ, maxX, maxY, maxZ,
                uv[0], uv[1], uv[0] + uvSize[0], uv[1] + uvSize[1], false, texW, texH);
        if (f.has("uv_rotation")) {
            int turns = Math.floorMod(f.get("uv_rotation").getAsInt()/90,4);
            var vertices = out.getLast().vertices();
            var original = vertices.clone();
            for (int i=0;i<4;i++) {
                var v=original[i];
                var tex=original[(i+turns)%4];
                vertices[i]=new QuadVertex(v.x(),v.y(),v.z(),tex.u(),tex.v());
            }
        }
    }

    private static void addFace(List<FaceQuad> out, Direction dir,
                                float minX, float minY, float minZ,
                                float maxX, float maxY, float maxZ,
                                float u1px, float v1px, float u2px, float v2px,
                                boolean mirror, float texW, float texH) {
        float u1 = u1px / texW;
        float u2 = u2px / texW;
        float v1 = v1px / texH;
        float v2 = v2px / texH;
        if (mirror) {
            float tmp = u1;
            u1 = u2;
            u2 = tmp;
        }

        // All vertices ordered Counter-Clockwise (CCW) when looking from outside the box
        QuadVertex[] verts = switch (dir) {
            case NORTH -> new QuadVertex[]{ // -Z (Front, outward normal 0,0,-1)
                    new QuadVertex(maxX, maxY, minZ, u1, v1),
                    new QuadVertex(maxX, minY, minZ, u1, v2),
                    new QuadVertex(minX, minY, minZ, u2, v2),
                    new QuadVertex(minX, maxY, minZ, u2, v1)
            };
            case SOUTH -> new QuadVertex[]{ // +Z (Back, outward normal 0,0,+1)
                    new QuadVertex(minX, maxY, maxZ, u1, v1),
                    new QuadVertex(minX, minY, maxZ, u1, v2),
                    new QuadVertex(maxX, minY, maxZ, u2, v2),
                    new QuadVertex(maxX, maxY, maxZ, u2, v1)
            };
            case WEST -> new QuadVertex[]{ // -X (Entity Left, outward normal -1,0,0)
                    new QuadVertex(minX, maxY, minZ, u1, v1),
                    new QuadVertex(minX, minY, minZ, u1, v2),
                    new QuadVertex(minX, minY, maxZ, u2, v2),
                    new QuadVertex(minX, maxY, maxZ, u2, v1)
            };
            case EAST -> new QuadVertex[]{ // +X (Entity Right, outward normal +1,0,0)
                    new QuadVertex(maxX, maxY, maxZ, u1, v1),
                    new QuadVertex(maxX, minY, maxZ, u1, v2),
                    new QuadVertex(maxX, minY, minZ, u2, v2),
                    new QuadVertex(maxX, maxY, minZ, u2, v1)
            };
            case UP -> new QuadVertex[]{ // +Y (Top, outward normal 0,+1,0)
                    new QuadVertex(maxX, maxY, maxZ, u1, v2),
                    new QuadVertex(maxX, maxY, minZ, u1, v1),
                    new QuadVertex(minX, maxY, minZ, u2, v1),
                    new QuadVertex(minX, maxY, maxZ, u2, v2)
            };
            case DOWN -> new QuadVertex[]{ // -Y (Bottom, outward normal 0,-1,0)
                    new QuadVertex(maxX, minY, minZ, u1, v2),
                    new QuadVertex(maxX, minY, maxZ, u1, v1),
                    new QuadVertex(minX, minY, maxZ, u2, v1),
                    new QuadVertex(minX, minY, minZ, u2, v2)
            };
        };
        out.add(new FaceQuad(verts, dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ()));
    }

    public static Map<String, AnimationDef> parseAnimations(String jsonText) {
        Map<String, AnimationDef> result = new LinkedHashMap<>();
        if (jsonText == null || jsonText.isBlank()) {
            return result;
        }
        JsonObject root = GSON.fromJson(jsonText, JsonObject.class);
        if (root == null || !root.has("animations")) {
            return result;
        }
        JsonObject animsObj = root.getAsJsonObject("animations");
        if (animsObj.size()>2048) throw new IllegalArgumentException("Too many animations");
        for (Map.Entry<String, JsonElement> entry : animsObj.entrySet()) {
            String animName = entry.getKey();
            JsonObject animJson = entry.getValue().getAsJsonObject();
            float length = animJson.has("animation_length") ? animJson.get("animation_length").getAsFloat() : 0.0f;
            LoopMode loopMode = LoopMode.ONCE;
            if (animJson.has("loop")) {
                JsonElement loopEl = animJson.get("loop");
                if (loopEl.isJsonPrimitive()) {
                    if (loopEl.getAsJsonPrimitive().isBoolean()) {
                        loopMode = loopEl.getAsBoolean() ? LoopMode.LOOP : LoopMode.ONCE;
                    } else if ("hold_on_last_frame".equalsIgnoreCase(loopEl.getAsString())) {
                        loopMode = LoopMode.HOLD_ON_LAST_FRAME;
                    }
                }
            }

            AnimationDef def = new AnimationDef(animName, length, loopMode);
            if (animJson.has("timeline") && animJson.get("timeline").isJsonObject()) {
                TreeMap<Float, MolangEvaluator.Expr> scriptMap = new TreeMap<>();
                for (Map.Entry<String, JsonElement> te : animJson.getAsJsonObject("timeline").entrySet()) {
                    try {
                        float t = Float.parseFloat(te.getKey());
                        if (te.getValue().isJsonPrimitive()) {
                            scriptMap.put(t, MolangEvaluator.compile(te.getValue().getAsString()));
                        } else if (te.getValue().isJsonArray()) {
                            StringBuilder sb = new StringBuilder();
                            for (JsonElement line : te.getValue().getAsJsonArray()) {
                                sb.append(line.getAsString()).append(';');
                            }
                            scriptMap.put(t, MolangEvaluator.compile(sb.toString()));
                        }
                    } catch (NumberFormatException ignored) {}
                }
                for (Map.Entry<Float, MolangEvaluator.Expr> se : scriptMap.entrySet()) {
                    def.scripts.add(new TimedScript(se.getKey(), se.getValue()));
                }
            }

            if (animJson.has("bones") && animJson.get("bones").isJsonObject()) {
                JsonObject bonesJson = animJson.getAsJsonObject("bones");
                for (Map.Entry<String, JsonElement> be : bonesJson.entrySet()) {
                    JsonObject bo = be.getValue().getAsJsonObject();
                    BoneAnimation ba = new BoneAnimation();
                    if (bo.has("rotation")) ba.rotation = parseChannel(bo.get("rotation"), Vec3Expr.ZERO);
                    if (bo.has("position")) ba.position = parseChannel(bo.get("position"), Vec3Expr.ZERO);
                    if (bo.has("scale")) ba.scale = parseChannel(bo.get("scale"), Vec3Expr.ONE);
                    def.bones.put(be.getKey(), ba);
                }
            }
            result.put(animName, def);
            String key=animName.substring(animName.lastIndexOf('.')+1).toLowerCase(java.util.Locale.ROOT);
            result.putIfAbsent(key,def);
            switch (key) {
                case "running","sprint" -> result.putIfAbsent("run",def);
                case "walking" -> result.putIfAbsent("walk",def);
                case "stand" -> result.putIfAbsent("idle",def);
            }
        }
        return result;
    }

    private static BoneChannel parseChannel(JsonElement el, Vec3Expr defVal) {
        if (el == null) return null;
        if (el.isJsonArray()) {
            return new BoneChannel(parseVec3Expr(el.getAsJsonArray(), defVal));
        }
        if (el.isJsonPrimitive()) {
            MolangEvaluator.Expr e = parseScalarExpr(el);
            return new BoneChannel(new Vec3Expr(e, e, e));
        }
        if (!el.isJsonObject()) return null;
        JsonObject obj = el.getAsJsonObject();
        if (obj.has("vector")) {
            return new BoneChannel(parseVec3Expr(obj.get("vector"), defVal));
        }

        TreeMap<Float, Keyframe> kfMap = new TreeMap<>();
        for (Map.Entry<String, JsonElement> ke : obj.entrySet()) {
            float t;
            try {
                t = Float.parseFloat(ke.getKey());
            } catch (NumberFormatException ignored) {
                continue;
            }
            JsonElement val = ke.getValue();
            if (val.isJsonArray() || val.isJsonPrimitive()) {
                Vec3Expr v = parseVec3Expr(val, defVal);
                kfMap.put(t, new Keyframe(t, v, v, false));
            } else if (val.isJsonObject()) {
                JsonObject ko = val.getAsJsonObject();
                boolean catmull = ko.has("lerp_mode") && "catmullrom".equalsIgnoreCase(ko.get("lerp_mode").getAsString());
                if (ko.has("vector")) {
                    Vec3Expr v = parseVec3Expr(ko.get("vector"), defVal);
                    kfMap.put(t, new Keyframe(t, v, v, catmull));
                } else {
                    Vec3Expr post = ko.has("post") ? parseVec3Expr(extractVec(ko.get("post")), defVal) : defVal;
                    Vec3Expr pre = ko.has("pre") ? parseVec3Expr(extractVec(ko.get("pre")), post) : post;
                    kfMap.put(t, new Keyframe(t, pre, post, catmull));
                }
            }
        }
        if (kfMap.isEmpty()) return null;
        return new BoneChannel(new ArrayList<>(kfMap.values()));
    }

    private static JsonElement extractVec(JsonElement el) {
        if (el != null && el.isJsonObject() && el.getAsJsonObject().has("vector")) {
            return el.getAsJsonObject().get("vector");
        }
        return el;
    }

    private static Vec3Expr parseVec3Expr(JsonElement el, Vec3Expr fallback) {
        if (el == null) return fallback;
        if (el.isJsonPrimitive()) {
            MolangEvaluator.Expr s = parseScalarExpr(el);
            return new Vec3Expr(s, s, s);
        }
        if (!el.isJsonArray()) return fallback;
        JsonArray arr = el.getAsJsonArray();
        if (arr.isEmpty()) return fallback;
        MolangEvaluator.Expr x = parseScalarExpr(arr.get(0));
        MolangEvaluator.Expr y = arr.size() > 1 ? parseScalarExpr(arr.get(1)) : MolangEvaluator.compileConstant(0);
        MolangEvaluator.Expr z = arr.size() > 2 ? parseScalarExpr(arr.get(2)) : MolangEvaluator.compileConstant(0);
        return new Vec3Expr(x, y, z);
    }

    private static MolangEvaluator.Expr parseScalarExpr(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) return MolangEvaluator.compileConstant(0);
        if (el.getAsJsonPrimitive().isNumber()) {
            return MolangEvaluator.compileConstant(el.getAsDouble());
        }
        return MolangEvaluator.compile(el.getAsString());
    }

    private static float coordinate(JsonElement value) {
        float v=value.getAsFloat();
        if (!Float.isFinite(v) || Math.abs(v)>65536) throw new IllegalArgumentException("Invalid coordinate");
        return v;
    }

    private static float[] readFloat3(JsonElement el, float dx, float dy, float dz) {
        if (el == null || !el.isJsonArray()) return new float[]{dx, dy, dz};
        JsonArray a = el.getAsJsonArray();
        return new float[]{
                a.size() > 0 ? coordinate(a.get(0)) : dx,
                a.size() > 1 ? coordinate(a.get(1)) : dy,
                a.size() > 2 ? coordinate(a.get(2)) : dz
        };
    }

    private static float[] readFloat2(JsonElement el, float du, float dv) {
        if (el == null || !el.isJsonArray()) return new float[]{du, dv};
        JsonArray a = el.getAsJsonArray();
        return new float[]{
                a.size() > 0 ? coordinate(a.get(0)) : du,
                a.size() > 1 ? coordinate(a.get(1)) : dv
        };
    }
}
