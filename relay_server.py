#!/usr/bin/env python3
"""Сервер меток для мода Friend Pings. Нужен только Python 3.8+.

Запуск:  python relay_server.py            (порт 25580)
         python relay_server.py 30000      (другой порт)
"""
import asyncio
import hashlib
import json
import math
import os
import re
import sys
import time

NAME_RE = re.compile(r"^[A-Za-z0-9_]{1,16}$")
KEYS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "keys.json")
MAX_CLIENTS = 500
MAX_FRIENDS = 100

clients = {}      # ник в нижнем регистре -> Client
connections = 0
keys = {}         # ник в нижнем регистре -> хеш личного ключа


class Client:
    def __init__(self, name, writer):
        self.name = name
        self.writer = writer
        self.friends = set()
        self.recent = []

    def send(self, message):
        if self.writer.is_closing():
            return
        if self.writer.transport.get_write_buffer_size() > 65536:
            self.writer.close()  # клиент не читает данные
            return
        self.writer.write((json.dumps(message, ensure_ascii=False) + "\n").encode("utf-8"))


def load_keys():
    if os.path.exists(KEYS_FILE):
        with open(KEYS_FILE, encoding="utf-8") as f:
            keys.update(json.load(f))


def save_keys():
    with open(KEYS_FILE + ".tmp", "w", encoding="utf-8") as f:
        json.dump(keys, f, indent=1)
    os.replace(KEYS_FILE + ".tmp", KEYS_FILE)


def parse_friends(value):
    if not isinstance(value, list):
        return set()
    return {n.lower() for n in value[:MAX_FRIENDS] if isinstance(n, str) and NAME_RE.match(n)}


def mutual(a, b):
    """Метки и статус видны только если оба добавили друг друга."""
    return b.name.lower() in a.friends and a.name.lower() in b.friends


def broadcast_status():
    for me in list(clients.values()):
        online = [o.name for o in list(clients.values()) if o is not me and mutual(me, o)]
        me.send({"t": "status", "online": online})


def handle_ping(me, msg):
    now = time.monotonic()
    me.recent = [t for t in me.recent if now - t < 3]
    if len(me.recent) >= 5:
        return
    try:
        coords = [float(msg[k]) for k in ("x", "y", "z")]
        server, dim = str(msg["server"])[:100], str(msg["dim"])[:100]
    except (KeyError, TypeError, ValueError, OverflowError):
        return
    if not all(math.isfinite(c) and abs(c) <= 3.2e7 for c in coords):
        return
    me.recent.append(now)
    out = {"t": "ping", "from": me.name, "server": server, "dim": dim,
           "x": coords[0], "y": coords[1], "z": coords[2]}
    for other in list(clients.values()):
        if other is not me and mutual(me, other):
            other.send(out)


async def read_message(reader, timeout):
    line = await asyncio.wait_for(reader.readline(), timeout)
    if not line:
        return None
    message = json.loads(line.decode("utf-8"))
    if not isinstance(message, dict):
        raise ValueError("not an object")
    return message


async def handle(reader, writer):
    global connections
    me = None
    connections += 1
    try:
        if connections > MAX_CLIENTS:
            return
        hello = await read_message(reader, 10)
        if not hello or hello.get("t") != "hello":
            return
        name, key = hello.get("name"), hello.get("key")
        if not (isinstance(name, str) and NAME_RE.match(name)
                and isinstance(key, str) and 16 <= len(key) <= 128):
            Client("?", writer).send({"t": "error", "message": "Неподходящий ник или ключ"})
            return
        low = name.lower()
        digest = hashlib.sha256(key.encode("utf-8")).hexdigest()
        # первый вошедший с этим ником закрепляет его за своим ключом
        if keys.setdefault(low, digest) != digest:
            Client(name, writer).send({"t": "error", "message": "Ник занят другим ключом"})
            print(f"Отклонён: {name} (другой ключ)")
            return
        save_keys()
        if low in clients:
            clients[low].writer.close()
        me = Client(name, writer)
        me.friends = parse_friends(hello.get("friends"))
        clients[low] = me
        me.send({"t": "ok"})
        broadcast_status()
        print(f"Вошёл: {name}")
        while True:
            msg = await read_message(reader, 90)
            if msg is None:
                break
            kind = msg.get("t")
            if kind == "ping":
                handle_ping(me, msg)
            elif kind == "friends":
                me.friends = parse_friends(msg.get("friends"))
                broadcast_status()
            elif kind == "keepalive":
                me.send({"t": "pong"})
    except (asyncio.TimeoutError, ConnectionError, ValueError, RecursionError):
        pass
    finally:
        connections -= 1
        if me and clients.get(me.name.lower()) is me:
            del clients[me.name.lower()]
            broadcast_status()
            print(f"Вышел: {me.name}")
        writer.close()


async def main(port):
    load_keys()
    server = await asyncio.start_server(handle, "0.0.0.0", port, limit=8192)
    print(f"Сервер меток запущен на порту {port}. Не закрывайте это окно.", flush=True)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    try:
        asyncio.run(main(int(sys.argv[1]) if len(sys.argv) > 1 else 25580))
    except KeyboardInterrupt:
        pass
