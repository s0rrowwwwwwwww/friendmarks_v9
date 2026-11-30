package com.friendpings;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Соединение с сервером меток. Работает в фоне и не тормозит игру. */
public class RelayClient {
    private static final Gson GSON = new Gson();

    private final String name;
    private final String key;
    private final Consumer<Ping> onPing;
    private final ScheduledExecutorService sender =
            Executors.newSingleThreadScheduledExecutor(daemon("friendpings-send"));
    private final Set<String> online = ConcurrentHashMap.newKeySet();

    private volatile String address;
    private volatile List<String> friends;
    private volatile Socket socket;
    private volatile boolean ready;
    private volatile boolean running = true;
    private volatile String status = "Подключение...";

    public RelayClient(String address, String name, String key, List<String> friends, Consumer<Ping> onPing) {
        this.address = address;
        this.name = name;
        this.key = key;
        this.friends = new ArrayList<>(friends);
        this.onPing = onPing;
    }

    public void start() {
        daemon("friendpings-read").newThread(this::loop).start();
        sender.scheduleWithFixedDelay(() -> {
            if (ready) write(message("keepalive"));
        }, 20, 20, TimeUnit.SECONDS);
    }

    public void stop() {
        running = false;
        disconnect();
        sender.shutdownNow();
    }

    public String status() {
        return status;
    }

    public boolean isOnline(String friend) {
        return online.contains(friend.toLowerCase(Locale.ROOT));
    }

    public boolean isReady() {
        return ready;
    }

    public void setAddress(String newAddress) {
        address = newAddress;
        disconnect();
    }

    public void setFriends(List<String> list) {
        friends = new ArrayList<>(list);
        JsonObject msg = message("friends");
        msg.add("friends", GSON.toJsonTree(friends));
        send(msg);
    }

    public void sendPing(Ping p) {
        JsonObject msg = message("ping");
        msg.addProperty("server", p.server());
        msg.addProperty("dim", p.dim());
        msg.addProperty("x", p.x());
        msg.addProperty("y", p.y());
        msg.addProperty("z", p.z());
        send(msg);
    }

    private void send(JsonObject msg) {
        if (!running) return;
        sender.execute(() -> {
            if (ready) write(msg);
        });
    }

    private static JsonObject message(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        return o;
    }

    private synchronized void write(JsonObject msg) {
        Socket s = socket;
        if (s == null) return;
        try {
            OutputStream out = s.getOutputStream();
            out.write((GSON.toJson(msg) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            disconnect();
        }
    }

    private void disconnect() {
        ready = false;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void loop() {
        while (running) {
            String error = null;
            String target = address;
            try (Socket s = new Socket()) {
                int colon = target.lastIndexOf(':');
                String host = colon > 0 ? target.substring(0, colon) : target;
                int port = colon > 0 ? Integer.parseInt(target.substring(colon + 1).trim()) : 25580;
                s.connect(new InetSocketAddress(host.trim(), port), 5000);
                s.setSoTimeout(60000);
                socket = s;
                if (!target.equals(address)) continue;

                JsonObject hello = message("hello");
                hello.addProperty("name", name);
                hello.addProperty("key", key);
                hello.add("friends", GSON.toJsonTree(friends));
                write(hello);

                BufferedReader in = new BufferedReader(
                        new InputStreamReader(s.getInputStream*

