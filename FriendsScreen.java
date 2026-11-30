package com.friendpings;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.List;

public class FriendsScreen extends Screen {
    private static final int ROW = 22;
    private static final int LIST_TOP = 110;

    private TextFieldWidget nameField;
    private TextFieldWidget addressField;
    private ButtonWidget bindButton;
    private boolean binding;
    private int page;
    private String message = "";

    public FriendsScreen() {
        super(Text.literal("Метки друзей"));
    }

    @Override
    protected void init() {
        Config config = FriendPingsClient.config;
        int left = width / 2 - 150;

        String oldName = nameField == null ? "" : nameField.getText();
        String oldAddress = addressField == null ? config.relayAddress : addressField.getText();

        addressField = new TextFieldWidget(textRenderer, left, 34, 200, 20, Text.literal("Сервер меток"));
        addressField.setMaxLength(100);
        addressField.setText(oldAddress);
        addDrawableChild(addressField);
        addDrawableChild(ButtonWidget.builder(Text.literal("Подключить"), b -> connect())
                .dimensions(left + 206, 34, 94, 20).build());

        nameField = new TextFieldWidget(textRenderer, left, 74, 200, 20, Text.literal("Ник друга"));
        nameField.setMaxLength(16);
        nameField.setPlaceholder(Text.literal("Ник друга"));
        nameField.setText(oldName);
        addDrawableChild(nameField);
        addDrawableChild(ButtonWidget.builder(Text.literal("Добавить"), b -> add())
                .dimensions(left + 206, 74, 94, 20).build());

        List<String> friends = config.friends;
        int perPage = Math.max(1, (height - LIST_TOP - 80) / ROW);
        int pages = Math.max(1, (friends.size() + perPage - 1) / perPage);
        page = Math.max(0, Math.min(page, pages - 1));
        for (int i = 0; i < perPage && page * perPage + i < friends.size(); i++) {
            String friend = friends.get(page * perPage + i);
            addDrawableChild(ButtonWidget.builder(Text.literal("Удалить"), b -> remove(friend))
                    .dimensions(left + 230, LIST_TOP + i * ROW, 70, 20).build());
        }
        if (pages > 1) {
            addDrawableChild(ButtonWidget.builder(Text.literal("<"), b -> { page--; clearAndInit(); })
                    .dimensions(left - 24, LIST_TOP, 20, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal(">"), b -> { page++; clearAndInit(); })
                    .dimensions(left + 304, LIST_TOP, 20, 20).build());
        }

        bindButton = addDrawableChild(ButtonWidget.builder(bindText(), b -> {
            binding = true;
            setFocused(null);
            b.setMessage(Text.literal("Нажмите клавишу или мышь..."));
        }).dimensions(left, height - 76, 196, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Я хост: " + (config.host ? "ДА" : "НЕТ")), b -> toggleHost())
                .dimensions(left + 200, height - 76, 100, 20).build());

        addDrawableChild(ButtonWidget.builder(tabText(), b -> {
            config.onlyTab = !config.onlyTab;
            config.save();
            b.setMessage(tabText());
        }).dimensions(left, height - 52, 196, 20).build());
        addDrawableChild(ButtonWidget.builder(soundText(), b -> {
            config.sound = !config.sound;
            config.save();
            b.setMessage(soundText());
        }).dimensions(left + 200, height - 52, 100, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Готово"), b -> close())
                .dimensions(width / 2 - 75, height - 26, 150, 20).build());
    }

    private Text bindText() {
        return Text.literal("Кнопка метки: ").append(FriendPingsClient.pingKey.getBoundKeyLocalizedText());
    }

    private Text tabText() {
        return Text.literal("Только друзья из таба: " + (FriendPingsClient.config.onlyTab ? "ДА" : "НЕТ"));
    }

    private Text soundText() {
        return Text.literal("Звук: " + (FriendPingsClient.config.sound ? "ДА" : "НЕТ"));
    }

    private void connect() {
        String address = addressField.getText().trim();
        if (address.isEmpty()) return;
        FriendPingsClient.config.relayAddress = address;
        FriendPingsClient.config.save();
        FriendPingsClient.relay.setAddress(address);
        message = "";
    }

    private void toggleHost() {
        Config config = FriendPingsClient.config;
        message = "";
        if (config.host) {
            FriendPingsClient.stopHost();
            config.host = false;
        } else {
            message = FriendPingsClient.startHost();
            if (message.isEmpty()) {
                config.host = true;
                addressField.setText("127.0.0.1:" + FriendPingsClient.PORT);
                connect();
            }
        }
        config.save();
        clearAndInit();
    }

    private void add() {
        String name = nameField.getText().trim();
        Config config = FriendPingsClient.config;
        if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            message = "Ник: латиница, цифры и _ (до 16 символов)";
        } else if (name.equalsIgnoreCase(client.getSession().getUsername())) {
            message = "Это ваш собственный ник";
        } else if (config.isFriend(name)) {
            message = "Этот друг уже добавлен";
        } else if (config.friends.size() >= 100) {
            message = "Максимум 100 друзей";
        } else {
            config.friends.add(name);
            nameField.setText("");
            message = "";
            friendsChanged();
        }
    }

    private void remove(String friend) {
        FriendPingsClient.config.friends.remove(friend);
        FriendPingsClient.PINGS.remove(friend.toLowerCase(java.util.Locale.ROOT));
        friendsChanged();
    }

    private void friendsChanged() {
        FriendPingsClient.config.save();
        FriendPingsClient.relay.setFriends(FriendPingsClient.config.friends);
        clearAndInit();
    }

    private void finishBinding(InputUtil.Key key) {
        KeyBinding ping = FriendPingsClient.pingKey;
        ping.setBoundKey(key);
        KeyBinding.updateKeysByCode();
        client.options.write();
        binding = false;
        bindButton.setMessage(bindText());
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (binding) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                binding = false;
                bindButton.setMessage(bindText());
            } else {
                finishBinding(InputUtil.fromKeyCode(keyCode, scanCode));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER && nameField.isFocused()) {
            add();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (binding) {
            finishBinding(InputUtil.Type.MOUSE.createFromCode(button));
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        Config config = FriendPingsClient.config;
        RelayClient relay = FriendPingsClient.relay;
        int left = width / 2 - 150;

        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 8, 0xFFFFFFFF);
        context.drawTextWithShadow(textRenderer, "Сервер меток: " + relay.status(), left, 22,
                relay.isReady() ? 0xFF55FF55 : 0xFFFF5555);
        context.drawTextWithShadow(textRenderer,
                message.isEmpty() ? "Друг тоже должен добавить ваш ник" : message, left, 62,
                message.isEmpty() ? 0xFFAAAAAA : 0xFFFF5555);

        int perPage = Math.max(1, (height - LIST_TOP - 80) / ROW);
        for (int i = 0; i < perPage && page * perPage + i < config.friends.size(); i++) {
            String friend = config.friends.get(page * perPage + i);
            boolean online = relay.isOnline(friend);
            int y = LIST_TOP + i * ROW + 6;
            context.drawTextWithShadow(textRenderer, friend, left, y, 0xFFFFFFFF);
            context.drawTextWithShadow(textRenderer, online ? "в сети" : "офлайн/не добавил",
                    left + 100, y, online ? 0xFF55FF55 : 0xFF888888);
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
