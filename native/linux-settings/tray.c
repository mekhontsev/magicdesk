#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "tray.h"
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define NAME "org.kde.StatusNotifierWatcher"
#define PATH "/StatusNotifierWatcher"
#define INTERFACE NAME
#define ITEM_INTERFACE "org.kde.StatusNotifierItem"
#define ITEM_PATH "/StatusNotifierItem"
#define MENU_INTERFACE "com.canonical.dbusmenu"
#define OWNER_CHANGES "type='signal',sender='" DBUS_SERVICE_DBUS "',interface='" DBUS_INTERFACE_DBUS \
        "',member='NameOwnerChanged'"

static const char introspection[] =
    "<node><interface name='org.kde.StatusNotifierWatcher'>"
    "<method name='RegisterStatusNotifierItem'><arg type='s' direction='in'/></method>"
    "<method name='RegisterStatusNotifierHost'><arg type='s' direction='in'/></method>"
    "<property name='RegisteredStatusNotifierItems' type='as' access='read'/>"
    "<property name='IsStatusNotifierHostRegistered' type='b' access='read'/>"
    "<property name='ProtocolVersion' type='i' access='read'/>"
    "<signal name='StatusNotifierItemRegistered'><arg type='s'/></signal>"
    "<signal name='StatusNotifierItemUnregistered'><arg type='s'/></signal>"
    "<signal name='StatusNotifierHostRegistered'/>"
    "</interface><interface name='org.freedesktop.DBus.Properties'>"
    "<method name='Get'><arg type='s' direction='in'/><arg type='s' direction='in'/>"
    "<arg type='v' direction='out'/></method>"
    "<method name='GetAll'><arg type='s' direction='in'/><arg type='a{sv}' direction='out'/></method>"
    "</interface><interface name='org.freedesktop.DBus.Introspectable'>"
    "<method name='Introspect'><arg type='s' direction='out'/></method>"
    "</interface></node>";

struct MdTrayItem {
    MdTray *tray;
    uint32_t id;
    /* As registered and reported to watcher clients. */
    char *service;
    /* Calls go to {@code name}; signals come from its unique {@code owner}. */
    char *name, *owner, *path, *match;
    char *menu, *menu_match;
    /* The last resolved icon name and its file, reused while the name is unchanged. */
    char *icon_name;
    unsigned char *png; size_t png_length;
    uint64_t sent;
    int published;
    DBusPendingCall *properties, *layout;
    int properties_again, layout_again;
};

typedef struct { int width, height; const unsigned char *pixels; } Pixmap;
typedef struct {
    const char *id, *title, *status, *icon, *attention, *menu, *theme, *tip_title, *tip_body;
    Pixmap pixmap, attention_pixmap;
    dbus_bool_t item_is_menu;
} Properties;

/* Single-threaded worker: frames are encoded here, one at a time. */
static unsigned char frame[MD_TRAY_ITEM_FRAME_BYTES];
static unsigned char icon[MD_TRAY_PNG_BYTES];

/* Valid UTF-8 is cut before a continuation byte, so a prefix never splits a character. */
static size_t prefix(const char *text, size_t limit) {
    size_t length = strlen(text);
    if (length <= limit) return length;
    while (limit && ((unsigned char)text[limit] & 0xc0) == 0x80) limit--;
    return limit;
}

static int put(unsigned char *out, size_t size, size_t *at, uint32_t value, unsigned bytes) {
    if (bytes > size - *at) return -1;
    for (unsigned i = bytes; i--; ) out[(*at)++] = (unsigned char)(value >> (8 * i));
    return 0;
}

static int put_text(unsigned char *out, size_t size, size_t *at, const char *text, size_t limit, unsigned width) {
    size_t length = prefix(text ? text : "", limit);
    if (put(out, size, at, (uint32_t)length, width) || length > size - *at) return -1;
    memcpy(out + *at, text, length);
    *at += length;
    return 0;
}

static char *copy(const char *text) {
    return text ? strdup(text) : NULL;
}

static int same(const char *first, const char *second) {
    return first && second ? !strcmp(first, second) : first == second;
}

static void send_removed(MdTray *tray, MdTrayItem *item) {
    unsigned char payload[4] = {item->id >> 24, item->id >> 16, item->id >> 8, item->id};
    if (item->published && tray->send) tray->send(tray->owner, MD_TRAY_FRAME_REMOVED, payload, sizeof(payload));
    item->published = 0;
}

static void emit(MdTray *tray, const char *member, const char *service) {
    if (!tray->service.bus) return;
    DBusMessage *signal = dbus_message_new_signal(PATH, INTERFACE, member);
    if (!signal) return;
    if (!service || dbus_message_append_args(signal, DBUS_TYPE_STRING, &service, DBUS_TYPE_INVALID))
        dbus_connection_send(tray->service.bus, signal, NULL);
    dbus_message_unref(signal);
}

static void cancel(DBusPendingCall **pending) {
    if (!*pending) return;
    dbus_pending_call_cancel(*pending);
    dbus_pending_call_unref(*pending);
    *pending = NULL;
}

static void set_menu(MdTrayItem *item, const char *menu) {
    if (same(item->menu, menu)) return;
    cancel(&item->layout);
    item->layout_again = 0;
    if (item->menu_match && item->tray->service.bus) dbus_bus_remove_match(item->tray->service.bus, item->menu_match, NULL);
    free(item->menu); free(item->menu_match);
    item->menu = copy(menu); item->menu_match = NULL;
    if (!item->menu) return;
    char rule[1024];
    int length = snprintf(rule, sizeof(rule), "type='signal',sender='%s',path='%s',interface='" MENU_INTERFACE "'",
            item->owner, item->menu);
    /* Without a reply: the worker never blocks on the bus. */
    if (length > 0 && (size_t)length < sizeof(rule) && (item->menu_match = strdup(rule)))
        dbus_bus_add_match(item->tray->service.bus, item->menu_match, NULL);
}

