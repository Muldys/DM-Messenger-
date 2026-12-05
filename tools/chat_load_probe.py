#!/usr/bin/env python3
"""Bounded Paper 1.21.1 chat benchmark for the disposable repository fixture.

Python 3.11+, standard library only. Stop the fixture, run --prepare, and
start its Paper server with the build under test and LuckPerms installed.
Run smoke, then normal (200) or stress (300). Only fixed loopback ports
25568 (game) and 25578 (RCON) are used. Standard output is a JSON report.
The bots speak the game protocol. They do not render a Minecraft client.
"""

import argparse
import asyncio
from collections import Counter, defaultdict
from contextlib import closing
from dataclasses import dataclass, field
import json
from itertools import combinations
import math
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import sqlite3
import struct
import sys
import time
import uuid
import zlib


HOST = "127.0.0.1"
GAME_PORT = 25568
RCON_PORT = 25578
PROTOCOL = 767
PLUGIN_CHANNEL = "dm_messenger:paper_v5"
V5_GREETING = b"\x05\x07"
FIXTURE = Path(__file__).resolve().parents[1] / "build" / "tmp" / "security-362-paper"
MOTD = "DM Messenger repository chat-load fixture"
COUNTS = {"smoke": 8, "normal": 200, "stress": 300}
DB_RELATIVE_PATH = Path("plugins/DMMessenger/data/dmmessenger.db")
FRAME_LIMIT = 8 * 1024 * 1024
COLOR_CODES = re.compile(r"\u00a7.")
ONLINE = re.compile(r"\b(\d+) of a max of (\d+) players online\b")
FIXTURE_BLOCK = """
# BEGIN CHAT LOAD FIXTURE
probe_open:
  enabled: true
  routing: global
  symbol_ch: "^"
  all_chat: "on"
  read_permission: dmmessenger.general
  send_permission: dmmessenger.global.send
  exposure: vanilla_allowed
  format: "[Probe] {player}: {message}"
probe_gate:
  enabled: true
  routing: global
  symbol_ch: "~"
  all_chat: "off"
  read_permission: dmmessenger.probe.read
  send_permission: dmmessenger.probe.send
  exposure: vanilla_allowed
  format: "[Probe gate] {player}: {message}"
probe_world:
  enabled: true
  routing: global
  symbol_ch: "%"
  all_chat: "on"
  worlds: [minecraft:overworld]
  read_permission: dmmessenger.general
  send_permission: dmmessenger.global.send
  exposure: vanilla_allowed
  format: "[Probe world] {player}: {message}"
# END CHAT LOAD FIXTURE
"""


def fixture_path(relative):
    root = FIXTURE.resolve(strict=True)
    if root != FIXTURE:
        raise RuntimeError("The fixture directory must not be a junction or symlink")
    path = (root / relative).resolve(strict=True)
    if not path.is_relative_to(root):
        raise RuntimeError("The fixture file resolves outside the disposable stand")
    return path


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                if "=" in line and not line.startswith(("#", "!")))


def fixture_password(config):
    expected = {"server-ip": HOST, "server-port": str(GAME_PORT), "rcon.port": str(RCON_PORT),
                "online-mode": "false", "enable-rcon": "true", "enforce-secure-profile": "false"}
    if any(config.get(name) != value for name, value in expected.items()):
        raise RuntimeError("Expected the disposable offline Paper/RCON loopback fixture")
    password = config.get("rcon.password")
    if not password or "\\" in password or "\x00" in password:
        raise RuntimeError("Set a nonempty plain RCON password in the fixture")
    return password


