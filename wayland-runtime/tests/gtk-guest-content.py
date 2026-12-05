#!/usr/bin/env python3
"""GTK peer for Android IME, clipboard and file-drag checks in a selected Linux guest."""
import os
import hashlib
import pathlib
import tempfile
import sys
import stat
import gi

gi.require_version("Gtk", "3.0")
gi.require_version("Gdk", "3.0")
from gi.repository import Gdk, GLib, Gtk


def file_receipt(uri):
    path, host = GLib.filename_from_uri(uri)
    if host and host.lower() != 'localhost':
        raise ValueError("Not a local file URI")
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NONBLOCK), 'rb') as stream:
        if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
            raise ValueError("Not a regular file")
        size, digest = 0, hashlib.sha256()
        while block := stream.read(65536):
            size += len(block)
            digest.update(block)
    return f"FILE:{size}:{digest.hexdigest()}"

if len(sys.argv) == 3 and sys.argv[1] == '--file-receipt':
    try:
        print(file_receipt(sys.argv[2]))
    except (GLib.Error, OSError, ValueError) as error:
        sys.exit(str(error))
    sys.exit(0)

window = Gtk.Window(title="Wayland guest exchange")
window.set_default_size(700, 500)
if "--window-controls" in sys.argv:
    header = Gtk.HeaderBar(title="GTK window controls", show_close_button=True)
    header.set_decoration_layout(":maximize,close")
    resize = Gtk.Button(label="Resize")
    resize.connect("button-press-event", lambda _button, event: (
        window.begin_resize_drag(Gdk.WindowEdge.SOUTH_EAST, event.button,
                                 int(event.x_root), int(event.y_root), event.time), True)[1])
    header.pack_start(resize)
    window.set_titlebar(header)
window.connect("destroy", Gtk.main_quit)
body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12, margin=24)
window.add(body)
status = Gtk.Label(label=f"Guest UID {os.getuid()}")
body.pack_start(status, False, False, 0)


def report(message):
    status.set_text(message)
    print(message, flush=True)


for purpose, label in [(Gtk.InputPurpose.FREE_FORM, "Text"),
                       (Gtk.InputPurpose.EMAIL, "Email"), (Gtk.InputPurpose.PIN, "PIN")]:
    field = Gtk.Entry(placeholder_text=label)
    field.set_input_purpose(purpose)
    if purpose == Gtk.InputPurpose.PIN:
        field.set_visibility(False)
    field.connect("changed", lambda entry: print("edited", entry.get_input_purpose(), len(entry.get_text()), flush=True))
    body.pack_start(field, False, False, 0)

clipboard = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
copy = Gtk.Button(label="Copy guest text")
copy.connect("clicked", lambda _: clipboard.set_text("Wayland guest transfer \u03b1\u03b2", -1))
body.pack_start(copy, False, False, 0)
paste = Gtk.Button(label="Read clipboard")
paste.connect("clicked", lambda _: clipboard.request_text(lambda _clip, text, _data: report("Clipboard: " + str(text)), None))
body.pack_start(paste, False, False, 0)

export_dir = tempfile.TemporaryDirectory(prefix="magicdesk-export-")
export = pathlib.Path(export_dir.name) / "guest.txt"
export.write_text("Guest file transfer\n", encoding="utf-8")
source = Gtk.Button(label="Drag guest file")
target = Gtk.TargetEntry.new("text/uri-list", 0, 0)
source.drag_source_set(Gdk.ModifierType.BUTTON1_MASK, [target], Gdk.DragAction.COPY)
source.connect("drag-data-get", lambda _widget, _drag, data, _info, _time: data.set_uris([export.as_uri()]))
body.pack_start(source, False, False, 0)
drop = Gtk.Label(label="Drop file here")
drop.drag_dest_set(Gtk.DestDefaults.MOTION | Gtk.DestDefaults.HIGHLIGHT, [target], Gdk.DragAction.COPY)


def drop_files(widget, context, _x, _y, time):
    target = widget.drag_dest_find_target(context, None)
    if not target:
        return False
    widget.drag_get_data(context, target, time)
    return True


def received(_widget, context, _x, _y, data, _info, time):
    try:
        uris = data.get_uris()
        if not uris:
            raise ValueError("No file URIs")
        for uri in uris:
            report(file_receipt(uri))
    except Exception as error:
        report("ERROR " + str(error))
        ok = False
    else:
        ok = True
    Gtk.drag_finish(context, ok, False, time)


drop.connect("drag-drop", drop_files)
drop.connect("drag-data-received", received)
body.pack_start(drop, True, True, 0)
dialog = Gtk.Button(label="Open dialog")


def show_dialog(_button):
    child = Gtk.MessageDialog(transient_for=window, modal=True, buttons=Gtk.ButtonsType.OK_CANCEL,
                              text="Guest dependent dialog")
    child.connect("response", lambda dialog, response: (report(f"Dialog response {response}"), dialog.destroy()))
    child.show_all()


dialog.connect("clicked", show_dialog)
body.pack_start(dialog, False, False, 0)
window.show_all()
Gtk.main()
export_dir.cleanup()
