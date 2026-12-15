package dev.rinko;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

record RintawaBridgeConfig(Boolean enabled, Integer port, Boolean allowTools) {
    static final int DEFAULT_PORT = 8765;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final String FILE_NAME = "rinko-rintawa.json";

    static RintawaBridgeConfig load() throws IOException {
        return load(FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME));
    }

    static RintawaBridgeConfig load(Path path) throws IOException {
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
            var defaults = new RintawaBridgeConfig(null, DEFAULT_PORT, null);
            try {
                Files.writeString(path, JSON.toJson(defaults) + System.lineSeparator(), StandardOpenOption.CREATE_NEW);
                return defaults;
            } catch (java.nio.file.FileAlreadyExistsException ignored) {
                // Another server created the file. Read its settings below.
            }
        }
        try (Reader reader = Files.newBufferedReader(path)) {
            var config = JSON.fromJson(reader, RintawaBridgeConfig.class);
            if (config == null || config.listenPort() < 1 || config.listenPort() > 65_535) {
                throw new IOException(FILE_NAME + ": port must be between 1 and 65535");
            }
            return config;
        } catch (JsonParseException e) {
            throw new IOException(FILE_NAME + ": invalid JSON", e);
        }
    }

    int listenPort() {
        return port == null ? DEFAULT_PORT : port;
    }

    boolean enabledFor(boolean privateWorld) {
        return enabled == null ? privateWorld : enabled;
    }
}