def prepare_fixture():
    settings_path = fixture_path("server.properties")
    settings = properties(settings_path)
    fixture_password(settings)
    channels_path = fixture_path("plugins/DMMessenger/channels.yml")
    channels = channels_path.read_text(encoding="utf-8-sig")
    begin, end = "# BEGIN CHAT LOAD FIXTURE", "# END CHAT LOAD FIXTURE"
    if channels.count(begin) != channels.count(end) or channels.count(begin) > 1:
        raise RuntimeError("Unexpected chat-load fixture markers in channels.yml")
    if begin in channels:
        start = channels.index(begin)
        finish = channels.index(end, start) + len(end)
        channels = channels[:start] + channels[finish:]
    if re.search(r"^probe_(open|gate|world):", channels, re.MULTILINE):
        raise RuntimeError("A probe channel ID is already in use")

    updates = {"max-players": "300", "motd": MOTD, "view-distance": "2", "enable-status": "true",
               "simulation-distance": "3", "white-list": "false", "enforce-whitelist": "false"}
    lines = settings_path.read_text(encoding="utf-8").splitlines()
    lines = [line for line in lines if line.partition("=")[0] not in updates]
    lines.extend(f"{name}={value}" for name, value in updates.items())
    with socket.socket() as game, socket.socket() as rcon:
        for sock, port in ((game, GAME_PORT), (rcon, RCON_PORT)):
            if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            sock.bind((HOST, port))
        settings_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
        channels_path.write_text(channels.rstrip() + "\n" + FIXTURE_BLOCK, encoding="utf-8")
    return {"prepared": True, "fixture": str(FIXTURE), "game_port": GAME_PORT}


def varint(number):
    result = bytearray()
    while number > 127:
        result.append((number & 127) | 128)
        number >>= 7
    result.append(number)
    return bytes(result)


def read_varint(data, position=0):
    value = 0
    for shift in range(0, 35, 7):
        byte = data[position]
        position += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, position
    raise ValueError("Invalid VarInt")


def string(value):
    raw = value.encode("utf-8")
    return varint(len(raw)) + raw


def read_string(data):
    size, offset = read_varint(data)
    return data[offset:offset + size].decode("utf-8"), data[offset + size:]


class MinecraftConnection:
    def __init__(self):
        self.writer = None
        self.compression = -1

    async def open(self, next_state):
        self.reader, self.writer = await asyncio.open_connection(HOST, GAME_PORT)
        self.send(0, varint(PROTOCOL) + string(HOST) + struct.pack(">H", GAME_PORT) + varint(next_state))

    def send(self, packet, body=b""):
        data = varint(packet) + body
        if self.compression >= 0:
            if len(data) >= self.compression:
                data = varint(len(data)) + zlib.compress(data)
            else:
                data = b"\0" + data
        self.writer.write(varint(len(data)) + data)

    async def receive(self):
        length = 0
        for shift in range(0, 35, 7):
            byte = (await self.reader.readexactly(1))[0]
            length |= (byte & 127) << shift
            if byte < 128:
                break
        else:
            raise ValueError("Invalid Minecraft frame header")
        if not 0 < length < FRAME_LIMIT:
            raise ValueError("Invalid Minecraft frame length")
        frame = await self.reader.readexactly(length)
        if self.compression >= 0:
            length, offset = read_varint(frame)
            frame = frame[offset:]
            if length:
                if length >= FRAME_LIMIT:
                    raise ValueError("Oversized compressed frame")
                decoder = zlib.decompressobj()
                frame = decoder.decompress(frame, length + 1)
                if len(frame) != length or not decoder.eof:
                    raise ValueError("Invalid compressed frame")
        packet, offset = read_varint(frame)
        return packet, frame[offset:]

    def close(self):
        if self.writer:
            self.writer.close()


async def identify_fixture():
    client = MinecraftConnection()
    try:
        async with asyncio.timeout(5):
            await client.open(1)
            client.send(0)
            packet, body = await client.receive()
            status = json.loads(read_string(body)[0])
            description = status.get("description")
            if isinstance(description, dict):
                description = description.get("text")
            if packet != 0 or status.get("version", {}).get("protocol") != PROTOCOL or description != MOTD:
                raise RuntimeError("The loopback status response does not identify the chat-load fixture")
    finally:
        client.close()