static void free_item(MdTrayItem *item) {
    cancel(&item->properties);
    cancel(&item->layout);
    if (item->tray->service.bus) {
        if (item->match) dbus_bus_remove_match(item->tray->service.bus, item->match, NULL);
        if (item->menu_match) dbus_bus_remove_match(item->tray->service.bus, item->menu_match, NULL);
    }
    free(item->service); free(item->name); free(item->owner); free(item->path); free(item->match);
    free(item->menu); free(item->menu_match); free(item->icon_name); free(item->png);
    free(item);
}

static void remove_item(MdTray *tray, unsigned index) {
    MdTrayItem *item = tray->items[index];
    tray->items[index] = NULL;
    send_removed(tray, item);
    emit(tray, "StatusNotifierItemUnregistered", item->service);
    free_item(item);
}

/* Prefers the smallest image at least 32 pixels high and wide, else the largest. */
static int better(const Pixmap *best, int width, int height) {
    if (!best->pixels) return 1;
    int edge = width < height ? width : height;
    int current = best->width < best->height ? best->width : best->height;
    if ((edge >= 32) != (current >= 32)) return edge >= 32;
    return edge >= 32 ? edge < current : edge > current;
}

static void pixmaps(DBusMessageIter *value, Pixmap *best) {
    if (dbus_message_iter_get_arg_type(value) != DBUS_TYPE_ARRAY
            || dbus_message_iter_get_element_type(value) != DBUS_TYPE_STRUCT) return;
    DBusMessageIter entries;
    dbus_message_iter_recurse(value, &entries);
    while (dbus_message_iter_get_arg_type(&entries) == DBUS_TYPE_STRUCT) {
        DBusMessageIter fields, bytes;
        dbus_int32_t width = 0, height = 0;
        const unsigned char *pixels = NULL;
        int count = 0;
        dbus_message_iter_recurse(&entries, &fields);
        if (dbus_message_iter_get_arg_type(&fields) == DBUS_TYPE_INT32) {
            dbus_message_iter_get_basic(&fields, &width);
            dbus_message_iter_next(&fields);
        }
        if (dbus_message_iter_get_arg_type(&fields) == DBUS_TYPE_INT32) {
            dbus_message_iter_get_basic(&fields, &height);
            dbus_message_iter_next(&fields);
        }
        if (dbus_message_iter_get_arg_type(&fields) == DBUS_TYPE_ARRAY
                && dbus_message_iter_get_element_type(&fields) == DBUS_TYPE_BYTE) {
            dbus_message_iter_recurse(&fields, &bytes);
            dbus_message_iter_get_fixed_array(&bytes, &pixels, &count);
        }
        if (pixels && width > 0 && height > 0 && width <= 1024 && height <= 1024
                && count == width * height * 4 && better(best, width, height))
            *best = (Pixmap){.width = width, .height = height, .pixels = pixels};
        dbus_message_iter_next(&entries);
    }
}

static const char *text_value(DBusMessageIter *value) {
    int type = dbus_message_iter_get_arg_type(value);
    if (type != DBUS_TYPE_STRING && type != DBUS_TYPE_OBJECT_PATH) return NULL;
    const char *text;
    dbus_message_iter_get_basic(value, &text);
    return text;
}

static void tooltip(DBusMessageIter *value, Properties *properties) {
    if (dbus_message_iter_get_arg_type(value) != DBUS_TYPE_STRUCT) return;
    DBusMessageIter fields;
    dbus_message_iter_recurse(value, &fields);
    /* Icon name and pixmaps, then title and description. */
    for (unsigned field = 0; dbus_message_iter_get_arg_type(&fields) != DBUS_TYPE_INVALID; field++) {
        if (field == 2) properties->tip_title = text_value(&fields);
        if (field == 3) properties->tip_body = text_value(&fields);
        dbus_message_iter_next(&fields);
    }
}

static void read_properties(DBusMessage *reply, Properties *properties) {
    DBusMessageIter root, entries;
    if (!dbus_message_iter_init(reply, &root)) return;
    dbus_message_iter_recurse(&root, &entries);
    while (dbus_message_iter_get_arg_type(&entries) == DBUS_TYPE_DICT_ENTRY) {
        DBusMessageIter entry, value;
        const char *key;
        dbus_message_iter_recurse(&entries, &entry);
        dbus_message_iter_get_basic(&entry, &key);
        dbus_message_iter_next(&entry);
        dbus_message_iter_recurse(&entry, &value);
        if (!strcmp(key, "Id")) properties->id = text_value(&value);
        else if (!strcmp(key, "Title")) properties->title = text_value(&value);
        else if (!strcmp(key, "Status")) properties->status = text_value(&value);
        else if (!strcmp(key, "IconName")) properties->icon = text_value(&value);
        else if (!strcmp(key, "AttentionIconName")) properties->attention = text_value(&value);
        else if (!strcmp(key, "IconThemePath")) properties->theme = text_value(&value);
        else if (!strcmp(key, "Menu") && dbus_message_iter_get_arg_type(&value) == DBUS_TYPE_OBJECT_PATH)
            properties->menu = text_value(&value);
        else if (!strcmp(key, "IconPixmap")) pixmaps(&value, &properties->pixmap);
        else if (!strcmp(key, "AttentionIconPixmap")) pixmaps(&value, &properties->attention_pixmap);
        else if (!strcmp(key, "ToolTip")) tooltip(&value, properties);
        else if (!strcmp(key, "ItemIsMenu") && dbus_message_iter_get_arg_type(&value) == DBUS_TYPE_BOOLEAN)
            dbus_message_iter_get_basic(&value, &properties->item_is_menu);
        dbus_message_iter_next(&entries);
    }
}

