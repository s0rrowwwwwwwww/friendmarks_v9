package com.friendpings;

public record Ping(String from, String server, String dim, double x, double y, double z, long created) {
}