class Bot(MinecraftConnection):
    def __init__(self, number, run_id, observe):
        super().__init__()
        self.number = number
        self.name = f"DML{run_id}{number:03}"
        self.modded = number % 4 == 0
        self.observe = observe
        self.ready = asyncio.Event()
        self.transfer = 0
        self.teleports = 0
        self.x = self.z = 0.0
        self.respawns = 0
        self.dead = False
        self.join_ms = None
        self.failure = None
        self.login_uuid = None
        self.gate_permission_ready = asyncio.Event()

    async def run(self, join_slots):
        try:
            async with join_slots:
                async with asyncio.timeout(15):
                    start = time.monotonic()
                    await self.login()
                    while not self.ready.is_set():
                        await self.handle()
                    self.join_ms = (time.monotonic() - start) * 1000
            while True:
                await self.handle()
        except (OSError, EOFError, ValueError, RuntimeError, IndexError) as error:
            self.failure = str(error) or type(error).__name__
        finally:
            self.close()

    async def login(self):
        await self.open(2)
        self.send(0, string(self.name) + uuid.uuid3(uuid.NAMESPACE_DNS, self.name).bytes)
        while True:
            packet, body = await self.receive()
            if packet == 3:
                self.compression = read_varint(body)[0]
            elif packet == 2:
                self.login_uuid = str(uuid.UUID(bytes=body[:16]))
                self.send(3)
                break
            elif packet in (0, 1):
                raise RuntimeError("Login rejected or requested encryption")

        self.send(0, string("en_us") + b"\x02\x00\x01\x7f\x01\x00\x01")
        while True:
            packet, body = await self.receive()
            if packet == 14:
                self.send(7, b"\0")  # Request no known packs.
            elif packet in (4, 5):
                self.send(packet, body)
            elif packet == 3:
                self.send(3)
                return
            elif packet == 2:
                raise RuntimeError("Configuration rejected")

    async def handle(self):
        packet, body = await self.receive()
        if packet == 0x0C:
            self.send(0x08, struct.pack(">f", 10.0))
        elif packet == 0x26:
            self.send(0x18, body)
        elif packet == 0x35:
            self.send(0x27, body)
        elif packet == 0x3C:
            self.dead = True
        elif packet == 0x40:
            self.send(0, varint(read_varint(body, 33)[0]))
            x, _, z = struct.unpack_from(">ddd", body)
            flags = body[32]
            self.x = x + self.x if flags & 1 else x
            self.z = z + self.z if flags & 4 else z
            self.teleports += 1
            if self.teleports == 1:
                if self.modded:
                    self.send(0x12, string("minecraft:register") + PLUGIN_CHANNEL.encode("ascii"))
                    self.v5(1, V5_GREETING)
                else:
                    self.ready.set()
        elif packet == 0x47:
            self.respawns += 1
        elif packet == 0x19 and self.modded:
            channel, frame = read_string(body)
            if channel == PLUGIN_CHANNEL:
                kind, _, size, fragment = struct.unpack_from(">BiiB", frame)
                if fragment or size != len(frame) - 10:
                    if kind in (2, 9):
                        raise RuntimeError("Unexpected multi-frame welcome or chat text")
                elif kind == 2:
                    if frame[10:] != V5_GREETING:
                        raise RuntimeError("Unexpected v5 capabilities")
                    self.ready.set()
                elif kind == 9:
                    tab, content = read_string(frame[10:])
                    self.observe(self, "v5", content, tab)
        elif packet in (0x1E, 0x39, 0x6C):
            self.observe(self, {0x1E: "disguised", 0x39: "signed", 0x6C: "system"}[packet], body, None)
        elif packet == 0x1D:
            reason = re.sub(rb"[^ -~]", b" ", body).decode().strip()
            raise RuntimeError("Play disconnect " + reason[:160])

    def v5(self, kind, body):
        self.transfer += 1
        header = struct.pack(">BiiB", kind, self.transfer, len(body), 0)
        self.send(0x12, string(PLUGIN_CHANNEL) + header + body)

    def chat(self, text):
        millis = time.time_ns() // 1_000_000
        unsigned = struct.pack(">qq", millis, secrets.randbits(63)) + b"\0" * 5
        self.send(0x06, string(text) + unsigned)

    def command(self, command):
        self.send(0x04, string(command))

    def tab_chat(self, text):
        self.v5(3, string("general") + string(text))