static int read_png(const char *path, size_t *length) {
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return -1;
    struct stat status;
    size_t size = 0, at = 0;
    if (!fstat(fd, &status) && S_ISREG(status.st_mode) && status.st_size >= 8 && status.st_size <= MD_TRAY_PNG_BYTES) {
        size = (size_t)status.st_size;
        while (at < size) {
            ssize_t count = read(fd, icon + at, size - at);
            if (count < 0 && errno == EINTR) continue;
            if (count <= 0) break;
            at += (size_t)count;
        }
    }
    close(fd);
    if (!size || at != size || memcmp(icon, "\x89PNG\r\n\x1a\n", 8)) return -1;
    *length = size;
    return 0;
}

static const char *const themes[] = {"hicolor", "Adwaita", "breeze"};
static const char *const sizes[] = {"32x32", "48x48", "24x24", "22x22", "64x64", "16x16", "128x128", "256x256"};
static const char *const contexts[] = {"status", "apps", "devices", "panel"};

static int theme_icon(const char *root, const char *theme, const char *name, size_t *length) {
    char path[PATH_MAX];
    for (unsigned size = 0; size < sizeof(sizes) / sizeof(*sizes); size++)
        for (unsigned context = 0; context < sizeof(contexts) / sizeof(*contexts); context++) {
            int count = snprintf(path, sizeof(path), "%s/%s/%s/%s/%s.png", root, theme, sizes[size], contexts[context], name);
            if (count > 0 && (size_t)count < sizeof(path) && !read_png(path, length)) return 0;
        }
    return -1;
}

static int data_icon(const char *data, const char *name, size_t *length) {
    char root[PATH_MAX], path[PATH_MAX];
    if (snprintf(root, sizeof(root), "%s/icons", data) >= (int)sizeof(root)) return -1;
    for (unsigned theme = 0; theme < sizeof(themes) / sizeof(*themes); theme++)
        if (!theme_icon(root, themes[theme], name, length)) return 0;
    int count = snprintf(path, sizeof(path), "%s/pixmaps/%s.png", data, name);
    return count > 0 && (size_t)count < sizeof(path) ? read_png(path, length) : -1;
}

/* PNG files only: the host decodes PNG and pixmaps, not SVG. */
static int find_icon(const char *name, const char *theme_path, size_t *length) {
    size_t size = strlen(name);
    if (name[0] == '/') return size > 4 && !strcmp(name + size - 4, ".png") ? read_png(name, length) : -1;
    if (!size || size > 200 || strchr(name, '/') || !strcmp(name, ".") || !strcmp(name, "..")) return -1;
    if (theme_path && theme_path[0] == '/') {
        char path[PATH_MAX];
        int count = snprintf(path, sizeof(path), "%s/%s.png", theme_path, name);
        if (count > 0 && (size_t)count < sizeof(path) && !read_png(path, length)) return 0;
        if (!theme_icon(theme_path, "hicolor", name, length)) return 0;
    }
    char home[PATH_MAX];
    const char *data = getenv("XDG_DATA_HOME"), *user = getenv("HOME");
    if (data && data[0] == '/') snprintf(home, sizeof(home), "%s", data);
    else if (user && user[0] == '/') snprintf(home, sizeof(home), "%s/.local/share", user);
    else home[0] = 0;
    if (home[0] && !data_icon(home, name, length)) return 0;
    const char *dirs = getenv("XDG_DATA_DIRS");
    char list[4096];
    snprintf(list, sizeof(list), "%s", dirs && *dirs ? dirs : "/usr/local/share:/usr/share");
    for (char *save = NULL, *dir = strtok_r(list, ":", &save); dir; dir = strtok_r(NULL, ":", &save))
        if (dir[0] == '/' && !data_icon(dir, name, length)) return 0;
    return -1;
}

/* Box-filtered to at most MD_TRAY_PIXMAP_EDGE; colour is averaged by coverage. */
static int put_pixmap(unsigned char *out, size_t size, size_t *at, const Pixmap *pixmap) {
    int factor = 1;
    while ((pixmap->width + factor - 1) / factor > MD_TRAY_PIXMAP_EDGE
            || (pixmap->height + factor - 1) / factor > MD_TRAY_PIXMAP_EDGE) factor++;
    int width = (pixmap->width + factor - 1) / factor, height = (pixmap->height + factor - 1) / factor;
    size_t length = 4 + (size_t)width * height * 4;
    if (put(out, size, at, MD_TRAY_ICON_ARGB, 1) || put(out, size, at, (uint32_t)length, 2)
            || put(out, size, at, (uint32_t)width, 2) || put(out, size, at, (uint32_t)height, 2)
            || length - 4 > size - *at) return -1;
    for (int y = 0; y < height; y++)
        for (int x = 0; x < width; x++) {
            unsigned long alpha = 0, red = 0, green = 0, blue = 0, count = 0;
            for (int row = y * factor; row < (y + 1) * factor && row < pixmap->height; row++)
                for (int column = x * factor; column < (x + 1) * factor && column < pixmap->width; column++) {
                    const unsigned char *pixel = pixmap->pixels + ((size_t)row * pixmap->width + column) * 4;
                    alpha += pixel[0];
                    red += (unsigned long)pixel[1] * pixel[0];
                    green += (unsigned long)pixel[2] * pixel[0];
                    blue += (unsigned long)pixel[3] * pixel[0];
                    count++;
                }
            out[(*at)++] = (unsigned char)(alpha / count);
            out[(*at)++] = (unsigned char)(alpha ? red / alpha : 0);
            out[(*at)++] = (unsigned char)(alpha ? green / alpha : 0);
            out[(*at)++] = (unsigned char)(alpha ? blue / alpha : 0);
        }
    return 0;
}

