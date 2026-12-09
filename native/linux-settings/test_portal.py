"""Exercise the packaged static helper against a test-only, installed Linux session bus."""
import contextlib
import json
import os
import pathlib
import queue
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
import uuid

HELPER = pathlib.Path(os.environ.get("MAGICDESK_SETTINGS_HELPER",
                                    "app/build/linuxSettings/libmagicdesk_linux_settings.so")).resolve()
TOKEN = "ab" * 32


@contextlib.contextmanager
def preferences(initial=1, *, name_bytes=0):
    name = ("md-appearance-test-" + uuid.uuid4().hex).ljust(name_bytes, "x")
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    server.bind("\0" + name)
    server.listen(4)
    peers = queue.Queue()
    def accept():
        try:
            while True:
                peer, _ = server.accept()
                peer.settimeout(5)
                token = bytearray()
                while len(token) < 64:
                    data = peer.recv(64 - len(token))
                    if not data:
                        break
                    token.extend(data)
                if token != TOKEN.encode():
                    peer.close()
                    continue
                peer.sendall(frame(1, bytes([initial])))
                peers.put(peer)
        except OSError:
            pass
    worker = threading.Thread(target=accept, daemon=True)
    worker.start()
    env = dict(os.environ, MAGICDESK_APPEARANCE_SOCKET=name,
               MAGICDESK_APPEARANCE_TOKEN=TOKEN, WAYLAND_DISPLAY="wayland-test")
    env.pop("DBUS_SESSION_BUS_ADDRESS", None)
    env.pop("GTK_USE_PORTAL", None)
    try:
        yield env, peers
    finally:
        server.shutdown(socket.SHUT_RDWR)
        server.close()
        worker.join()
        while not peers.empty():
            peers.get_nowait().close()


def frame(kind, payload):
    """Both directions: kind, big-endian 16-bit length, payload."""
    return bytes([kind, len(payload) >> 8, len(payload) & 0xff]) + payload


def receive_frame(peer):
    header = peer.recv(3, socket.MSG_WAITALL)
    if len(header) != 3:
        return None
    payload = peer.recv(header[1] << 8 | header[2], socket.MSG_WAITALL)
    return header[0], payload


def notification(payload):
    """Decodes a helper notification frame."""
    at = 0
    def take(count):
        nonlocal at
        value = payload[at:at + count]
        at += count
        return value
    def number(width, signed=False):
        return int.from_bytes(take(width), "big", signed=signed)
    def text(width):
        return take(number(width)).decode()
    result = {"id": number(4), "urgency": number(1), "flags": number(1), "timeout": number(4, True),
              "app": text(2), "summary": text(2), "body": text(2)}
    result["buttons"] = [(text(1), text(1)) for _ in range(number(1))]
    assert at == len(payload), (at, len(payload))
    return result


def action(id, key):
    return frame(2, id.to_bytes(4, "big") + key.encode())


def closed(id, reason):
    return frame(3, id.to_bytes(4, "big") + bytes([reason]))


def tray_item(payload):
    """Decodes a helper tray item frame (native/linux-settings/tray.h)."""
    at = 0
    def take(count):
        nonlocal at
        value = payload[at:at + count]
        at += count
        return value
    def number(width):
        return int.from_bytes(take(width), "big")
    def text(width):
        return take(number(width)).decode()
    result = {"id": number(4), "status": number(1), "flags": number(1), "item": text(1), "title": text(2),
              "tooltip": text(2), "format": number(1)}
    icon = take(number(2))
    if result["format"] == 1:
        result["size"] = (int.from_bytes(icon[0:2], "big"), int.from_bytes(icon[2:4], "big"))
        result["pixel"] = icon[4:8].hex()
        assert len(icon) == 4 + result["size"][0] * result["size"][1] * 4
    else:
        assert result["format"] == 0 and not icon
    assert at == len(payload), (at, len(payload))
    return result


def tray_menu(payload):
    """Decodes a helper tray menu frame into (item, [(id, depth, flags, label)])."""
    item, count, at, entries = int.from_bytes(payload[0:4], "big"), int.from_bytes(payload[4:6], "big"), 6, []
    for _ in range(count):
        label = payload[at + 7:at + 7 + payload[at + 6]].decode()
        entries.append((int.from_bytes(payload[at:at + 4], "big", signed=True), payload[at + 4], payload[at + 5], label))
        at += 7 + payload[at + 6]
    assert at == len(payload), (at, len(payload))
    return item, entries


def tray_action(id, action):
    return frame(5, id.to_bytes(4, "big") + bytes([action]))