async def rcon(password, command):
    def send(writer, request_id, kind, text):
        body = struct.pack("<ii", request_id, kind) + text.encode("utf-8") + b"\0\0"
        writer.write(struct.pack("<i", len(body)) + body)

    async def receive(reader):
        (length,) = struct.unpack("<i", await reader.readexactly(4))
        if not 10 <= length <= 8192:
            raise RuntimeError("Unexpected RCON response length")
        body = await reader.readexactly(length)
        request_id, _ = struct.unpack_from("<ii", body)
        return request_id, COLOR_CODES.sub("", body[8:-2].decode("utf-8", errors="replace")).strip()

    async with asyncio.timeout(4):
        reader, writer = await asyncio.open_connection(HOST, RCON_PORT)
        try:
            send(writer, 1, 3, password)
            request_id, _ = await receive(reader)
            if request_id != 1:
                raise RuntimeError("Fixture RCON authentication failed")
            send(writer, 2, 2, command)
            request_id, reply = await receive(reader)
            if request_id != 2:
                raise RuntimeError("Unexpected RCON command response")
            return reply
        finally:
            writer.close()


def rounded(number):
    return round(number, 2)


def parse_decimal(value):
    return float(value.replace(",", "."))


def stats(values):
    if not values:
        return None
    ordered = sorted(values)
    return {f"p{p}": rounded(ordered[math.ceil(len(ordered) * p / 100) - 1]) for p in (50, 95, 99)} | {
        "max": rounded(ordered[-1]), "samples": len(ordered),
    }


async def local_command(*args):
    child = await asyncio.create_subprocess_exec(*args, stdout=asyncio.subprocess.PIPE,
                                                 stderr=asyncio.subprocess.DEVNULL)
    try:
        async with asyncio.timeout(4):
            output, _ = await child.communicate()
    except TimeoutError:
        child.kill()
        await child.wait()
        return ""
    return output.decode(errors="replace") if child.returncode == 0 else ""


async def process_memory():
    if os.name != "nt":
        return {"error": "Process memory sampling currently requires Windows"}
    try:
        sockets = await local_command("netstat", "-ano", "-p", "tcp")
        for line in sockets.splitlines():
            fields = line.split()
            if len(fields) == 5 and fields[1:3] == [f"{HOST}:{GAME_PORT}", "0.0.0.0:0"]:
                pid = int(fields[-1])
                break
        else:
            return {"error": "No OS listener PID for the fixture"}
        rss = await local_command("powershell", "-NoProfile", "-NonInteractive", "-Command",
                                  f"(Get-Process -Id {pid}).WorkingSet64")
        result = {"process_id": pid}
        if rss.strip().isdecimal():
            result["working_set_mib"] = rounded(int(rss.strip()) / 1024**2)
        if shutil.which("jstat"):
            gc = (await local_command("jstat", "-gc", str(pid))).splitlines()
            if len(gc) >= 2:
                counters = dict(zip(gc[0].split(), gc[-1].split()))
                used, capacity = ("S0U", "S1U", "EU", "OU"), ("S0C", "S1C", "EC", "OC")
                if all(key in counters and counters[key] != "-" for key in (*used, *capacity)):
                    result["heap_used_mib"] = rounded(sum(parse_decimal(counters[key]) for key in used) / 1024)
                    result["heap_capacity_mib"] = rounded(sum(parse_decimal(counters[key]) for key in capacity) / 1024)
        return result
    except (OSError, ValueError):
        return {"error": "Process memory sampling failed"}