static int put_icon(MdTrayItem *item, const Pixmap *pixmap, const char *name, const char *theme_path,
        unsigned char *out, size_t size, size_t *at) {
    if (pixmap->pixels) return put_pixmap(out, size, at, pixmap);
    if (name && *name) {
        if (!same(item->icon_name, name)) {
            size_t length;
            free(item->icon_name); free(item->png);
            item->icon_name = copy(name); item->png = NULL; item->png_length = 0;
            if (!find_icon(name, theme_path, &length) && (item->png = malloc(length))) {
                memcpy(item->png, icon, length);
                item->png_length = length;
            }
        }
        if (item->png) {
            if (put(out, size, at, MD_TRAY_ICON_PNG, 1) || put(out, size, at, (uint32_t)item->png_length, 2)
                    || item->png_length > size - *at) return -1;
            memcpy(out + *at, item->png, item->png_length);
            *at += item->png_length;
            return 0;
        }
    }
    return put(out, size, at, MD_TRAY_ICON_NONE, 1) || put(out, size, at, 0, 2);
}

static uint64_t checksum(const unsigned char *bytes, size_t length) {
    uint64_t hash = 1469598103934665603ULL;
    for (size_t i = 0; i < length; i++) hash = (hash ^ bytes[i]) * 1099511628211ULL;
    return hash ? hash : 1;
}

static void fetch_layout(MdTrayItem *item);

static void publish(MdTrayItem *item, DBusMessage *reply) {
    Properties properties = {0};
    read_properties(reply, &properties);
    unsigned status = !properties.status ? MD_TRAY_ACTIVE : !strcmp(properties.status, "Passive") ? MD_TRAY_PASSIVE
            : !strcmp(properties.status, "NeedsAttention") ? MD_TRAY_ATTENTION : MD_TRAY_ACTIVE;
    const char *menu = properties.menu && strcmp(properties.menu, "/") ? properties.menu : NULL;
    int menu_changed = !same(item->menu, menu);
    set_menu(item, menu);
    unsigned flags = (properties.item_is_menu ? MD_TRAY_ITEM_IS_MENU : 0) | (item->menu ? MD_TRAY_HAS_MENU : 0);
    const char *title = properties.title && *properties.title ? properties.title
            : properties.tip_title && *properties.tip_title ? properties.tip_title : properties.id;
    /* Title and description, each cut at a character boundary. */
    char tip[MD_TRAY_TOOLTIP_BYTES + 1];
    const char *tip_title = properties.tip_title ? properties.tip_title : "";
    const char *tip_body = properties.tip_body ? properties.tip_body : "";
    size_t tip_length = prefix(tip_title, MD_TRAY_TOOLTIP_BYTES);
    memcpy(tip, tip_title, tip_length);
    if (tip_length && *tip_body && tip_length + 1 < MD_TRAY_TOOLTIP_BYTES) tip[tip_length++] = '\n';
    if (tip_length < MD_TRAY_TOOLTIP_BYTES) {
        size_t body = prefix(tip_body, MD_TRAY_TOOLTIP_BYTES - tip_length);
        memcpy(tip + tip_length, tip_body, body);
        tip_length += body;
    }
    tip[tip_length] = 0;
    int attention = status == MD_TRAY_ATTENTION
            && (properties.attention_pixmap.pixels || (properties.attention && *properties.attention));
    size_t at = 0;
    if (put(frame, sizeof(frame), &at, item->id, 4) || put(frame, sizeof(frame), &at, status, 1)
            || put(frame, sizeof(frame), &at, flags, 1)
            || put_text(frame, sizeof(frame), &at, properties.id, MD_TRAY_ID_BYTES, 1)
            || put_text(frame, sizeof(frame), &at, title, MD_TRAY_TEXT_BYTES, 2)
            || put_text(frame, sizeof(frame), &at, tip, MD_TRAY_TOOLTIP_BYTES, 2)
            || put_icon(item, attention ? &properties.attention_pixmap : &properties.pixmap,
                    attention ? properties.attention : properties.icon, properties.theme,
                    frame, sizeof(frame), &at)) return;
    uint64_t sum = checksum(frame, at);
    /* Tooltip-only updates of unchanged items, and repeated signals, cost nothing more. */
    if (!item->published || sum != item->sent) {
        if (item->tray->send && !item->tray->send(item->tray->owner, MD_TRAY_FRAME_ITEM, frame, at)) {
            item->published = 1;
            item->sent = sum;
        }
    }
    if (menu_changed) fetch_layout(item);
}

static void properties_ready(DBusPendingCall *pending, void *data);

static void start_properties(MdTrayItem *item) {
    item->properties_again = 0;
    DBusMessage *call = dbus_message_new_method_call(item->owner, item->path, DBUS_INTERFACE_PROPERTIES, "GetAll");
    const char *interface = ITEM_INTERFACE;
    /* EVENT_WAIT: the item's reply; its owner's disconnection ends the call. */
    if (call && dbus_message_append_args(call, DBUS_TYPE_STRING, &interface, DBUS_TYPE_INVALID)
            && dbus_connection_send_with_reply(item->tray->service.bus, call, &item->properties, DBUS_TIMEOUT_INFINITE)
            && item->properties && !dbus_pending_call_set_notify(item->properties, properties_ready, item, NULL))
        cancel(&item->properties);
    if (call) dbus_message_unref(call);
}

static void properties_ready(DBusPendingCall *pending, void *data) {
    MdTrayItem *item = data;
    DBusMessage *reply = dbus_pending_call_steal_reply(pending);
    dbus_pending_call_unref(item->properties);
    item->properties = NULL;
    if (reply && dbus_message_get_type(reply) == DBUS_MESSAGE_TYPE_METHOD_RETURN
            && dbus_message_has_signature(reply, "a{sv}")) publish(item, reply);
    if (reply) dbus_message_unref(reply);
    if (item->properties_again) start_properties(item);
}

/* Coalesced: a change during a fetch is read once that fetch completes. */
static void fetch_properties(MdTrayItem *item) {
    if (item->properties) item->properties_again = 1;
    else start_properties(item);
}

typedef struct { unsigned char *out; size_t size, at; unsigned count; } Menu;

