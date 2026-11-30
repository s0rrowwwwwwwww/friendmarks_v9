package com.friendpings;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Сервер меток внутри мода: его включает один из друзей кнопкой "Я хост". */
public class RelayServer {
    private static final Gson GSON = new Gson();
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final int MAX_LINE = 8192;
    private static final int MAX_FRIENDS = 100;

    private final int port;
    private final Path keysFile;
    private final Map<String, String> keys = new HashMap<>();
    private final Map<String, Client> clients = new HashMap<>();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(100);
    private ServerSocket server;

    public RelayServer(int port, Path keysFile) {
        this.port = port;
        this.keysFile = keysFile;
    }

    public void start() throws IOException {
        if (Files.exists(keysFile)) {
            try {
                JsonObject saved = JsonParser.parseString(Files.readString(keysFile)).getAsJsonObject();
                saved.entrySet().forEach(e -> keys.put(e.getKey(), e.getValue().getAsString()));
            } catch (RuntimeException e) {
                throw new IOException("Повреждён файл " + keysFile.getFileName() + ", удалите его");
            }
        }
        server = new ServerSocket(port);
        daemon("friendpings-accept", this::accept);
    }

    public void stop() {
        close(server);
        sockets.forEach(RelayServer::close);
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                if (!slots.tryAcquire()) {
                    close(socket);
                    continue;
                }
                sockets.add(socket);
                daemon("friendpings-client", () -> handle(socket));
            } catch (IOException e) {
                if (!server.isClosed()) close(server);
            }
        }
    }

    private void handle(Socket socket) {
        Client me = null;
        try {
            socket.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            JsonObject hello = read(in, 10000);
            if (hello == null || !"hello".equals(hello.get("t").getAsString())) return;
            String name = hello.get("name").getAsString();
            String key = hello.get("key").getAsString();
            if (!NAME.matcher(name).matches() || key.length() < 16 || key.length() > 128) {
                reject(socket, "Неподходящий ник или ключ");
                return;
            }
            synchronized (this) {
                String low = name.toLowerCase(Locale.ROOT);
                // первый вошедший с этим ником закрепляет его за своим ключом
                String digest = sha256(key);
                String saved = keys.putIfAbsent(low, digest);
                if (saved != null && !saved.equals(digest)) {
                    reject(socket, "Ник занят другим ключом");
                    return;
                }
                if (saved == null) saveKeys();
                Client old = clients.get(low);
                if (old != null) close(old.socket);
                me = new Client(name, socket);
                me.friends = friends(hello.get("friends"));
                clients.put(low, me);
                me.send(message("ok"));
                broadcastStatus();
            }
            socket.setSoTimeout(90000);
            JsonObject msg;
            while ((msg = read(in, 90000)) != null) {
                String type = msg.get("t").getAsString();
                synchronized (this) {
                    switch (type) {
                        case "ping" -> relayPing(me, msg);
                        case "friends" -> {
                            me.friends = friends(msg.get("friends"));
                            broadcastStatus();
                        }
                        case "keepalive" -> me.send(message("pong"));
                        default -> {
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // обрыв связи или мусор от клиента: просто отключаем его
        } finally {
            synchronized (this) {
                if (me != null) {
                    me.out.shutdown();
                    if (clients.remove(me.name.toLowerCase(Locale.ROOT), me)) broadcastStatus();
                }
            }
            close(socket);
            sockets.remove(socket);
            slots.release();
        }
    }

    private void relayPing(Client me, JsonObject msg) {
        long now = System.currentTimeMillis();
        while (!me.recent.isEmpty() && now - me.recent.peekFirst() >= 3000) me.recent.removeFirst();
        if (me.recent.size() >= 5) return;
        JsonObject out = message("ping");
        out.addProperty("from", me.name);
        for (String field : new String[]{"server", "dim"}) {
            String value = msg.get(field).getAsString();
            out.addProperty(field, value.substring(0, Math.min(100, value.length())));
        }
        for (String axis : new String[]{"x", "y", "z"}) {
            double value = msg.get(axis).getAsDouble();
            if (!Double.isFinite(value) || Math.abs(value) > 3.2e7) return;
            out.addProperty(axis, value);
        }
        me.recent.addLast(now);
        for (Client other : clients.values()) {
            if (other != me && mutual(me, other)) other.send(out);
        }
    }

    /** Метки и статус видны только если оба добавили друг друга. */
    private static boolean mutual(Client a, Client b) {
        return a.friends.contains(b.name.toLowerCase(Locale.ROOT))
                && b.friends.contains(a.name.toLowerCase(Locale.ROOT));
    }

    private void broadcastStatus() {
        for (Client me : clients.values()) {
            JsonArray online = new JsonArray();
            for (Client other : clients.values()) {
                if (other != me && mutual(me, other)) online.add(other.name);
            }
            JsonObject status = message("status");
            status.add("online", online);
            me.send(status);
        }
    }

    private static Set<String> friends(JsonElement value) {
        Set<String> result = new HashSet<>();
        if (value != null && value.isJsonArray()) {
            for (JsonElement e : value.getAsJsonArray()) {
                if (result.size() >= MAX_FRIENDS) break;
                String name = e.getAsString();
                if (NAME.matcher(name).matches()) result.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    private static JsonObject read(InputStream in, long limitMillis) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        long deadline = System.currentTimeMillis() + limitMillis;
        int b;
        while ((b = in.read()) != '\n') {
            if (b < 0) return null;
            if (line.size() >= MAX_LINE || System.currentTimeMillis() > deadline) {
                throw new IOException("слишком длинное сообщение");
            }
            line.write(b);
        }
        return JsonParser.parseString(line.toString(StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private void saveKeys() {
        try {
            Files.writeString(keysFile, new GsonBuilder().setPrettyPrinting().create().toJson(keys));
        } catch (IOException e) {
            System.err.println("[friendpings] Не удалось сохранить ключи: " + e);
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject message(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        return o;
    }

    private static void reject(Socket socket, String reason) throws IOException {
        JsonObject error = message("error");
        error.addProperty("message", reason);
        socket.getOutputStream().write((GSON.toJson(error) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static void close(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    private static void daemon(String name, Runnable task) {
        Thread t = new Thread(task, name);
        t.setDaemon(true);
        t.start();
    }

    private static class Client {
        final String name;
        final Socket socket;
        final ArrayDeque<Long> recent = new ArrayDeque<>();
        /** Отдельный поток отправки, чтобы медленный клиент не тормозил остальных. */
        final ThreadPoolExecutor out = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256), r -> {
            Thread t = new Thread(r, "friendpings-out");
            t.setDaemon(true);
            return t;
        });
        Set<String> friends = new HashSet<>();

        Client(String name, Socket socket) {
            this.name = name;
            this.socket = socket;
        }

        void send(JsonObject message) {
            byte[] data = (GSON.toJson(message) + "\n").getBytes(StandardCharsets.UTF_8);
            try {
                out.execute(() -> {
                    try {
                        socket.getOutputStream().write(data);
                    } catch (IOException e) {
                        close(socket);
                    }
                });
            } catch (RejectedExecutionException e) {
                close(socket);
            }
        }
    }
}