async def metrics(password, label):
    result = {"phase": label}
    for command in ("tps", "mspt"):
        started = time.monotonic()
        try:
            result[command] = await rcon(password, command)
            result[f"{command}_rcon_ms"] = rounded((time.monotonic() - started) * 1000)
        except (OSError, EOFError, RuntimeError) as error:
            result[f"{command}_error"] = str(error) or type(error).__name__
    tps = re.search(r"TPS from last 1m, 5m, 15m:\s*\*?([\d.]+),\s*\*?([\d.]+),\s*\*?([\d.]+)",
                    result.get("tps", ""))
    if tps:
        result["tps_displayed"] = dict(zip(("1m", "5m", "15m"), map(float, tps.groups())))
    sample = r"(\d+(?:[.,]\d+)?)"
    mspt = re.search(r"\s*/\s*".join([sample] * 3), result.get("mspt", ""))
    if mspt:
        result["mspt_first_window"] = dict(zip(("avg", "min", "max"), map(parse_decimal, mspt.groups())))
    result["memory"] = await process_memory()
    return result


@dataclass
class Message:
    label: str
    recipients: set[int]
    subtype: str | None
    sent_at: float = field(default_factory=time.monotonic)
    received: dict = field(default_factory=lambda: defaultdict(list))
    committed_at: float | None = None