/* Strips GTK mnemonics: "_File" is "File" and "__" an underscore. */
static void label_text(const char *label, char *out, size_t size) {
    size_t at = 0;
    for (const char *c = label ? label : ""; *c && at + 1 < size; c++) {
        if (*c == '_') { if (c[1] == '_') c++; else continue; }
        out[at++] = *c;
    }
    out[at] = 0;
}

static void menu_entries(Menu *menu, DBusMessageIter *children, unsigned depth) {
    for (; dbus_message_iter_get_arg_type(children) == DBUS_TYPE_VARIANT && menu->count < MD_TRAY_MENU_ENTRIES;
            dbus_message_iter_next(children)) {
        DBusMessageIter variant, node, values, nested;
        dbus_message_iter_recurse(children, &variant);
        if (dbus_message_iter_get_arg_type(&variant) != DBUS_TYPE_STRUCT) continue;
        dbus_message_iter_recurse(&variant, &node);
        if (dbus_message_iter_get_arg_type(&node) != DBUS_TYPE_INT32) continue;
        dbus_int32_t id;
        dbus_message_iter_get_basic(&node, &id);
        dbus_message_iter_next(&node);
        if (dbus_message_iter_get_arg_type(&node) != DBUS_TYPE_ARRAY) continue;
        const char *type = "standard", *label = "", *toggle = "", *display = "";
        dbus_bool_t enabled = TRUE, visible = TRUE;
        dbus_int32_t state = -1;
        dbus_message_iter_recurse(&node, &values);
        while (dbus_message_iter_get_arg_type(&values) == DBUS_TYPE_DICT_ENTRY) {
            DBusMessageIter entry, value;
            const char *key, *text;
            dbus_message_iter_recurse(&values, &entry);
            dbus_message_iter_get_basic(&entry, &key);
            dbus_message_iter_next(&entry);
            dbus_message_iter_recurse(&entry, &value);
            int kind = dbus_message_iter_get_arg_type(&value);
            if (kind == DBUS_TYPE_STRING) {
                dbus_message_iter_get_basic(&value, &text);
                if (!strcmp(key, "type")) type = text;
                else if (!strcmp(key, "label")) label = text;
                else if (!strcmp(key, "toggle-type")) toggle = text;
                else if (!strcmp(key, "children-display")) display = text;
            } else if (kind == DBUS_TYPE_BOOLEAN && !strcmp(key, "enabled")) dbus_message_iter_get_basic(&value, &enabled);
            else if (kind == DBUS_TYPE_BOOLEAN && !strcmp(key, "visible")) dbus_message_iter_get_basic(&value, &visible);
            else if (kind == DBUS_TYPE_INT32 && !strcmp(key, "toggle-state")) dbus_message_iter_get_basic(&value, &state);
            dbus_message_iter_next(&values);
        }
        dbus_message_iter_next(&node);
        int has_children = 0;
        if (dbus_message_iter_get_arg_type(&node) == DBUS_TYPE_ARRAY) {
            dbus_message_iter_recurse(&node, &nested);
            has_children = dbus_message_iter_get_arg_type(&nested) == DBUS_TYPE_VARIANT;
        }
        if (!visible) continue;
        unsigned flags = enabled ? MD_TRAY_ENTRY_ENABLED : 0;
        if (!strcmp(type, "separator")) flags = MD_TRAY_ENTRY_SEPARATOR;
        else {
            if (!strcmp(toggle, "checkmark")) flags |= MD_TRAY_ENTRY_CHECK;
            if (!strcmp(toggle, "radio")) flags |= MD_TRAY_ENTRY_RADIO;
            if ((flags & (MD_TRAY_ENTRY_CHECK | MD_TRAY_ENTRY_RADIO)) && state == 1) flags |= MD_TRAY_ENTRY_CHECKED;
            if (has_children || !strcmp(display, "submenu")) flags |= MD_TRAY_ENTRY_SUBMENU;
        }
        char text[MD_TRAY_LABEL_BYTES * 2 + 1];
        label_text(flags & MD_TRAY_ENTRY_SEPARATOR ? "" : label, text, sizeof(text));
        size_t start = menu->at;
        if (put(menu->out, menu->size, &menu->at, (uint32_t)id, 4) || put(menu->out, menu->size, &menu->at, depth, 1)
                || put(menu->out, menu->size, &menu->at, flags, 1)
                || put_text(menu->out, menu->size, &menu->at, text, MD_TRAY_LABEL_BYTES, 1)) {
            menu->at = start;
            menu->count = MD_TRAY_MENU_ENTRIES;
            return;
        }
        menu->count++;
        if (has_children && depth + 1 < MD_TRAY_MENU_DEPTH) menu_entries(menu, &nested, depth + 1);
    }
}

static void publish_menu(MdTrayItem *item, DBusMessage *reply) {
    DBusMessageIter root, layout, children;
    Menu menu = {.out = frame, .size = MD_TRAY_MENU_FRAME_BYTES};
    if (put(frame, menu.size, &menu.at, item->id, 4) || put(frame, menu.size, &menu.at, 0, 2)) return;
    if (dbus_message_iter_init(reply, &root)) {
        dbus_message_iter_next(&root);
        dbus_message_iter_recurse(&root, &layout);
        /* The root's own properties, then its children. */
        dbus_message_iter_next(&layout);
        dbus_message_iter_next(&layout);
        if (dbus_message_iter_get_arg_type(&layout) == DBUS_TYPE_ARRAY) {
            dbus_message_iter_recurse(&layout, &children);
            menu_entries(&menu, &children, 0);
        }
    }
    frame[4] = (unsigned char)(menu.count >> 8);
    frame[5] = (unsigned char)menu.count;
    if (item->published && item->tray->send) item->tray->send(item->tray->owner, MD_TRAY_FRAME_MENU, frame, menu.at);
}

static void layout_ready(DBusPendingCall *pending, void *data);

