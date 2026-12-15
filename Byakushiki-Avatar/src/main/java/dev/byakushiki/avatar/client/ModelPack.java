package dev.byakushiki.avatar.client;

import com.google.gson.*;
import dev.byakushiki.avatar.client.model.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;

/** Untrusted assets are read in memory, never extracted. No external references. */
final class ModelPack {
    private static final int LIMIT = 32 * 1024 * 1024;
    private final Map<String, byte[]> files = new TreeMap<>();
    private int remaining = LIMIT;

    static Rig load(Path source) throws IOException {
        var pack = new ModelPack();
        if (Files.isSymbolicLink(source)) throw new IOException("Ссылки не поддерживаются");
        if (Files.isDirectory(source)) {
            try (var stream = Files.walk(source, 16)) {
                for (var p : stream.limit(1025).toList()) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        String path = source.relativize(p).toString().replace('\\', '/');
                        if (asset(path)) pack.read(path, Files.newInputStream(p));
                    }
                }
            }
        } else {
            if (Files.size(source) > 64L * 1024 * 1024) throw new IOException("ZIP больше 64 МиБ");
            try (var zip = new ZipFile(source.toFile())) {
                if (zip.size() > 1024) throw new IOException("Больше 1024 файлов");
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (!entry.isDirectory() && asset(name)) pack.read(name, zip.getInputStream(entry));
                }
            }
        }
        return pack.parse();
    }

    private static boolean asset(String path) {
        String s = path.toLowerCase(Locale.ROOT);
        return s.endsWith(".lua") || s.endsWith(".json") || s.endsWith(".bbmodel") || s.endsWith(".png");
    }

    private void read(String path, InputStream in) throws IOException {
        try (in) {
            if (path.startsWith("/") || path.contains("\\") || Arrays.asList(path.split("/")).contains(".."))
                throw new IOException("Недопустимый путь в модели");
            byte[] data = in.readNBytes(remaining + 1);
            remaining -= data.length;
            if (remaining < 0 || files.putIfAbsent(path, data) != null)
                throw new IOException("Повтор файла или больше 32 МиБ данных");
        }
    }

    private String find(String suffix) {
        return files.keySet().stream().filter(s -> s.equals(suffix) || s.endsWith("/" + suffix))
                .min(Comparator.comparingInt(String::length)).orElse(null);
    }

    private JsonObject json(String path) throws IOException {
        if (!files.containsKey(path)) throw new IOException("Нет файла " + path);
        return JsonParser.parseString(new String(files.get(path), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static String dir(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }

    private int avatarScore(String path) {
        try {
            var data = json(path);
            int score = data.getAsJsonArray("elements").size();
            for (var entry : data.getAsJsonArray("outliner")) {
                if (entry.isJsonObject() && entry.getAsJsonObject().has("name") &&
                        entry.getAsJsonObject().get("name").getAsString().matches("(?i)root|whole|body|head")) return score + 100000;
            }
            return score;
        } catch (Exception ignored) { return -1; }
    }

    private Rig parse() throws IOException {
        String ysm = find("ysm.json");
        String model = find("main.json");
        String png = null;
        String animation = null;
        if (ysm != null) {
            var root = json(ysm);
            if (root.has("files")) {
                var player = root.getAsJsonObject("files").getAsJsonObject("player");
                model = dir(ysm) + player.getAsJsonObject("model").get("main").getAsString();
                if (player.has("animation")) {
                    var ref = player.get("animation");
                    if (ref.isJsonObject()) ref = ref.getAsJsonObject().get("main");
                    if (ref != null && ref.isJsonPrimitive()) animation = dir(ysm) + ref.getAsString();
                }
                if (player.has("texture")) {
                    var t = player.get("texture");
                    if (t.isJsonArray()) t = t.getAsJsonArray().get(0);
                    if (t.isJsonObject()) t = t.getAsJsonObject().get("uv");
                    png = dir(ysm) + t.getAsString();
                }
            }
        }
        String descriptor = find("model.json");
        var config = descriptor == null ? new BedrockModelConfig() : new Gson().fromJson(json(descriptor),BedrockModelConfig.class);
        config.applyDefaults();
        if (descriptor != null && ysm == null) {
            if (!config.geometry.isBlank()) model = dir(descriptor)+config.geometry;
            if (!config.animation.isBlank()) animation = dir(descriptor)+config.animation;
            if (!config.texture.isBlank()) png = dir(descriptor)+config.texture;
        }
        if (model == null) model = files.keySet().stream().filter(p -> p.endsWith(".geo.json")).findFirst().orElse(null);
        if (model == null) {
            var bb = find("model.bbmodel");
            if (bb == null) bb = files.keySet().stream().filter(p -> p.endsWith(".bbmodel"))
                    .max(Comparator.comparingInt(this::avatarScore))
                    .orElseThrow(() -> new IOException("Нужен model.bbmodel, main.json или *.geo.json"));
            var data = json(bb);
            List<byte[]> images = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (var entry : data.getAsJsonArray("textures")) {
                var texture = entry.getAsJsonObject();
                String file = texture.get("name").getAsString();
                var bytes = files.get(dir(bb) + file);
                if (bytes == null && texture.has("relative_path")) bytes = files.get(dir(bb) + texture.get("relative_path").getAsString());
                if (bytes == null && texture.has("source")) {
                    String source = texture.get("source").getAsString();
                    String prefix = "data:image/png;base64,";
                    if (source.startsWith(prefix)) bytes = Base64.getDecoder().decode(source.substring(prefix.length()));
                }
                if (bytes == null) throw new IOException("Нет текстуры " + file);
                images.add(bytes);
                names.add(file.toLowerCase(Locale.ROOT).replaceFirst("[.]png$",""));
            }
            var rig = Rig.figura(data, images);
            var lua = FiguraLua.read(files,dir(bb),bb.substring(dir(bb).length(),bb.length()-8));
            return new Rig(rig.format(),images,rig.root(),lua,null,List.copyOf(names));
        }
        if (png == null) {
            String name = model.substring(model.lastIndexOf('/') + 1).replace(".geo.json", ".png").replace(".json", ".png");
            png = find(name);
            if (png == null) png = find("texture.png");
            if (png == null) png = files.keySet().stream().filter(p -> p.endsWith(".png") && !p.endsWith("avatar.png"))
                    .findFirst().orElse(null);
        }
        if (png == null || !files.containsKey(png)) throw new IOException("Не найдена текстура PNG");
        String stem = model.substring(model.lastIndexOf('/') + 1).replace(".geo.json", "").replace(".json", "");
        if (animation == null) animation = find(stem + ".animation.json");
        if (animation == null) animation = find("animation.json");
        if (animation == null) animation = files.keySet().stream().filter(p->p.endsWith(".animation.json")).findFirst().orElse(null);
        boolean isYsm = ysm != null || find("arm.json") != null;
        var geo = json(model);
        var anim = animation == null || !files.containsKey(animation) ? null : json(animation);
        var asset = new BedrockAsset(UUID.randomUUID().toString(),config,geo.toString(),anim == null ? null : anim.toString());
        return new Rig(isYsm ? "YSM" : "GeckoLib",List.of(files.get(png)),null,null,asset);
    }
}