class Scenario:
    def __init__(self, password, mode, database, report):
        self.password = password
        self.mode = mode
        self.database = database
        self.report = report
        self.run_id = secrets.token_hex(4)
        self.marker_prefix = f"DML{self.run_id}M"
        self.marker_pattern = re.compile(rb"\b" + self.marker_prefix.encode("ascii") + rb"[0-9]{4}\b")
        self.messages = {}
        self.bots = [Bot(n, self.run_id, self.observe) for n in range(COUNTS[mode])]
        self.everyone = set(range(len(self.bots)))
        self.nearby = self.everyone - {2, 3}
        self.query_ms = []
        self.db_busy = 0

    def observe(self, bot, transport, data, tab):
        if bot.number == 0 and ("DM_READY_" + self.run_id).encode("ascii") in data:
            bot.gate_permission_ready.set()
        for marker in set(self.marker_pattern.findall(data)):
            message = self.messages.get(marker.decode("ascii"))
            if message:
                message.received[bot.number].append((time.monotonic(), transport, tab))

    def emit(self, label, sender, method, subtype, recipients, route="", repeats=()):
        marker = f"{self.marker_prefix}{len(self.messages):04}"
        self.messages[marker] = Message(label, recipients, subtype)
        getattr(self.bots[sender], method)(route + marker)
        for repeat_method, repeat_route in repeats:
            getattr(self.bots[sender], repeat_method)(repeat_route + marker)

    def emit_load(self, sender):
        if sender % 4 == 0:
            self.emit("load_v5_global", sender, "tab_chat", "global", self.everyone, "!")
        elif sender % 4 == 1:
            self.emit("load_native_local", sender, "chat", "local", self.nearby)
        elif sender % 4 == 2:
            self.emit("load_native_global", sender, "chat", "global", self.everyone, "!")
        else:
            self.emit("load_custom_prefix", sender, "chat", "probe_open", self.everyone, "^")

    async def all_ready(self, tasks):
        async with asyncio.timeout(45):
            while True:
                ready = sum(bot.ready.is_set() and not task.done() for bot, task in zip(self.bots, tasks))
                self.report["peak_simultaneous_play_connections"] = max(
                    ready, self.report.get("peak_simultaneous_play_connections", 0))
                if ready == len(self.bots) or all(task.done() or bot.ready.is_set() for bot, task in zip(self.bots, tasks)):
                    return ready
                await asyncio.sleep(0.05)

    async def control(self, command, expected=None):
        reply = await rcon(self.password, command)
        if expected and expected.lower() not in reply.lower():
            raise RuntimeError(f"Fixture command {command.split()[0]} did not confirm {expected!r}: {reply[:200]}")
        return reply

    async def arrange(self):
        await self.control("gamemode creative @a", "creative")
        previous = [bot.teleports for bot in self.bots]
        await self.control(f"execute at {self.bots[0].name} run spreadplayers ~ ~ 2 34 false @a", "spread")
        async with asyncio.timeout(5):
            while any(bot.teleports == before for bot, before in zip(self.bots, previous)):
                await asyncio.sleep(0.05)
        positions = [(bot.x, bot.z) for bot in self.bots]
        separation = min(math.dist(first, second) for first, second in combinations(positions, 2))
        if separation == 0:
            raise RuntimeError("The fixture could not spread bots to separate spawn positions")
        self.report["placement"] = {"game_mode": "creative", "requested_spread_blocks": 2,
                                    "observed_minimum_xz_separation_blocks": rounded(separation)}

        senders = (0, 3)
        readers = (0, 1, 2, 3, 4)
        commands = [f"lp user {self.bots[i].name} permission set dmmessenger.probe.read true" for i in readers]
        commands += [f"lp user {self.bots[i].name} permission set dmmessenger.probe.send true" for i in senders]
        # LuckPerms applies console permissions asynchronously. The channel list
        # and delivery assertions verify the results instead of interpreting notices.
        for command in commands:
            await self.control(command)
            await asyncio.sleep(0.10)
        async with asyncio.timeout(4):
            attempt = 0
            while not self.bots[0].gate_permission_ready.is_set():
                self.bots[0].chat(f"~DM_READY_{self.run_id}_{attempt}")
                attempt += 1
                await asyncio.sleep(0.25)
        remote, other_world = self.bots[2], self.bots[3]
        before_teleport = remote.teleports
        before_respawn = other_world.respawns
        await self.control(f"execute as {remote.name} at @s run tp @s ~200 ~ ~", "teleported")
        await self.control(f"execute in minecraft:the_nether run tp {other_world.name} 8 80 8", "teleported")
        async with asyncio.timeout(5):
            while remote.teleports == before_teleport or other_world.respawns == before_respawn:
                await asyncio.sleep(0.05)
        self.report["geography"] = {"remote_dx_blocks": 200, "other_dimension": "minecraft:the_nether"}
        await self.control(f"mute {self.bots[5].name} 2m fixture")

    def fault_checks(self):
        self.emit("native_local_vanilla", 1, "chat", "local", self.nearby)
        self.emit("native_global_vanilla", 1, "chat", "global", self.everyone, "!")
        self.emit("v5_tab_local", 4, "tab_chat", "local", self.nearby)
        self.emit("custom_open_from_modded", 0, "chat", "probe_open", self.everyone, "^")
        self.emit("custom_open_prefix", 6, "chat", "probe_open", self.everyone, "^")
        self.emit("custom_open_second_vanilla", 7, "chat", "probe_open", self.everyone, "^")
        self.emit("custom_gate_permission_world", 0, "chat", "probe_gate", {0, 1, 2, 4}, "~")
        self.emit("custom_gate_missing_send", 4, "chat", None, set(), "~")
        self.emit("custom_gate_missing_vanilla_send", 6, "chat", None, set(), "~")
        self.emit("custom_world_filter_recipients", 1, "chat", "probe_world", self.everyone - {3}, "%")
        self.emit("custom_world_filter_sender", 3, "chat", None, set(), "%")
        self.emit("muted_native_chat", 5, "chat", None, set())
        self.emit("muted_custom_prefix", 5, "chat", None, set(), "^")
        self.emit("repeat_across_native_v5", 0, "chat", "probe_open", self.everyone,
                  "^", (("chat", "^"), ("tab_chat", "^")))

    async def watch_database(self):
        while True:
            started = time.monotonic()
            try:
                bodies = self.database.execute(
                    "SELECT body FROM channel_messages WHERE id > ? AND body GLOB ?",
                    (self.start_id, self.marker_prefix + "*"),
                ).fetchall()
                now = time.monotonic()
                self.query_ms.append((now - started) * 1000)
                for (marker,) in bodies:
                    message = self.messages.get(marker)
                    if message and message.committed_at is None:
                        message.committed_at = now
            except sqlite3.OperationalError as error:
                if "busy" not in str(error).lower() and "lock" not in str(error).lower():
                    raise
                self.db_busy += 1
            await asyncio.sleep(0.05)

    def assess(self):
        rows = self.database.execute(
            """SELECT body, sub_type, group_concat(viewer_uuid)
               FROM channel_messages LEFT JOIN channel_message_visibility
               ON message_id = channel_messages.id
               WHERE channel_messages.id > ? AND body GLOB ?
               GROUP BY channel_messages.id""",
            (self.start_id, self.marker_prefix + "*"),
        ).fetchall()
        persisted = defaultdict(list)
        for marker, subtype, audience in rows:
            persisted[marker].append((subtype, set(audience.split(",")) if audience else set()))
        deliveries = []
        commits = []
        cases = {}
        failures = []
        for marker, message in self.messages.items():
            bucket = cases.setdefault(message.label, Counter())
            expected = message.recipients
            missed = expected - message.received.keys()
            leaks = message.received.keys() - expected
            duplicates = sum(len(packets) - 1 for packets in message.received.values())
            wrong_transport = sum(
                (transport, tab) != (("v5", "general") if self.bots[number].modded else ("system", None))
                for number, packets in message.received.items() for _, transport, tab in packets
            )
            expected_rows = [] if message.subtype is None else [
                (message.subtype, {self.bots[number].login_uuid for number in expected})
            ]
            bad_rows = persisted[marker] != expected_rows
            bucket.update({"messages": 1, "expected_deliveries": len(expected),
                           "observed_deliveries": sum(len(values) for values in message.received.values()),
                           "missed": len(missed), "leaked": len(leaks), "duplicate": duplicates,
                           "wrong_transport": wrong_transport, "wrong_database_rows": int(bad_rows)})
            if (missed or leaks or duplicates or wrong_transport or bad_rows) and len(failures) < 12:
                failures.append({"scenario": message.label, "marker": marker, "missing_bot_indices": sorted(missed)[:8],
                                 "unexpected_bot_indices": sorted(leaks)[:8], "duplicates": duplicates,
                                 "wrong_transport": wrong_transport,
                                 "expected_db": [(subtype, len(viewers)) for subtype, viewers in expected_rows],
                                 "observed_db": [(subtype, len(viewers)) for subtype, viewers in persisted[marker]]})
            deliveries.extend(1000 * (when - message.sent_at)
                              for number in expected & message.received.keys()
                              for when, _, _ in message.received[number][:1])
            if message.committed_at is not None:
                commits.append(1000 * (message.committed_at - message.sent_at))
        self.report.update({"cases": cases, "failure_examples": failures, "delivery_ms": stats(deliveries),
                            "sqlite_read_ms": stats(self.query_ms), "sqlite_busy": self.db_busy,
                            "sqlite_commit_observed_ms": stats(commits), "sqlite_poll_interval_ms": 50,
                            "messages_sent": len(self.messages), "messages_persisted": len(rows)})
        return not failures

    async def run(self):
        self.report["phase"] = "validate_fixture"
        placeholder_version = COLOR_CODES.sub("", await self.control("version PlaceholderAPI"))
        if not re.search(r"PlaceholderAPI\s+version\s+\S+", placeholder_version, re.IGNORECASE):
            raise RuntimeError("Install and enable PlaceholderAPI on the Paper test fixture before this probe")
        self.report["placeholderapi_version"] = placeholder_version.strip()
        self.start_id = self.database.execute("SELECT coalesce(max(id), 0) FROM channel_messages").fetchone()[0]
        initial_list = ONLINE.search(await self.control("list"))
        if not initial_list or int(initial_list[1]) != 0 or int(initial_list[2]) < len(self.bots):
            raise RuntimeError("Start an empty fixture with capacity for this mode")
        # A 24-block spawn radius keeps all initial players within the stock
        # 100-block local channel while reducing crowding at a single point.
        await self.control("gamerule spawnRadius 24", "24")
        self.report["spawn_radius_blocks"] = 24
        await self.control("difficulty peaceful")
        await self.control("gamerule doMobSpawning false", "false")
        self.report["fixture_difficulty"] = "peaceful"
        self.report["server_metrics"] = [await metrics(self.password, "empty")]
        slots = asyncio.Semaphore(16)
        tasks = [asyncio.create_task(bot.run(slots)) for bot in self.bots]
        db_watcher = None
        metric_task = None
        try:
            self.report["phase"] = "join"
            count = await self.all_ready(tasks)
            if count != len(self.bots):
                raise RuntimeError(f"Only {count} of {len(self.bots)} bots reached play")
            online = ONLINE.search(await self.control("list"))
            self.report["server_reported_online"] = int(online[1]) if online else None
            if self.report["server_reported_online"] != len(self.bots):
                raise RuntimeError("Server player count did not confirm the requested load")
            db_watcher = asyncio.create_task(self.watch_database())
            self.report["phase"] = "arrange_fixtures"
            await self.arrange()
            await asyncio.sleep(5)
            self.report["server_metrics"].append(await metrics(self.password, "connected_idle"))
            self.report["phase"] = "routing_checks"
            self.fault_checks()
            await asyncio.sleep(0.5)
            await self.control(f"unmute {self.bots[5].name}")
            await asyncio.sleep(0.4)
            self.emit("unmuted_native_chat", 5, "chat", "local", self.nearby)

            active = [number for number in sorted(self.nearby) if number > 7]
            if active:
                self.report["phase"] = "chat_load"
                started = time.monotonic()
                interval = 12 / len(active)
                for i, sender in enumerate(active):
                    await asyncio.sleep(interval)
                    self.emit_load(sender)
                    if i == len(active) // 2:
                        metric_task = asyncio.create_task(metrics(self.password, "during_load"))
                self.report["load_seconds"] = rounded(time.monotonic() - started)
                self.report["load_messages"] = len(active)
            if metric_task:
                self.report["server_metrics"].append(await metric_task)
            await asyncio.sleep(2)
            if db_watcher.done():
                db_watcher.result()
            self.report["phase"] = "assess"
            return self.assess() and not any(task.done() for task in tasks) and not any(bot.dead for bot in self.bots)
        finally:
            self.report["joined"] = sum(bot.join_ms is not None for bot in self.bots)
            self.report["v5_welcome"] = sum(bot.modded and bot.join_ms is not None for bot in self.bots)
            self.report["join_ms_after_slot"] = stats([bot.join_ms for bot in self.bots if bot.join_ms is not None])
            self.report["connection_failures"] = [
                {"bot": bot.number, "error": bot.failure} for bot in self.bots if bot.failure is not None
            ][:20]
            self.report["bot_deaths"] = [bot.number for bot in self.bots if bot.dead]
            background = [task for task in (db_watcher, metric_task) if task is not None]
            for task in tasks + background:
                task.cancel()
            await asyncio.gather(*tasks, *background, return_exceptions=True)