static void start_layout(MdTrayItem *item) {
    item->layout_again = 0;
    static const char *const names[] = {"type", "label", "enabled", "visible", "toggle-type", "toggle-state",
            "children-display"};
    const char **list = (const char **)names;
    dbus_int32_t parent = 0, depth = -1;
    DBusMessage *call = dbus_message_new_method_call(item->owner, item->menu, MENU_INTERFACE, "GetLayout");
    /* EVENT_WAIT: the menu's reply; its owner's disconnection ends the call. */
    if (call && dbus_message_append_args(call, DBUS_TYPE_INT32, &parent, DBUS_TYPE_INT32, &depth,
                DBUS_TYPE_ARRAY, DBUS_TYPE_STRING, &list, (int)(sizeof(names) / sizeof(*names)), DBUS_TYPE_INVALID)
            && dbus_connection_send_with_reply(item->tray->service.bus, call, &item->layout, DBUS_TIMEOUT_INFINITE)
            && item->layout && !dbus_pending_call_set_notify(item->layout, layout_ready, item, NULL))
        cancel(&item->layout);
    if (call) dbus_message_unref(call);
}

static void layout_ready(DBusPendingCall *pending, void *data) {
    MdTrayItem *item = data;
    DBusMessage *reply = dbus_pending_call_steal_reply(pending);
    dbus_pending_call_unref(item->layout);
    item->layout = NULL;
    if (reply && dbus_message_get_type(reply) == DBUS_MESSAGE_TYPE_METHOD_RETURN
            && dbus_message_has_signature(reply, "u(ia{sv}av)")) publish_menu(item, reply);
    if (reply) dbus_message_unref(reply);
    if (item->layout_again && item->menu) start_layout(item);
}

/* Coalesced like the item's properties. */
static void fetch_layout(MdTrayItem *item) {
    if (!item->menu) return;
    if (item->layout) item->layout_again = 1;
    else start_layout(item);
}

/* A method of the item or its menu whose result the item reports through its own signals. */
static void call_item(MdTrayItem *item, const char *path, const char *interface, const char *member,
        int first, ...) {
    va_list args;
    DBusMessage *call = dbus_message_new_method_call(item->owner, path, interface, member);
    if (!call) return;
    va_start(args, first);
    dbus_bool_t ok = dbus_message_append_args_valist(call, first, args);
    va_end(args);
    dbus_message_set_no_reply(call, TRUE);
    if (ok) dbus_connection_send(item->tray->service.bus, call, NULL);
    dbus_message_unref(call);
}

static MdTrayItem *find(MdTray *tray, uint32_t id) {
    for (unsigned i = 0; i < MD_TRAY_ITEMS; i++) if (tray->items[i] && tray->items[i]->id == id) return tray->items[i];
    return NULL;
}

void md_tray_action(MdTray *tray, uint32_t id, unsigned action) {
    MdTrayItem *item = tray->service.bus ? find(tray, id) : NULL;
    if (!item) return;
    dbus_int32_t x = 0, y = 0, delta = action == MD_TRAY_SCROLL_UP ? 120 : -120;
    const char *orientation = "vertical";
    const char *member = action == MD_TRAY_ACTIVATE ? "Activate" : action == MD_TRAY_SECONDARY ? "SecondaryActivate"
            : action == MD_TRAY_CONTEXT ? "ContextMenu" : NULL;
    if (member) call_item(item, item->path, ITEM_INTERFACE, member, DBUS_TYPE_INT32, &x, DBUS_TYPE_INT32, &y,
            DBUS_TYPE_INVALID);
    else if (action == MD_TRAY_SCROLL_UP || action == MD_TRAY_SCROLL_DOWN)
        call_item(item, item->path, ITEM_INTERFACE, "Scroll", DBUS_TYPE_INT32, &delta, DBUS_TYPE_STRING, &orientation,
                DBUS_TYPE_INVALID);
}

void md_tray_menu_shown(MdTray *tray, uint32_t id) {
    MdTrayItem *item = tray->service.bus ? find(tray, id) : NULL;
    if (!item || !item->menu) return;
    dbus_int32_t root = 0;
    /* Messages are handled in order: the layout read next includes what this populates. */
    call_item(item, item->menu, MENU_INTERFACE, "AboutToShow", DBUS_TYPE_INT32, &root, DBUS_TYPE_INVALID);
    fetch_layout(item);
}

void md_tray_menu_event(MdTray *tray, uint32_t id, int32_t entry) {
    MdTrayItem *item = tray->service.bus ? find(tray, id) : NULL;
    if (!item || !item->menu) return;
    DBusMessage *call = dbus_message_new_method_call(item->owner, item->menu, MENU_INTERFACE, "Event");
    if (!call) return;
    DBusMessageIter root, variant;
    const char *event = "clicked";
    dbus_int32_t data = 0;
    dbus_uint32_t timestamp = 0;
    dbus_message_iter_init_append(call, &root);
    dbus_bool_t ok = dbus_message_iter_append_basic(&root, DBUS_TYPE_INT32, &entry)
            && dbus_message_iter_append_basic(&root, DBUS_TYPE_STRING, &event)
            && dbus_message_iter_open_container(&root, DBUS_TYPE_VARIANT, "i", &variant)
            && dbus_message_iter_append_basic(&variant, DBUS_TYPE_INT32, &data)
            && dbus_message_iter_close_container(&root, &variant)
            && dbus_message_iter_append_basic(&root, DBUS_TYPE_UINT32, &timestamp);
    dbus_message_set_no_reply(call, TRUE);
    if (ok) dbus_connection_send(tray->service.bus, call, NULL);
    dbus_message_unref(call);
}