# A StatusNotifierItem with a dbusmenu, as KDE and Qt applications export them. It registers
# by its well-known name once the helper's watcher appears, reports the calls it receives and
# follows commands from the test.
TRAY = r"""
import json, os, sys
from gi.repository import Gio, GLib

ITEM = '''<node><interface name='org.kde.StatusNotifierItem'>
<method name='Activate'><arg type='i' direction='in'/><arg type='i' direction='in'/></method>
<method name='SecondaryActivate'><arg type='i' direction='in'/><arg type='i' direction='in'/></method>
<method name='ContextMenu'><arg type='i' direction='in'/><arg type='i' direction='in'/></method>
<method name='Scroll'><arg type='i' direction='in'/><arg type='s' direction='in'/></method>
<signal name='NewTitle'/><signal name='NewStatus'><arg type='s'/></signal>
<property name='Id' type='s' access='read'/><property name='Title' type='s' access='read'/>
<property name='Status' type='s' access='read'/><property name='IconName' type='s' access='read'/>
<property name='IconPixmap' type='a(iiay)' access='read'/>
<property name='ToolTip' type='(sa(iiay)ss)' access='read'/>
<property name='ItemIsMenu' type='b' access='read'/><property name='Menu' type='o' access='read'/>
</interface></node>'''
MENU = '''<node><interface name='com.canonical.dbusmenu'>
<method name='GetLayout'><arg type='i' direction='in'/><arg type='i' direction='in'/><arg type='as' direction='in'/>
<arg type='u' direction='out'/><arg type='(ia{sv}av)' direction='out'/></method>
<method name='Event'><arg type='i' direction='in'/><arg type='s' direction='in'/><arg type='v' direction='in'/>
<arg type='u' direction='in'/></method>
<method name='AboutToShow'><arg type='i' direction='in'/><arg type='b' direction='out'/></method>
<signal name='LayoutUpdated'><arg type='u'/><arg type='i'/></signal>
</interface></node>'''
NAME = "org.kde.StatusNotifierItem-%d-1" % os.getpid()
state = {"Title": "Fixture", "Status": "Active", "quit": "_Quit", "revision": 1}
bus = Gio.bus_get_sync(Gio.BusType.SESSION)
loop = GLib.MainLoop()

def say(value):
    print(json.dumps(value), flush=True)

def pixmap(edge, pixel):
    return (edge, edge, bytes(pixel) * (edge * edge))

pixmaps = GLib.Variant("a(iiay)", [pixmap(16, [0xff, 1, 1, 1]), pixmap(48, [0xff, 0x11, 0x22, 0x33]),
                                  pixmap(256, [0xff, 2, 2, 2])])

def item_property(connection, sender, path, interface, name):
    # GDBus answers Properties.GetAll itself, one property at a time.
    if name == "Id":
        say({"call": "GetAll"})
    values = {"Id": GLib.Variant("s", "md-fixture"), "Title": GLib.Variant("s", state["Title"]),
              "Status": GLib.Variant("s", state["Status"]), "IconName": GLib.Variant("s", "md-missing-icon"),
              "IconPixmap": pixmaps,
              "ToolTip": GLib.Variant("(sa(iiay)ss)", ("", [], "Fixture tip", "Details")),
              "ItemIsMenu": GLib.Variant("b", False), "Menu": GLib.Variant("o", "/MenuBar")}
    return values.get(name)

def call(connection, sender, path, interface, method, parameters, invocation):
    arguments = list(parameters.unpack())
    say({"call": method, "args": arguments})
    if method == "GetLayout":
        s, i, b = (lambda v: GLib.Variant("s", v)), (lambda v: GLib.Variant("i", v)), (lambda v: GLib.Variant("b", v))
        def node(id, properties, children=()):
            return (id, properties, [GLib.Variant("(ia{sv}av)", node(*child)) for child in children])
        children = [
            (1, {"label": s("Show window"), "toggle-type": s("checkmark"), "toggle-state": i(1)}),
            (2, {"type": s("separator")}),
            (3, {"label": s("Status"), "children-display": s("submenu")}, [
                (4, {"label": s("Online"), "toggle-type": s("radio"), "toggle-state": i(1)}),
                (5, {"label": s("_Away"), "toggle-type": s("radio"), "toggle-state": i(0), "enabled": b(False)})]),
            (7, {"label": s("Hidden"), "visible": b(False)}),
            (6, {"label": s(state["quit"])})]
        invocation.return_value(GLib.Variant("(u(ia{sv}av))", (state["revision"], node(0, {}, children))))
    elif method == "AboutToShow":
        invocation.return_value(GLib.Variant("(b)", (False,)))
    else:
        invocation.return_value(None)

# Newer PyGObject names the same registration register_object_with_closures2.
register = getattr(bus, "register_object_with_closures2", None) or bus.register_object
register("/StatusNotifierItem", Gio.DBusNodeInfo.new_for_xml(ITEM).interfaces[0], call, item_property, None)
register("/MenuBar", Gio.DBusNodeInfo.new_for_xml(MENU).interfaces[0], call, None, None)
owner = Gio.bus_own_name_on_connection(bus, NAME, Gio.BusNameOwnerFlags.NONE, None, None)

def registered(connection, result):
    connection.call_finish(result)
    say({"registered": NAME})

# KDE exports an item on a different connection from the one registering it.
registrar = Gio.DBusConnection.new_for_address_sync(os.environ["DBUS_SESSION_BUS_ADDRESS"],
        Gio.DBusConnectionFlags.AUTHENTICATION_CLIENT | Gio.DBusConnectionFlags.MESSAGE_BUS_CONNECTION,
        None, None)
def watcher(connection, name, name_owner):
    registrar.call("org.kde.StatusNotifierWatcher", "/StatusNotifierWatcher", "org.kde.StatusNotifierWatcher",
                    "RegisterStatusNotifierItem", GLib.Variant("(s)", (NAME,)), None, Gio.DBusCallFlags.NONE, 3000,
                    None, registered)

def watcher_gone(connection, name):
    say({"watcher": "gone"})

Gio.bus_watch_name_on_connection(bus, "org.kde.StatusNotifierWatcher", Gio.BusNameWatcherFlags.NONE,
                                 watcher, watcher_gone)

def emit(path, interface, signal, value=None):
    bus.emit_signal(None, path, interface, signal, value)

def command(channel, condition):
    line = sys.stdin.readline()
    if not line:
        loop.quit()
        return False
    order = json.loads(line)
    if "title" in order:
        state["Title"] = order["title"]
        emit("/StatusNotifierItem", "org.kde.StatusNotifierItem", "NewTitle")
    if "status" in order:
        state["Status"] = order["status"]
        emit("/StatusNotifierItem", "org.kde.StatusNotifierItem", "NewStatus", GLib.Variant("(s)", (order["status"],)))
    if "quit" in order:
        state["quit"] = order["quit"]
        state["revision"] += 1
        emit("/MenuBar", "com.canonical.dbusmenu", "LayoutUpdated", GLib.Variant("(ui)", (state["revision"], 0)))
    if order.get("release"):
        Gio.bus_unown_name(owner)
    return True

GLib.io_add_watch(GLib.IOChannel.unix_new(0), GLib.PRIORITY_DEFAULT, GLib.IO_IN | GLib.IO_HUP, command)
loop.run()
"""


