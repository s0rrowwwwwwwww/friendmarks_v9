package com.friendpings;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.util.InputUtil;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class FriendPingsClient implements ClientModInitializer {
    private static final double MAX_DISTANCE = 512;
    private static final long COOLDOWN_MS = 700;

    public static Config config;
    public static KeyBinding pingKey;
    public static KeyBinding menuKey;
    public static RelayClient relay;
    public static final int PORT = 25580;
    private static RelayServer server;
    /** Одна активная метка на игрока. */
    public static final Map<String, Ping> PINGS = new ConcurrentHashMap<>();

    private long lastPing;

    @Override
    public void onInitializeClient() {
        config = Config.load(FabricLoader.getInstance().getConfigDir().resolve("friendpings.json"));

        pingKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.friendpings.ping", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_V, "category.friendpings"));
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.friendpings.menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "category.friendpings"));

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> PINGS.clear());

        PingRenderer renderer = new PingRenderer();
        WorldRenderEvents.LAST.register(renderer::capture);
        HudRenderCallback.EVENT.register((context, tickCounter) -> renderer.draw(context));
    }

    private void tick(MinecraftClient client) {
        if (relay == null) {
            if (config.host) startHost();
            relay = new RelayClient(config.relayAddress, client.getSession().getUsername(),
                    config.key, config.friends, FriendPingsClient::receive);
            relay.start();
        }
        long now = System.currentTimeMillis();
        PINGS.values().removeIf(p -> now - p.created() > config.seconds * 1000L);

        while (menuKey.wasPressed()) {
            client.setScreen(new FriendsScreen());
        }
        while (pingKey.wasPressed()) {
            placePing(client);
        }
    }

    /** Возвращает пустую строку при успехе, иначе текст ошибки. */
    public static String startHost() {
        if (server != null) return "";
        RelayServer created = new RelayServer(PORT,
                FabricLoader.getInstance().getConfigDir().resolve("friendpings-keys.json"));
        try {
            created.start();
        } catch (java.io.IOException e) {
            System.err.println("[friendpings] Сервер меток не запустился: " + e);
            return "Не запустился: порт " + PORT + " занят или повреждён файл ключей";
        }
        server = created;
        return "";
    }

    public static void stopHost() {
        if (server != null) server.stop();
        server = null;
    }

    private void placePing(MinecraftClient client) {
        if (client.player == null || client.world == null || client.getCameraEntity() == null) return;
        long now = System.currentTimeMillis();
        if (now - lastPing < COOLDOWN_MS) return;

        // Только блоки, на которые вы смотрите: игроков и мобов метка не отслеживает.
        HitResult hit = client.getCameraEntity().raycast(MAX_DISTANCE, 1.0f, false);
        if (hit.getType() != HitResult.Type.BLOCK) {
            client.player.sendMessage(Text.literal("Наведитесь на блок"), true);
            return;
        }
        lastPing = now;
        Vec3d pos = hit.getPos();
        Ping ping = new Ping(client.getSession().getUsername(), serverAddress(client),
                client.world.getRegistryKey().getValue().toString(), pos.x, pos.y, pos.z, now);
        PINGS.put(ping.from().toLowerCase(Locale.ROOT), ping);
        playSound(client, 1.2f);
        if (relay.isReady()) {
            relay.sendPing(ping);
        } else {
            client.player.sendMessage(Text.literal("Метку видите только вы: " + relay.status()), true);
        }
    }

    /** Вызывается из сетевого потока, поэтому переходим в поток игры. */
    private static void receive(Ping ping) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (client.world == null || !config.isFriend(ping.from())) return;
            PINGS.put(ping.from().toLowerCase(Locale.ROOT), ping);
            if (isVisible(client, ping)) playSound(client, 1.6f);
        });
    }

    public static boolean isVisible(MinecraftClient client, Ping ping) {
        if (client.world == null || client.getNetworkHandler() == null) return false;
        if (!client.world.getRegistryKey().getValue().toString().equals(ping.dim())) return false;
        if (ping.from().equalsIgnoreCase(client.getSession().getUsername())) return true;
        if (!config.isFriend(ping.from())) return false;
        if (config.onlyTab) {
            return client.getNetworkHandler().getPlayerList().stream()
                    .anyMatch(e -> e.getProfile().getName().equalsIgnoreCase(ping.from()));
        }
        return serverAddress(client).equals(ping.server());
    }

    private static String serverAddress(MinecraftClient client) {
        ServerInfo info = client.getCurrentServerEntry();
        return info == null ? "local" : info.address.toLowerCase(Locale.ROOT);
    }

    private static void playSound(MinecraftClient client, float pitch) {
        if (config.sound) {
            client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, pitch));
        }
    }
}