/* Bind actions and signals to one connection, even if a well-known alias changes owner. */
static int unique_owner(DBusConnection *bus, const char *name, char owner[DBUS_MAXIMUM_NAME_LENGTH + 1]) {
    DBusMessage *call = dbus_message_new_method_call(DBUS_SERVICE_DBUS, DBUS_PATH_DBUS, DBUS_INTERFACE_DBUS, "GetNameOwner");
    DBusMessage *reply = NULL;
    const char *unique = NULL;
    if (call && dbus_message_append_args(call, DBUS_TYPE_STRING, &name, DBUS_TYPE_INVALID)) {
        /* EVENT_WAIT: only the local bus daemon resolves names; expiry rejects this registration. */
        reply = dbus_connection_send_with_reply_and_block(bus, call, 1000, NULL);
    }
    int ok = reply && dbus_message_get_args(reply, NULL, DBUS_TYPE_STRING, &unique, DBUS_TYPE_INVALID)
            && unique[0] == ':' && strlen(unique) <= DBUS_MAXIMUM_NAME_LENGTH;
    if (ok) strcpy(owner, unique);
    if (reply) dbus_message_unref(reply);
    if (call) dbus_message_unref(call);
    return ok;
}

static DBusMessage *register_item(MdTray *tray, DBusMessage *request) {
    const char *service, *sender = dbus_message_get_sender(request);
    if (!sender || !dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &service, DBUS_TYPE_INVALID))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected a service or object path");
    /* libappindicator registers its object path on the calling connection. */
    int by_path = service[0] == '/';
    const char *name = by_path ? sender : service, *path = by_path ? service : ITEM_PATH;
    if (by_path ? !dbus_validate_path(path, NULL) : !dbus_validate_bus_name(name, NULL))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Invalid status notifier item");
    char resolved[DBUS_MAXIMUM_NAME_LENGTH + 1];
    const char *owner = name;
    if (!by_path && strcmp(name, sender)) {
        if (!unique_owner(tray->service.bus, name, resolved))
            return dbus_message_new_error(request, DBUS_ERROR_NAME_HAS_NO_OWNER, "Status notifier item owner unavailable");
        owner = resolved;
    }
    unsigned free_slot = MD_TRAY_ITEMS;
    for (unsigned i = 0; i < MD_TRAY_ITEMS; i++) {
        MdTrayItem *item = tray->items[i];
        if (!item) { if (free_slot == MD_TRAY_ITEMS) free_slot = i; continue; }
        if (!strcmp(item->owner, owner) && !strcmp(item->path, path)) {
            fetch_properties(item);
            return dbus_message_new_method_return(request);
        }
    }
    if (free_slot == MD_TRAY_ITEMS) return dbus_message_new_error(request, DBUS_ERROR_LIMITS_EXCEEDED, "Too many tray items");
    MdTrayItem *item = calloc(1, sizeof(*item));
    char service_text[512], rule[1024];
    int text = snprintf(service_text, sizeof(service_text), "%s%s", by_path ? sender : service, by_path ? service : "");
    int match = snprintf(rule, sizeof(rule), "type='signal',sender='%s',path='%s',interface='" ITEM_INTERFACE "'",
            owner, path);
    if (!item || text <= 0 || (size_t)text >= sizeof(service_text) || match <= 0 || (size_t)match >= sizeof(rule)) {
        free(item);
        return dbus_message_new_error(request, DBUS_ERROR_LIMITS_EXCEEDED, "Status notifier item name too long");
    }
    item->tray = tray;
    item->service = strdup(service_text); item->name = strdup(name); item->owner = strdup(owner);
    item->path = strdup(path);
    if (!item->service || !item->name || !item->owner || !item->path || !(item->match = strdup(rule))) {
        free_item(item);
        return NULL;
    }
    if (!++tray->next) tray->next = 1;
    item->id = tray->next;
    tray->items[free_slot] = item;
    dbus_bus_add_match(tray->service.bus, item->match, NULL);
    fetch_properties(item);
    emit(tray, "StatusNotifierItemRegistered", item->service);
    return dbus_message_new_method_return(request);
}

static int append_items(MdTray *tray, DBusMessageIter *variant) {
    DBusMessageIter list;
    if (!dbus_message_iter_open_container(variant, DBUS_TYPE_ARRAY, "s", &list)) return 0;
    for (unsigned i = 0; i < MD_TRAY_ITEMS; i++)
        if (tray->items[i] && !dbus_message_iter_append_basic(&list, DBUS_TYPE_STRING, &tray->items[i]->service))
            return 0;
    return dbus_message_iter_close_container(variant, &list);
}

static int append_property(MdTray *tray, DBusMessageIter *iter, const char *name) {
    DBusMessageIter variant;
    dbus_bool_t host = TRUE;
    dbus_int32_t version = 0;
    if (!strcmp(name, "RegisteredStatusNotifierItems"))
        return dbus_message_iter_open_container(iter, DBUS_TYPE_VARIANT, "as", &variant)
                && append_items(tray, &variant) && dbus_message_iter_close_container(iter, &variant);
    if (!strcmp(name, "IsStatusNotifierHostRegistered"))
        return dbus_message_iter_open_container(iter, DBUS_TYPE_VARIANT, "b", &variant)
                && dbus_message_iter_append_basic(&variant, DBUS_TYPE_BOOLEAN, &host)
                && dbus_message_iter_close_container(iter, &variant);
    if (!strcmp(name, "ProtocolVersion"))
        return dbus_message_iter_open_container(iter, DBUS_TYPE_VARIANT, "i", &variant)
                && dbus_message_iter_append_basic(&variant, DBUS_TYPE_INT32, &version)
                && dbus_message_iter_close_container(iter, &variant);
    return -1;
}