async def run_probe(mode, report):
    settings = properties(fixture_path("server.properties"))
    password = fixture_password(settings)
    if settings.get("motd") != MOTD or int(settings.get("max-players", 0)) < COUNTS[mode]:
        raise RuntimeError("Run --prepare with the fixture stopped, then start the test build")
    await identify_fixture()
    db_uri = fixture_path(DB_RELATIVE_PATH).as_uri() + "?mode=ro"
    with closing(sqlite3.connect(db_uri, uri=True, timeout=0.01)) as database:
        scenario = Scenario(password, mode, database, report)
        report["run_id"] = scenario.run_id
        return await scenario.run()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--prepare", action="store_true", help="Configure the stopped disposable stand")
    group.add_argument("--mode", choices=COUNTS, help="Run the selected bounded test")
    args = parser.parse_args()
    report = {"ok": False}
    started = time.monotonic()
    try:
        if args.prepare:
            report.update(prepare_fixture())
            report["ok"] = True
        else:
            report.update({"mode": args.mode, "target_connections": COUNTS[args.mode],
                           "client": "Minecraft 767 headless socket bots", "endpoint": f"{HOST}:{GAME_PORT}"})
            async def bounded():
                async with asyncio.timeout(85):
                    return await run_probe(args.mode, report)
            report["ok"] = asyncio.run(bounded())
    except (OSError, EOFError, RuntimeError, ValueError, sqlite3.Error) as error:
        report["error"] = str(error) or type(error).__name__
    report["elapsed_seconds"] = rounded(time.monotonic() - started)
    json.dump(report, sys.stdout, ensure_ascii=True, indent=2)
    print()
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