def uri_result(request, opened):
    """Host result for an OpenURI request: the helper's 4-byte identifier, then 1 if opened."""
    return frame(4, request + bytes([1 if opened else 0]))


def receive_uri(peer):
    kind, payload = receive_frame(peer)
    assert kind == 5, (kind, payload)
    return payload[:4], payload[4:].decode()


OPEN_URI = r'''
import json, sys
from gi.repository import Gio, GLib
bus = Gio.bus_get_sync(Gio.BusType.SESSION)
responses, waiting = {}, {}
def received(connection, sender, path, interface, member, parameters):
    token = path.rsplit("/", 1)[1]
    responses[token] = parameters.unpack()[0]
    if token in waiting:
        waiting.pop(token).quit()
# Subscribed before any call, as the portal request convention requires.
bus.signal_subscribe("org.freedesktop.portal.Desktop", "org.freedesktop.portal.Request", "Response",
                     None, None, Gio.DBusSignalFlags.NONE, received)
def call(path, interface, method, arguments, signature):
    try:
        reply = bus.call_sync("org.freedesktop.portal.Desktop", path, interface, method,
                              GLib.Variant(signature, arguments) if signature else None,
                              None, Gio.DBusCallFlags.NONE, 3000, None)
        return {"reply": reply.unpack()}
    except GLib.Error as error:
        return {"error": Gio.DBusError.get_remote_error(error) or error.message}
print(json.dumps({"prefix": "/org/freedesktop/portal/desktop/request/"
                  + bus.get_unique_name()[1:].replace(".", "_") + "/"}), flush=True)
for line in sys.stdin:
    args = json.loads(line)
    if args[0] == "open":
        options = {"handle_token": GLib.Variant("s", args[2])} if args[2] else {}
        result = call("/org/freedesktop/portal/desktop", "org.freedesktop.portal.OpenURI", "OpenURI",
                      ("", args[1], options), "(ssa{sv})")
    elif args[0] == "close":
        result = call(args[1], "org.freedesktop.portal.Request", "Close", None, None)
    elif args[0] == "response":
        if args[1] not in responses:
            loop = GLib.MainLoop()
            waiting[args[1]] = loop
            # EVENT_WAIT: the Response signal; expiry reports no response, never a result.
            timer = GLib.timeout_add(5000, loop.quit)
            loop.run()
            waiting.pop(args[1], None)
            if args[1] in responses:
                GLib.source_remove(timer)
        result = {"response": responses.get(args[1])}
    else:
        # Signals that arrived before an earlier awaited Response have already been delivered.
        result = {"response": responses.get(args[1])}
    print(json.dumps(result), flush=True)
'''


CLIENT = r'''
import json, os, subprocess, sys
assert not any(k in os.environ for k in ["MAGICDESK_APPEARANCE_TOKEN", "MAGICDESK_APPEARANCE_SOCKET"])
print(json.dumps({"portal": os.environ.get("GTK_USE_PORTAL")}), flush=True)
for line in sys.stdin:
    args=json.loads(line)
    p=subprocess.run(["gdbus", "call", "--session", "--dest", "org.freedesktop.portal.Desktop",
        "--object-path", "/org/freedesktop/portal/desktop", "--timeout", "3", "--method", *args],
        text=True,capture_output=True,timeout=5)
    print(json.dumps({"code":p.returncode,"out":p.stdout,"err":p.stderr}),flush=True)
'''


NOTIFICATIONS = r'''
import json, queue, subprocess, sys, threading
monitor = subprocess.Popen(["gdbus", "monitor", "--session", "--dest", "org.freedesktop.Notifications"],
                           stdout=subprocess.PIPE, text=True)
signals = queue.Queue()
threading.Thread(target=lambda: [signals.put(line.strip()) for line in monitor.stdout], daemon=True).start()
def await_signal(text):
    while True:
        try:
            line = signals.get(timeout=5)
        except queue.Empty:
            return None
        if text in line:
            return line
# The owner line follows the monitor's match rule on its connection, so no signal is missed.
print(json.dumps({"ready": await_signal("is owned by")}), flush=True)
for line in sys.stdin:
    args = json.loads(line)
    if args[0] == "signal":
        print(json.dumps({"signal": await_signal(args[1])}), flush=True)
        continue
    p = subprocess.run(["gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications",
        "--object-path", "/org/freedesktop/Notifications", "--timeout", "3", "--method", args[0], "--", *args[1:]],
        text=True, capture_output=True, timeout=5)
    print(json.dumps({"code": p.returncode, "out": p.stdout, "err": p.stderr}), flush=True)
monitor.terminate()
'''


