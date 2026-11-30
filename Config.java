package com.friendpings;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Настройки мода: config/friendpings.json */
public class Config {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public String relayAddress = "127.0.0.1:25580";
    /** Личный секрет: никому не передавайте, по нему сервер меток узнаёт вас. */
    public String key = UUID.randomUUID().toString().replace("-", "");
    public List<String> friends = new ArrayList<>();
    /** Показывать метку только если друг есть в табе (то есть на той же анархии). */
    public boolean onlyTab = true;
    public boolean sound = true;
    public int seconds = 15;
    /** Этот компьютер держит сервер меток для всех друзей. */
    public boolean host = false;

    private transient Path file;

    public static Config load(Path file) {
        Config config = null;
        if (Files.exists(file)) {
            try {
                config = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Config.class);
            } catch (Exception e) {
                System.err.println("[friendpings] Не удалось прочитать настройки: " + e);
                try {
                    Files.move(file, file.resolveSibling(file.getFileName() + ".broken"),
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                }
            }
        }
        if (config == null) config = new Config();
        if (config.friends == null) config.friends = new ArrayList<>();
        if (config.relayAddress == null) config.relayAddress = "127.0.0.1:25580";
        if (config.key == null || config.key.length() < 16) config.key = new Config().key;
        config.file = file;
        config.save();
        return config;
    }

    public void save() {
        try {
            Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[friendpings] Не удалось сохранить настройки: " + e);
        }
    }

    public boolean isFriend(String name) {
        return friends.stream().anyMatch(f -> f.equalsIgnoreCase(name));
    }
}