static DBusMessage *properties(MdTray *tray, DBusMessage *request, int all) {
    const char *interface, *name = NULL;
    if (all ? !dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &interface, DBUS_TYPE_INVALID)
            : !dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &interface, DBUS_TYPE_STRING, &name,
                    DBUS_TYPE_INVALID))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected a property request");
    if (strcmp(interface, INTERFACE))
        return dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_INTERFACE, "Unknown interface");
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (!reply) return NULL;
    DBusMessageIter root, map, entry;
    dbus_message_iter_init_append(reply, &root);
    int ok;
    if (!all) {
        ok = append_property(tray, &root, name);
        if (ok < 0) {
            dbus_message_unref(reply);
            return dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_PROPERTY, "Unknown property");
        }
    } else {
        static const char *const names[] = {"RegisteredStatusNotifierItems", "IsStatusNotifierHostRegistered",
                "ProtocolVersion"};
        ok = dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "{sv}", &map);
        for (unsigned i = 0; ok && i < sizeof(names) / sizeof(*names); i++)
            ok = dbus_message_iter_open_container(&map, DBUS_TYPE_DICT_ENTRY, NULL, &entry)
                    && dbus_message_iter_append_basic(&entry, DBUS_TYPE_STRING, &names[i])
                    && append_property(tray, &entry, names[i]) > 0
                    && dbus_message_iter_close_container(&map, &entry);
        ok = ok && dbus_message_iter_close_container(&root, &map);
    }
    if (ok > 0) return reply;
    dbus_message_unref(reply);
    return NULL;
}

static DBusHandlerResult method(DBusConnection *bus, DBusMessage *request, void *data) {
    MdTray *tray = data;
    if (dbus_message_get_type(request) != DBUS_MESSAGE_TYPE_METHOD_CALL) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    DBusMessage *reply;
    if (dbus_message_is_method_call(request, INTERFACE, "RegisterStatusNotifierItem"))
        reply = register_item(tray, request);
    else if (dbus_message_is_method_call(request, INTERFACE, "RegisterStatusNotifierHost"))
        reply = dbus_message_new_method_return(request);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_PROPERTIES, "Get")) reply = properties(tray, request, 0);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_PROPERTIES, "GetAll")) reply = properties(tray, request, 1);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_INTROSPECTABLE, "Introspect")
            && dbus_message_has_signature(request, "")) {
        reply = dbus_message_new_method_return(request);
        const char *xml = introspection;
        if (reply && !dbus_message_append_args(reply, DBUS_TYPE_STRING, &xml, DBUS_TYPE_INVALID)) {
            dbus_message_unref(reply); reply = NULL;
        }
    } else reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_METHOD, "Unsupported watcher method");
    if (!reply) return DBUS_HANDLER_RESULT_NEED_MEMORY;
    dbus_bool_t sent = dbus_connection_send(bus, reply, NULL);
    dbus_message_unref(reply);
    return sent ? DBUS_HANDLER_RESULT_HANDLED : DBUS_HANDLER_RESULT_NEED_MEMORY;
}

/* Signals only; every other filter and object still sees them. */
static DBusHandlerResult signal_filter(DBusConnection *bus, DBusMessage *message, void *data) {
    (void)bus;
    MdTray *tray = data;
    if (!tray->service.bus || dbus_message_get_type(message) != DBUS_MESSAGE_TYPE_SIGNAL)
        return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    const char *sender = dbus_message_get_sender(message), *path = dbus_message_get_path(message);
    if (dbus_message_has_sender(message, DBUS_SERVICE_DBUS) && dbus_message_is_signal(message, DBUS_INTERFACE_DBUS, "NameOwnerChanged")) {
        const char *name, *old, *next;
        if (dbus_message_get_args(message, NULL, DBUS_TYPE_STRING, &name, DBUS_TYPE_STRING, &old,
                DBUS_TYPE_STRING, &next, DBUS_TYPE_INVALID) && *old)
            for (unsigned i = 0; i < MD_TRAY_ITEMS; i++)
                if (tray->items[i] && !strcmp(tray->items[i]->owner, old)
                        && (!strcmp(old, name) || !strcmp(tray->items[i]->name, name)))
                    remove_item(tray, i);
    } else if (sender && path && dbus_message_has_interface(message, ITEM_INTERFACE)) {
        for (unsigned i = 0; i < MD_TRAY_ITEMS; i++)
            if (tray->items[i] && !strcmp(tray->items[i]->owner, sender) && !strcmp(tray->items[i]->path, path))
                fetch_properties(tray->items[i]);
    } else if (sender && path && dbus_message_has_interface(message, MENU_INTERFACE)
            && (dbus_message_has_member(message, "LayoutUpdated")
                    || dbus_message_has_member(message, "ItemsPropertiesUpdated"))) {
        for (unsigned i = 0; i < MD_TRAY_ITEMS; i++)
            if (tray->items[i] && tray->items[i]->menu && !strcmp(tray->items[i]->owner, sender)
                    && !strcmp(tray->items[i]->menu, path))
                fetch_layout(tray->items[i]);
    }
    return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
}

int md_tray_open(MdTray *tray, DBusConnection *bus, MdTraySend send, void *owner) {
    static const DBusObjectPathVTable table = {.message_function = method};
    *tray = (MdTray){.send = send, .owner = owner};
    if (!dbus_connection_add_filter(bus, signal_filter, tray, NULL)) return -1;
    int result = md_service_claim(&tray->service, bus, NAME, PATH, &table, tray);
    if (result != 1) {
        dbus_connection_remove_filter(bus, signal_filter, tray);
        return result;
    }
    dbus_bus_add_match(bus, OWNER_CHANGES, NULL);
    /* Items that looked for a host before this one existed register again on this signal. */
    emit(tray, "StatusNotifierHostRegistered", NULL);
    return 1;
}

void md_tray_close(MdTray *tray) {
    DBusConnection *bus = tray->service.bus;
    for (unsigned i = 0; i < MD_TRAY_ITEMS; i++) {
        if (!tray->items[i]) continue;
        remove_item(tray, i);
    }
    if (bus) {
        dbus_connection_remove_filter(bus, signal_filter, tray);
        dbus_bus_remove_match(bus, OWNER_CHANGES, NULL);
        md_service_drop(&tray->service);
    }

}
