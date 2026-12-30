package me.lucko.luckperms.minestom;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.lucko.luckperms.common.config.generic.adapter.ConfigurationAdapter;
import me.lucko.luckperms.common.plugin.LuckPermsPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.yaml.snakeyaml.Yaml;

public final class YamlConfigurationAdapter implements ConfigurationAdapter {

    private final LuckPermsPlugin plugin;
    private final Path path;
    private Map<String, Object> root = Collections.emptyMap();

    public YamlConfigurationAdapter(@NotNull LuckPermsPlugin plugin, @NotNull Path path) {
        this.plugin = plugin;
        this.path = path;
        this.reload();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void reload() {
        try (Reader reader = Files.newBufferedReader(this.path, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            this.root = loaded instanceof Map<?, ?> map ? (Map<String, Object>) map : Collections.emptyMap();
        } catch (IOException e) {
            throw new RuntimeException("Failed to load LuckPerms config from " + this.path, e);
        }
    }

    private @Nullable Object resolvePath(@NotNull String path) {
        Object current = this.root;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    @Override
    public String getString(String path, String def) {
        Object value = resolvePath(path);
        return value == null ? def : value.toString();
    }

    @Override
    public int getInteger(String path, int def) {
        Object value = resolvePath(path);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String string) {
            try {
                return Integer.parseInt(string.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    @Override
    public boolean getBoolean(String path, boolean def) {
        Object value = resolvePath(path);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String string) {
            return Boolean.parseBoolean(string.trim());
        }
        return def;
    }

    @Override
    public List<String> getStringList(String path, List<String> def) {
        Object value = resolvePath(path);
        if (!(value instanceof List<?> list)) {
            return def;
        }
        return list.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList();
    }

    @Override
    public Map<String, String> getStringMap(String path, Map<String, String> def) {
        Object value = resolvePath(path);
        if (!(value instanceof Map<?, ?> map)) {
            return def;
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.put(entry.getKey().toString(), entry.getValue().toString());
            }
        }
        return result;
    }

    @Override
    public LuckPermsPlugin getPlugin() {
        return this.plugin;
    }

}