LARGE_NOTIFICATION = r"""
import json, sys
from gi.repository import Gio, GLib
bus = Gio.bus_get_sync(Gio.BusType.SESSION)
def notify(summary, hints):
    reply = bus.call_sync("org.freedesktop.Notifications", "/org/freedesktop/Notifications",
                          "org.freedesktop.Notifications", "Notify",
                          GLib.Variant("(susssasa{sv}i)", ("Photos", 0, "", summary, "", [], hints, -1)),
                          None, Gio.DBusCallFlags.NONE, 3000, None)
    return reply.unpack()[0]
# EVENT_WAIT: the helper's notification server; the test fails if it never appears.
for line in sys.stdin:
    if line.strip() == "image":
        image = GLib.Variant("(iiibiiay)", (256, 256, 1024, True, 8, 4, bytes(256 * 256 * 4)))
        print(json.dumps({"id": notify("With image", {"image-data": image})}), flush=True)
    else:
        print(json.dumps({"id": notify("Plain", {})}), flush=True)
"""

def read_fixture_lines(stream, lines):
    try:
        for line in stream:
            lines.put(line)
    finally:
        lines.put(None)


class PortalTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not HELPER.is_file() or not shutil.which("gdbus") or not shutil.which("dbus-run-session"):
            raise RuntimeError("Build the helper and install gdbus/dbus-run-session for these tests")

    def read(self, process):
        # EVENT_WAIT: fixture response; timeout fails the test, never substitutes success.
        try:
            line = process.lines.get(timeout=8)
        except queue.Empty:
            self.fail("fixture response timeout")
        self.assertIsNotNone(line, "fixture exited before sending a response")
        return json.loads(line)

    @contextlib.contextmanager
    def running(self, env, client=CLIENT, *, stop_services=False):
        p = subprocess.Popen([str(HELPER), "--", sys.executable, "-u", "-c", client],
                             env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                             stderr=subprocess.PIPE, text=True, start_new_session=True)
        p.lines = queue.Queue()
        reader = threading.Thread(target=read_fixture_lines, args=(p.stdout, p.lines), daemon=True)
        reader.start()
        try:
            yield p
        finally:
            p.stdin.close()
            try:
                p.wait(timeout=8)
            except subprocess.TimeoutExpired:
                os.killpg(p.pid, signal.SIGKILL)
                p.wait()
            if stop_services:
                # D-Bus activation may leave a KDE service alive on the fixture's private bus.
                with contextlib.suppress(ProcessLookupError):
                    os.killpg(p.pid, signal.SIGTERM)
            reader.join(timeout=8)
            self.assertFalse(reader.is_alive(), "fixture stdout did not close")
            errors = p.stderr.read()
            p.stdout.close()
            p.stderr.close()
            self.assertEqual(0, p.returncode, errors)

    def call(self, p, method, *args):
        p.stdin.write(json.dumps([method, *args]) + "\n")
        p.stdin.flush()
        return self.read(p)

    def test_two_responses_from_one_write(self):
        client = "import sys; sys.stdout.write('1\\n2\\n'); sys.stdout.flush(); sys.stdin.read()"
        with preferences() as (env, _), self.running(env, client) as p:
            self.assertEqual(1, self.read(p))
            self.assertEqual(2, self.read(p))

    def test_settings_protocol_live_change_and_lifetime(self):
        with preferences(name_bytes=107) as (env, peers), self.running(env) as p:
            self.assertEqual({"portal": None}, self.read(p))
            peer = peers.get(timeout=5)
            try:
                one = self.call(p, "org.freedesktop.portal.Settings.ReadOne", "org.freedesktop.appearance", "color-scheme")
                self.assertEqual(0, one["code"], one)
                self.assertIn("<uint32 1>", one["out"])
                old = self.call(p, "org.freedesktop.portal.Settings.Read", "org.freedesktop.appearance", "color-scheme")
                self.assertIn("<<uint32 1>>", old["out"])
                all_settings = self.call(p, "org.freedesktop.portal.Settings.ReadAll", "[]")
                self.assertIn("Adwaita-dark", all_settings["out"])
                self.assertIn("text-scaling-factor", all_settings["out"])
                other = self.call(p, "org.freedesktop.portal.Settings.ReadAll", "['unknown.*']")
                self.assertNotIn("color-scheme", other["out"])
                error = self.call(p, "org.freedesktop.DBus.Properties.Get", "org.freedesktop.portal.FileChooser", "version")
                self.assertNotEqual(0, error["code"])
                self.assertIn("UnknownProperty", error["err"])
                version = self.call(p, "org.freedesktop.DBus.Properties.Get", "org.freedesktop.portal.OpenURI", "version")
                self.assertIn("<uint32 1>", version["out"])
                peer.sendall(frame(1, bytes([2])))
                updated = self.call(p, "org.freedesktop.portal.Settings.ReadAll", "[]")
                self.assertIn("<uint32 2>", updated["out"])
                self.assertNotIn("Adwaita-dark", updated["out"])
            finally:
                peer.close()

    def test_open_uri_reports_the_host_dispatch_result(self):
        with preferences() as (env, peers), self.running(env, OPEN_URI) as p:
            prefix = self.read(p)["prefix"]
            peer = peers.get(timeout=5)
            try:
                opened = self.call(p, "open", "https://example.org/a?b=1#c", "accepted")
                self.assertEqual({"reply": [prefix + "accepted"]}, opened)
                request, uri = receive_uri(peer)
                self.assertEqual("https://example.org/a?b=1#c", uri)
                peer.sendall(uri_result(request, True))
                self.assertEqual({"response": 0}, self.call(p, "response", "accepted"))

                declined = self.call(p, "open", "mailto:someone@example.org", "declined")
                self.assertEqual({"reply": [prefix + "declined"]}, declined)
                request, uri = receive_uri(peer)
                self.assertEqual("mailto:someone@example.org", uri)
                peer.sendall(uri_result(request, False))
                self.assertEqual({"response": 2}, self.call(p, "response", "declined"))
                # The request ended with its Response; a repeated result is ignored.
                peer.sendall(uri_result(request, True))

                for refused in ("file:///etc/passwd", "javascript:alert(1)", "https://exa mple.org",
                                "https://user@example.org/", "https:///path", "https://:443/", "x" * 9000):
                    with self.subTest(refused=refused[:40]):
                        result = self.call(p, "open", refused, "refused")
                        self.assertEqual({"error": "org.freedesktop.portal.Error.NotAllowed"}, result)
                invalid = self.call(p, "open", "https://example.org", "not-a-token")
                self.assertEqual({"error": "org.freedesktop.portal.Error.InvalidArgument"}, invalid)

                # Without a handle_token the helper names the request; refused calls sent no frame.
                generated = self.call(p, "open", "HTTP://example.org:8080/", "")
                request, uri = receive_uri(peer)
                self.assertEqual("HTTP://example.org:8080/", uri)
                token = "magicdesk%d" % int.from_bytes(request, "big")
                self.assertEqual({"reply": [prefix + token]}, generated)
                peer.sendall(uri_result(request, True))
                self.assertEqual({"response": 0}, self.call(p, "response", token))

                # A closed request receives no Response, even when Android later opens it.
                closing = self.call(p, "open", "https://example.org/closed", "closed")
                request, _ = receive_uri(peer)
                self.assertEqual({"reply": []}, self.call(p, "close", closing["reply"][0]))
                self.assertIn("error", self.call(p, "close", closing["reply"][0]))
                peer.sendall(uri_result(request, True))
                self.call(p, "open", "https://example.org/after", "after")
                request, _ = receive_uri(peer)
                peer.sendall(uri_result(request, True))
                self.assertEqual({"response": 0}, self.call(p, "response", "after"))
                self.assertEqual({"response": None}, self.call(p, "peek", "closed"))
            finally:
                peer.close()

    def test_open_uri_fails_when_the_host_cannot_answer(self):
        with preferences() as (env, peers), self.running(env, OPEN_URI) as p:
            prefix = self.read(p)["prefix"]
            peer = peers.get(timeout=5)
            try:
                tokens = ["pending%d" % number for number in range(16)]
                for token in tokens:
                    self.assertEqual({"reply": [prefix + token]}, self.call(p, "open", "https://example.org/", token))
                    receive_uri(peer)
                # Pending requests are bounded; a further request fails without reaching the host.
                self.assertEqual({"error": "org.freedesktop.portal.Error.Failed"},
                                 self.call(p, "open", "https://example.org/", "excess"))
                # The host received the requests but ends without answering them.
                peer.close()
                for token in tokens:
                    self.assertEqual({"response": 2}, self.call(p, "response", token))
            finally:
                peer.close()

    def test_open_uri_fails_when_the_host_does_not_receive_it(self):
        with preferences() as (env, peers), self.running(env, OPEN_URI) as p:
            self.read(p)
            peer = peers.get(timeout=5)
            try:
                # The host stops receiving; the helper's frame write fails and the call reports it.
                peer.shutdown(socket.SHUT_RD)
                self.assertEqual({"error": "org.freedesktop.portal.Error.Failed"},
                                 self.call(p, "open", "https://example.org/", "unsent"))
                self.assertEqual({"response": None}, self.call(p, "peek", "unsent"))
            finally:
                peer.close()

    def test_notifications_reach_the_host_and_return_actions(self):
        with preferences() as (env, peers), self.running(env, NOTIFICATIONS) as p:
            self.assertIn("org.freedesktop.Notifications", self.read(p)["ready"])
            peer = peers.get(timeout=5)
            try:
                capabilities = self.call(p, "org.freedesktop.Notifications.GetCapabilities")
                self.assertEqual(0, capabilities["code"], capabilities)
                self.assertIn("'actions'", capabilities["out"])
                self.assertNotIn("body-markup", capabilities["out"])
                information = self.call(p, "org.freedesktop.Notifications.GetServerInformation")
                self.assertIn("('MagicDesk', 'MagicDesk', '1', '1.2')", information["out"])
                sent = self.call(p, "org.freedesktop.Notifications.Notify", "'Mail'", "0", "'mail-icon'",
                                 "'New message'", "'Body \u00e9'",
                                 "['read', 'Mark read', 'default', 'Open', '', 'Empty', 'x', '', 'a', 'A', 'b', 'B', 'c', 'C']",
                                 "{'urgency': <byte 2>, 'resident': <true>, 'suppress-sound': <false>}", "5000")
                self.assertEqual(0, sent["code"], sent)
                self.assertIn("(uint32 1,)", sent["out"])
                kind, payload = receive_frame(peer)
                self.assertEqual(2, kind)
                # "default" is the notification itself; empty actions are skipped; three buttons remain.
                self.assertEqual({"id": 1, "urgency": 2, "flags": 3, "timeout": 5000, "app": "Mail",
                                  "summary": "New message", "body": "Body \u00e9",
                                  "buttons": [("read", "Mark read"), ("a", "A"), ("b", "B")]}, notification(payload))

                peer.sendall(action(1, "read"))
                self.assertIn("ActionInvoked (uint32 1, 'read')", self.call(p, "signal", "ActionInvoked")["signal"])
                peer.sendall(closed(1, 2))
                self.assertIn("NotificationClosed (uint32 1, uint32 2)",
                              self.call(p, "signal", "NotificationClosed")["signal"])

                replaced = self.call(p, "org.freedesktop.Notifications.Notify", "'Mail'", "1", "''", "'Updated'",
                                     "''", "[]", "{'suppress-sound': <true>, 'urgency': <byte 7>}", "-1")
                self.assertIn("(uint32 1,)", replaced["out"], replaced)
                self.assertEqual({"id": 1, "urgency": 1, "flags": 4, "timeout": -1, "app": "Mail",
                                  "summary": "Updated", "body": "", "buttons": []},
                                 notification(receive_frame(peer)[1]))
                long = self.call(p, "org.freedesktop.Notifications.Notify", "'" + "a" * 200 + "'", "0", "''",
                                 "'a" + "\u00e9" * 600 + "'", "'" + "x" * 5000 + "'", "[]", "{}", "0")
                self.assertIn("(uint32 2,)", long["out"])
                truncated = notification(receive_frame(peer)[1])
                # Byte 1024 of the summary is inside a character, which is omitted rather than split.
                self.assertEqual(("a" * 128, "a" + "\u00e9" * 511, "x" * 4096),
                                 (truncated["app"], truncated["summary"], truncated["body"]))

                closing = self.call(p, "org.freedesktop.Notifications.CloseNotification", "2")
                self.assertEqual(0, closing["code"], closing)
                self.assertEqual((3, (2).to_bytes(4, "big")), receive_frame(peer))
                self.assertIn("NotificationClosed (uint32 2, uint32 3)",
                              self.call(p, "signal", "NotificationClosed")["signal"])
                invalid = self.call(p, "org.freedesktop.Notifications.Notify", "'Mail'", "0")
                self.assertNotEqual(0, invalid["code"])
                unknown = self.call(p, "org.freedesktop.Notifications.Inhibit")
                self.assertIn("UnknownMethod", unknown["err"])

                # A malformed host frame ends the worker and releases its names. Calling the name
                # now could activate a notification server installed in the Linux environment.
                peer.sendall(frame(9, b""))
                self.assertIsNone(receive_frame(peer))
                self.assertIsNotNone(self.call(p, "signal", "does not have an owner")["signal"])
            finally:
                peer.close()

    def tray_frame(self, peer, kind):
        received = receive_frame(peer)
        self.assertIsNotNone(received, "helper closed its connection")
        self.assertEqual(kind, received[0], received)
        return received[1]

    def command(self, p, order):
        p.stdin.write((order if isinstance(order, str) else json.dumps(order)) + "\n")
        p.stdin.flush()

    def test_tray_items_reach_the_host_and_return_actions(self):
        with preferences() as (env, peers), self.running(env, TRAY) as p:
            # Replies to the registrar and requests to the item are on independent connections.
            first, second = self.read(p), self.read(p)
            self.assertEqual("GetAll", (first | second)["call"])
            name = (first | second)["registered"]
            peer = peers.get(timeout=5)
            try:
                item = tray_item(self.tray_frame(peer, 6))
                identifier = item.pop("id")
                # The smallest pixmap of at least 32 pixels; ItemIsMenu is false and a menu is exported.
                # The reply carries all pixmaps in one message larger than 256 KiB.
                self.assertEqual({"status": 1, "flags": 2, "item": "md-fixture", "title": "Fixture",
                                  "tooltip": "Fixture tip\nDetails", "format": 1, "size": (48, 48),
                                  "pixel": "ff112233"}, item)
                self.assertEqual("GetLayout", self.read(p)["call"])
                self.assertEqual((identifier, [(1, 0, 1 | 4 | 16, "Show window"), (2, 0, 2, ""),
                                               (3, 0, 1 | 32, "Status"), (4, 1, 1 | 8 | 16, "Online"),
                                               (5, 1, 8, "Away"), (6, 0, 1, "Quit")]),
                                 tray_menu(self.tray_frame(peer, 8)))

                peer.sendall(tray_action(identifier, 1))
                self.assertEqual({"call": "Activate", "args": [0, 0]}, self.read(p))
                # Actions for unknown icons reach nobody.
                peer.sendall(tray_action(identifier + 1, 1))
                peer.sendall(tray_action(identifier, 4))
                self.assertEqual({"call": "Scroll", "args": [120, "vertical"]}, self.read(p))
                peer.sendall(tray_action(identifier, 5))
                self.assertEqual({"call": "Scroll", "args": [-120, "vertical"]}, self.read(p))
                peer.sendall(tray_action(identifier, 2))
                self.assertEqual("SecondaryActivate", self.read(p)["call"])
                peer.sendall(tray_action(identifier, 3))
                self.assertEqual("ContextMenu", self.read(p)["call"])

                # Showing the menu lets the application fill it, then reads it again.
                peer.sendall(frame(6, identifier.to_bytes(4, "big")))
                self.assertEqual({"call": "AboutToShow", "args": [0]}, self.read(p))
                self.assertEqual("GetLayout", self.read(p)["call"])
                self.assertEqual(identifier, tray_menu(self.tray_frame(peer, 8))[0])
                peer.sendall(frame(7, identifier.to_bytes(4, "big") + (6).to_bytes(4, "big")))
                self.assertEqual({"call": "Event", "args": [6, "clicked", 0, 0]}, self.read(p))

                self.command(p, {"title": "Renamed"})
                self.assertEqual("GetAll", self.read(p)["call"])
                self.assertEqual("Renamed", tray_item(self.tray_frame(peer, 6))["title"])
                self.command(p, {"status": "Passive"})
                self.assertEqual("GetAll", self.read(p)["call"])
                self.assertEqual(0, tray_item(self.tray_frame(peer, 6))["status"])
                self.command(p, {"quit": "E_xit"})
                self.assertEqual("GetLayout", self.read(p)["call"])
                self.assertEqual((6, 0, 1, "Exit"), tray_menu(self.tray_frame(peer, 8))[1][-1])

                # Releasing the item's name removes its icon.
                self.command(p, {"release": True})
                self.assertEqual((7, identifier.to_bytes(4, "big")), receive_frame(peer))

                # A malformed tray action ends the worker and releases the watcher.
                peer.sendall(tray_action(identifier, 6))
                self.assertIsNone(receive_frame(peer))
                self.assertEqual({"watcher": "gone"}, self.read(p))
                self.assertTrue(name.startswith("org.kde.StatusNotifierItem-"))
            finally:
                peer.close()

    @unittest.skipUnless(all(shutil.which(p) for p in ("kwalletmanager5", "kwriteconfig6", "dbus-monitor")),
                         "optional KDE tray application is not installed")
    def test_real_kde_tray_command_and_exit(self):
        client = r'''
import json, subprocess, sys
def say(s): print(json.dumps(s), flush=True)
with subprocess.Popen(["dbus-monitor", "--session", "type='method_call',member='closeAllWallets'"],
                      stdout=subprocess.PIPE, text=True) as monitor:
    try:
        assert monitor.stdout.readline()
        with subprocess.Popen(["kwalletmanager5"]) as app:
            try:
                for line in monitor.stdout:
                    if "member=closeAllWallets" in line:
                        say("action delivered")
                        break
                else: raise RuntimeError("D-Bus monitor ended")
            finally:
                app.terminate()
        say("application closed")
        input()  # Keep the bus alive until the host observes removal.
    finally: monitor.terminate()
'''
        with tempfile.TemporaryDirectory() as home, preferences() as (env, peers):
            env.update(HOME=home, XDG_CONFIG_HOME=home, XDG_DATA_HOME=home, XDG_RUNTIME_DIR=home,
                       QT_QPA_PLATFORM="offscreen", LANG="C", LC_ALL="C")
            subprocess.run(["kwriteconfig6", "--file", "kwalletrc", "--group", "Wallet",
                            "--key", "Launch Manager", "true"], env=env, check=True)
            with self.running(env, client, stop_services=True) as p, peers.get(timeout=5) as peer:
                item = tray_item(self.tray_frame(peer, 6))
                self.assertTrue(item["title"])
                ident, rows = tray_menu(self.tray_frame(peer, 8))
                self.assertEqual(item["id"], ident)
                action = next(i for i, _, _, label in rows if label == "Close All Wallets")
                peer.sendall(frame(7, ident.to_bytes(4, "big") + action.to_bytes(4, "big", signed=True)))
                self.assertEqual("action delivered", self.read(p))
                self.assertEqual("application closed", self.read(p))
                while True:
                    kind, payload = receive_frame(peer)
                    if kind == 7:
                        self.assertEqual(ident, int.from_bytes(payload, "big"))
                        break
                p.stdin.write("\n")
                p.stdin.flush()

    def test_large_messages_do_not_end_the_worker(self):
        with preferences() as (env, peers), self.running(env, LARGE_NOTIFICATION) as p:
            peer = peers.get(timeout=5)
            try:
                # Images are not shown, but a message above 256 KiB must not disconnect the worker.
                for number, order, summary in [(1, "image", "With image"), (2, "plain", "Plain")]:
                    p.stdin.write(order + "\n")
                    p.stdin.flush()
                    self.assertEqual({"id": number}, self.read(p))
                    kind, payload = receive_frame(peer)
                    self.assertEqual(2, kind)
                    self.assertEqual(summary, notification(payload)["summary"])
            finally:
                peer.close()

    def test_absent_bus_runner_falls_back_without_publishing_secrets(self):
        with preferences() as (env, _):
            env["PATH"] = "/unavailable"
            p = subprocess.run([str(HELPER), "--", sys.executable, "-c",
                                "import os;assert 'MAGICDESK_APPEARANCE_TOKEN' not in os.environ"],
                               env=env, capture_output=True, timeout=8)
            self.assertEqual(0, p.returncode, p.stderr)
            self.assertIn(b"no session bus", p.stderr)

    def test_stalled_provider_cannot_prevent_application_launch(self):
        with preferences() as (env, _), socket.socket(socket.AF_UNIX) as bus:
            address = "md-stalled-bus-" + uuid.uuid4().hex
            bus.bind("\0" + address)
            bus.listen(1)
            bus.settimeout(5)
            env["DBUS_SESSION_BUS_ADDRESS"] = "unix:abstract=" + address
            launcher = ("import os,signal,sys;signal.signal(signal.SIGTERM,signal.SIG_IGN);"
                        "os.execv(sys.argv[1],sys.argv[1:])")
            with subprocess.Popen([sys.executable, "-c", launcher, str(HELPER), "--",
                                   sys.executable, "-c", "print('launched')"],
                                  env=env, start_new_session=True, stdout=subprocess.PIPE) as p:
                try:
                    connection, _ = bus.accept()
                    with connection:
                        self.assertEqual(b"launched\n", p.communicate(timeout=9)[0])
                        self.assertEqual(0, p.returncode)
                        connection.settimeout(1)
                        while connection.recv(4096):
                            pass  # Drain the authentication request up to worker EOF.
                finally:
                    if p.poll() is None:
                        os.killpg(p.pid, signal.SIGKILL)
                        p.wait()

    def test_application_portal_policy_is_never_overridden(self):
        for policy in ("0", "1"):
            with preferences() as (env, _):
                env["GTK_USE_PORTAL"] = policy
                with self.running(env) as p:
                    self.assertEqual({"portal": policy}, self.read(p))

    def test_existing_provider_is_not_replaced(self):
        with preferences(1) as (first, _), preferences(2) as (second, _):
            command = r'''
import json,os,subprocess,sys
env=json.loads(sys.argv[1]);env["DBUS_SESSION_BUS_ADDRESS"]=os.environ["DBUS_SESSION_BUS_ADDRESS"]
p=subprocess.run([sys.argv[2],"--","gdbus","call","--session","--dest","org.freedesktop.portal.Desktop",
 "--object-path","/org/freedesktop/portal/desktop","--timeout","3","--method",
 "org.freedesktop.portal.Settings.ReadOne","org.freedesktop.appearance","color-scheme"],
 env=env,capture_output=True,text=True,timeout=8)
assert p.returncode==0,(p.stdout,p.stderr)
assert "<uint32 1>" in p.stdout,p.stdout
'''
            result = subprocess.run([str(HELPER), "--", sys.executable, "-c", command, json.dumps(second), str(HELPER)],
                                    env=first, capture_output=True, text=True, timeout=12)
            self.assertEqual(0, result.returncode, result.stderr)

    def test_each_name_is_independent_before_start_and_after_takeover(self):
        command = r'''
import ctypes, ctypes.util, subprocess, sys
dbus = ctypes.CDLL(ctypes.util.find_library("dbus-1") or "libdbus-1.so.3")
dbus.dbus_bus_get.restype = ctypes.c_void_p
dbus.dbus_bus_get.argtypes = [ctypes.c_int, ctypes.c_void_p]
dbus.dbus_bus_request_name.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_uint, ctypes.c_void_p]
dbus.dbus_bus_get_unique_name.restype = ctypes.c_char_p
dbus.dbus_bus_get_unique_name.argtypes = [ctypes.c_void_p]
bus = dbus.dbus_bus_get(0, None)
helper, name, timing = sys.argv[1:]
assert bus
def claim():
    assert dbus.dbus_bus_request_name(bus, name.encode(), 6, None) == 1
def call(dest, path, method, *args):
    return subprocess.check_output(["gdbus", "call", "--session", "--timeout", "3", "--dest", dest,
          "--object-path", path, "--method", method, *args], text=True, timeout=6)
if timing == "before": claim()
with subprocess.Popen([helper, "--", sys.executable, "-c", "print('ready',flush=True);input()"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as app:
    try:
        assert app.stdout.readline().strip() == "ready"
        if timing == "after": claim()
        assert dbus.dbus_bus_get_unique_name(bus).decode() in call("org.freedesktop.DBus",
                "/org/freedesktop/DBus", "org.freedesktop.DBus.GetNameOwner", name)
        if name == "org.freedesktop.Notifications":
            assert "<uint32 1>" in call("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
                    "org.freedesktop.portal.Settings.ReadOne", "org.freedesktop.appearance", "color-scheme")
        else:
            assert "MagicDesk" in call("org.freedesktop.Notifications", "/org/freedesktop/Notifications",
                    "org.freedesktop.Notifications.GetServerInformation")
    finally:
        app.communicate("\\n", timeout=5)
'''
        for timing in ("before", "after"):
            for name in ("org.freedesktop.Notifications", "org.freedesktop.portal.Desktop", "org.kde.StatusNotifierWatcher"):
                with self.subTest(name=name, timing=timing), preferences() as (env, peers):
                    run = subprocess.run(["dbus-run-session", "--", sys.executable, "-c", command,
                                          str(HELPER), name, timing], env=env, capture_output=True, text=True, timeout=20)
                    self.assertEqual(0, run.returncode, run.stderr)
                    with peers.get(timeout=5) as peer:
                        if timing == "after" and name == "org.freedesktop.Notifications":
                            self.assertEqual((4, b""), receive_frame(peer))
                        self.assertIsNone(receive_frame(peer))

    def test_build_excludes_bus_daemon_and_cli_tools(self):
        build = HELPER.parent
        options = json.loads((build / "dbus-prefix/src/dbus-build/meson-info/intro-buildoptions.json").read_text())
        options = {item["name"]: item["value"] for item in options}
        self.assertFalse(options["message_bus"])
        self.assertFalse(options["tools"])
        targets = json.loads((build / "dbus-prefix/src/dbus-build/meson-info/intro-targets.json").read_text())
        self.assertNotIn("dbus-daemon", [item["name"] for item in targets])
        self.assertFalse(any("/test/" in item["defined_in"].replace("\\", "/") for item in targets))
        self.assertFalse((build / "prefix/bin").exists())


if __name__ == "__main__":
    unittest.main()
