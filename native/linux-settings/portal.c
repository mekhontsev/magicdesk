#include "portal.h"
#include <stdio.h>
#include <string.h>
#include <strings.h>

#define NAME "org.freedesktop.portal.Desktop"
#define PATH "/org/freedesktop/portal/desktop"
#define SETTINGS "org.freedesktop.portal.Settings"
#define APPEARANCE "org.freedesktop.appearance"
#define GTK "org.gnome.desktop.interface"
#define OPEN_URI "org.freedesktop.portal.OpenURI"
#define REQUEST "org.freedesktop.portal.Request"
#define REQUEST_PATH PATH "/request/"
#define PORTAL_FAILED "org.freedesktop.portal.Error.Failed"

static const char introspection[] =
    "<node><interface name='org.freedesktop.portal.Settings'>"
    "<method name='ReadAll'><arg type='as' direction='in'/><arg type='a{sa{sv}}' direction='out'/></method>"
    "<method name='ReadOne'><arg type='s' direction='in'/><arg type='s' direction='in'/><arg type='v' direction='out'/></method>"
    "<method name='Read'><arg type='s' direction='in'/><arg type='s' direction='in'/><arg type='v' direction='out'/></method>"
    "<signal name='SettingChanged'><arg type='s'/><arg type='s'/><arg type='v'/></signal>"
    "<property name='version' type='u' access='read'/>"
    "</interface><interface name='org.freedesktop.portal.OpenURI'>"
    "<method name='OpenURI'><arg type='s' direction='in'/><arg type='s' direction='in'/>"
    "<arg type='a{sv}' direction='in'/><arg type='o' direction='out'/></method>"
    "<property name='version' type='u' access='read'/>"
    "</interface><interface name='org.freedesktop.DBus.Introspectable'>"
    "<method name='Introspect'><arg type='s' direction='out'/></method>"
    "</interface><interface name='org.freedesktop.DBus.Properties'>"
    "<method name='Get'><arg type='s' direction='in'/><arg type='s' direction='in'/><arg type='v' direction='out'/></method>"
    "<method name='GetAll'><arg type='s' direction='in'/><arg type='a{sv}' direction='out'/></method>"
    "</interface></node>";

static const char request_introspection[] =
    "<node><interface name='org.freedesktop.portal.Request'>"
    "<method name='Close'/>"
    "<signal name='Response'><arg type='u'/><arg type='a{sv}'/></signal>"
    "</interface><interface name='org.freedesktop.DBus.Introspectable'>"
    "<method name='Introspect'><arg type='s' direction='out'/></method>"
    "</interface></node>";

typedef struct { const char *space, *key, *signature; } Setting;
static const Setting entries[] = {
    {APPEARANCE, "color-scheme", "u"},
    {GTK, "gtk-theme", "s"},
    /* GTK 3 initializes font settings when it receives this portal key. Output scale is separate. */
    {GTK, "text-scaling-factor", "d"}
};

static dbus_bool_t value(DBusMessageIter *iter, const Setting *setting, unsigned scheme) {
    DBusMessageIter variant;
    if (!dbus_message_iter_open_container(iter, DBUS_TYPE_VARIANT, setting->signature, &variant)) return FALSE;
    dbus_bool_t ok;
    if (!strcmp(setting->signature, "u")) {
        dbus_uint32_t v = scheme;
        ok = dbus_message_iter_append_basic(&variant, DBUS_TYPE_UINT32, &v);
    } else if (!strcmp(setting->signature, "s")) {
        const char *v = scheme == 1 ? "Adwaita-dark" : "Adwaita";
        ok = dbus_message_iter_append_basic(&variant, DBUS_TYPE_STRING, &v);
    } else {
        double v = 1.0;
        ok = dbus_message_iter_append_basic(&variant, DBUS_TYPE_DOUBLE, &v);
    }
    return ok && dbus_message_iter_close_container(iter, &variant);
}

static dbus_bool_t entry(DBusMessageIter *iter, const Setting *setting, unsigned scheme) {
    DBusMessageIter item;
    return dbus_message_iter_open_container(iter, DBUS_TYPE_DICT_ENTRY, NULL, &item)
        && dbus_message_iter_append_basic(&item, DBUS_TYPE_STRING, &setting->key)
        && value(&item, setting, scheme)
        && dbus_message_iter_close_container(iter, &item);
}

static int matches(DBusMessage *request, const char *space) {
    DBusMessageIter args, patterns;
    dbus_message_iter_init(request, &args);
    dbus_message_iter_recurse(&args, &patterns);
    if (dbus_message_iter_get_arg_type(&patterns) == DBUS_TYPE_INVALID) return 1;
    do {
        const char *pattern;
        dbus_message_iter_get_basic(&patterns, &pattern);
        size_t n = strlen(pattern);
        if (!n || !strcmp(pattern, space)
                || (pattern[n - 1] == '*' && !strncmp(pattern, space, n - 1))) return 1;
    } while (dbus_message_iter_next(&patterns));
    return 0;
}

static DBusMessage *read_all(MdSettings *settings, DBusMessage *request) {
    if (!dbus_message_has_signature(request, "as"))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected namespaces");
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (!reply) return NULL;
    DBusMessageIter root, namespaces;
    dbus_message_iter_init_append(reply, &root);
    if (!dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "{sa{sv}}", &namespaces)) goto oom;
    const char *spaces[] = {APPEARANCE, GTK};
    for (unsigned i = 0; i < 2; i++) {
        if (!matches(request, spaces[i])) continue;
        DBusMessageIter ns, values;
        if (!dbus_message_iter_open_container(&namespaces, DBUS_TYPE_DICT_ENTRY, NULL, &ns)
                || !dbus_message_iter_append_basic(&ns, DBUS_TYPE_STRING, &spaces[i])
                || !dbus_message_iter_open_container(&ns, DBUS_TYPE_ARRAY, "{sv}", &values)) goto oom;
        for (unsigned j = 0; j < sizeof(entries) / sizeof(entries[0]); j++)
            if (!strcmp(entries[j].space, spaces[i]) && !entry(&values, entries + j, settings->scheme)) goto oom;
        if (!dbus_message_iter_close_container(&ns, &values)
                || !dbus_message_iter_close_container(&namespaces, &ns)) goto oom;
    }
    if (!dbus_message_iter_close_container(&root, &namespaces)) goto oom;
    return reply;
oom:
    dbus_message_unref(reply);
    return NULL;
}

static DBusMessage *read_one(MdSettings *settings, DBusMessage *request, int legacy) {
    const char *space, *key;
    if (!dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &space, DBUS_TYPE_STRING, &key, DBUS_TYPE_INVALID))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected namespace and key");
    const Setting *setting = NULL;
    for (unsigned i = 0; i < sizeof(entries) / sizeof(entries[0]); i++)
        if (!strcmp(entries[i].space, space) && !strcmp(entries[i].key, key)) setting = entries + i;
    if (!setting) return dbus_message_new_error(request, "org.freedesktop.portal.Error.NotFound", "Unknown setting");
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (!reply) return NULL;
    DBusMessageIter root, outer;
    dbus_message_iter_init_append(reply, &root);
    /* Read preserves the portal's legacy double variant; ReadOne returns a single variant. */
    if (legacy && !dbus_message_iter_open_container(&root, DBUS_TYPE_VARIANT, "v", &outer)) goto oom;
    if (!value(legacy ? &outer : &root, setting, settings->scheme)
            || (legacy && !dbus_message_iter_close_container(&root, &outer))) goto oom;
    return reply;
oom:
    dbus_message_unref(reply);
    return NULL;
}

static DBusMessage *properties(DBusMessage *request, int all) {
    const char *interface, *key = "version";
    dbus_bool_t valid = all ? dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &interface, DBUS_TYPE_INVALID)
        : dbus_message_get_args(request, NULL, DBUS_TYPE_STRING, &interface, DBUS_TYPE_STRING, &key, DBUS_TYPE_INVALID);
    if (!valid) return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Invalid property query");
    /* OpenURI version 1 has only OpenURI; OpenFile and OpenDirectory are later versions. */
    unsigned number = !strcmp(interface, SETTINGS) ? 2 : !strcmp(interface, OPEN_URI) ? 1 : 0;
    if (!number || strcmp(key, "version"))
        return dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_PROPERTY, "Unsupported interface or property");
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (!reply) return NULL;
    DBusMessageIter root, dictionary;
    dbus_message_iter_init_append(reply, &root);
    Setting version = {interface, "version", "u"};
    if (all) {
        if (!dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "{sv}", &dictionary)
                || !entry(&dictionary, &version, number)
                || !dbus_message_iter_close_container(&root, &dictionary)) goto oom;
    } else if (!value(&root, &version, number)) goto oom;
    return reply;
oom:
    dbus_message_unref(reply);
    return NULL;
}

int md_uri_forwardable(const char *uri) {
    size_t length = uri ? strlen(uri) : 0;
    if (!length || length > MD_URI_LIMIT) return 0;
    for (const unsigned char *c = (const unsigned char *)uri; *c; c++)
        if (*c <= ' ' || *c == 0x7f) return 0;
    if (!strncasecmp(uri, "mailto:", 7)) return uri[7] != 0;
    size_t scheme = !strncasecmp(uri, "https://", 8) ? 8 : !strncasecmp(uri, "http://", 7) ? 7 : 0;
    if (!scheme) return 0;
    const char *authority = uri + scheme;
    size_t size = strcspn(authority, "/?#");
    if (memchr(authority, '@', size)) return 0;
    /* A trailing decimal port is not part of the host. */
    size_t host = size;
    while (host && authority[host - 1] >= '0' && authority[host - 1] <= '9') host--;
    if (host && authority[host - 1] == ':') host--;
    else host = size;
    return host > 0;
}

/* Request objects follow the portal convention, so clients can subscribe before calling. */
static int request_path(DBusMessage *request, const char *token, char *path) {
    const char *sender = dbus_message_get_sender(request);
    if (!sender || sender[0] != ':' || !*token) return 0;
    size_t n = strlen(REQUEST_PATH);
    memcpy(path, REQUEST_PATH, n);
    for (const char *c = sender + 1; *c; c++) {
        if (n + 2 >= MD_URI_PATH_BYTES) return 0;
        path[n++] = *c == '.' ? '_' : *c;
    }
    path[n++] = '/';
    for (const char *c = token; *c; c++) {
        if (n + 1 >= MD_URI_PATH_BYTES || !((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z')
                || (*c >= '0' && *c <= '9') || *c == '_')) return 0;
        path[n++] = *c;
    }
    path[n] = 0;
    return dbus_validate_path(path, NULL);
}

/* The handle_token option, "" when absent, or NULL when it is not a string. */
static const char *handle_token(DBusMessageIter *options) {
    DBusMessageIter items;
    dbus_message_iter_recurse(options, &items);
    while (dbus_message_iter_get_arg_type(&items) == DBUS_TYPE_DICT_ENTRY) {
        DBusMessageIter item, variant;
        const char *key, *token;
        dbus_message_iter_recurse(&items, &item);
        dbus_message_iter_get_basic(&item, &key);
        if (dbus_message_iter_next(&item) && !strcmp(key, "handle_token")) {
            dbus_message_iter_recurse(&item, &variant);
            if (dbus_message_iter_get_arg_type(&variant) != DBUS_TYPE_STRING) return NULL;
            dbus_message_iter_get_basic(&variant, &token);
            return token;
        }
        dbus_message_iter_next(&items);
    }
    return "";
}

static MdUriRequest *pending_request(MdSettings *settings, uint32_t id, const char *path) {
    for (unsigned i = 0; i < MD_URI_PENDING; i++) {
        MdUriRequest *slot = settings->pending + i;
        if (slot->id && (path ? !strcmp(slot->path, path) : slot->id == id)) return slot;
    }
    return NULL;
}

static void forget(MdSettings *settings, MdUriRequest *slot) {
    dbus_connection_unregister_object_path(settings->service.bus, slot->path);
    slot->id = 0;
}

/* 0 when Android dispatched the address, 2 when it did not; the request object then ends. */
static void respond(MdSettings *settings, MdUriRequest *slot, dbus_uint32_t response) {
    DBusMessage *signal = dbus_message_new_signal(slot->path, REQUEST, "Response");
    DBusMessageIter root, results;
    if (signal) {
        dbus_message_iter_init_append(signal, &root);
        if (dbus_message_set_destination(signal, slot->sender)
                && dbus_message_iter_append_basic(&root, DBUS_TYPE_UINT32, &response)
                && dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "{sv}", &results)
                && dbus_message_iter_close_container(&root, &results))
            dbus_connection_send(settings->service.bus, signal, NULL);
        dbus_message_unref(signal);
    }
    forget(settings, slot);
}

static DBusHandlerResult request_message(DBusConnection *bus, DBusMessage *request, void *data) {
    MdSettings *settings = data;
    if (dbus_message_get_type(request) != DBUS_MESSAGE_TYPE_METHOD_CALL) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    MdUriRequest *slot = pending_request(settings, 0, dbus_message_get_path(request));
    DBusMessage *reply;
    int closing = 0;
    if (!slot) reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_OBJECT, "Unknown request");
    else if (dbus_message_is_method_call(request, REQUEST, "Close") && dbus_message_has_signature(request, "")) {
        const char *sender = dbus_message_get_sender(request);
        closing = sender && !strcmp(sender, slot->sender);
        reply = closing ? dbus_message_new_method_return(request)
            : dbus_message_new_error(request, DBUS_ERROR_ACCESS_DENIED, "Only the caller can close its request");
    } else if (dbus_message_is_method_call(request, DBUS_INTERFACE_INTROSPECTABLE, "Introspect")
            && dbus_message_has_signature(request, "")) {
        reply = dbus_message_new_method_return(request);
        const char *xml = request_introspection;
        if (reply && !dbus_message_append_args(reply, DBUS_TYPE_STRING, &xml, DBUS_TYPE_INVALID)) {
            dbus_message_unref(reply); reply = NULL;
        }
    } else reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_METHOD, "Unsupported request method");
    if (!reply) return DBUS_HANDLER_RESULT_NEED_MEMORY;
    dbus_bool_t sent = dbus_connection_send(bus, reply, NULL);
    dbus_message_unref(reply);
    /* A closed request receives no Response. Android cannot withdraw an address it already has. */
    if (sent && closing) forget(settings, slot);
    return sent ? DBUS_HANDLER_RESULT_HANDLED : DBUS_HANDLER_RESULT_NEED_MEMORY;
}

/* The reply names the request object; its Response reports Android's dispatch result. */
static DBusMessage *open_uri(MdSettings *settings, DBusMessage *request) {
    static const DBusObjectPathVTable table = {.message_function = request_message};
    DBusMessageIter args;
    const char *parent, *uri;
    if (!dbus_message_has_signature(request, "ssa{sv}") || !dbus_message_iter_init(request, &args))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected parent window, URI and options");
    dbus_message_iter_get_basic(&args, &parent);
    (void)parent; /* Android places the handler; no Linux window is its parent. */
    dbus_message_iter_next(&args);
    dbus_message_iter_get_basic(&args, &uri);
    dbus_message_iter_next(&args);
    const char *token = handle_token(&args);
    if (!token)
        return dbus_message_new_error(request, "org.freedesktop.portal.Error.InvalidArgument", "Invalid request handle");
    if (!md_uri_forwardable(uri))
        return dbus_message_new_error(request, "org.freedesktop.portal.Error.NotAllowed",
                "Only web and mail addresses open in Android");
    MdUriRequest *slot = NULL;
    for (unsigned i = 0; !slot && i < MD_URI_PENDING; i++)
        if (!settings->pending[i].id) slot = settings->pending + i;
    if (!slot) return dbus_message_new_error(request, PORTAL_FAILED, "Too many addresses are waiting for Android");
    while (!++settings->next || pending_request(settings, settings->next, NULL)) { }
    uint32_t id = settings->next;
    char generated[24];
    if (!*token) {
        snprintf(generated, sizeof(generated), "magicdesk%u", (unsigned)id);
        token = generated;
    }
    if (!request_path(request, token, slot->path))
        return dbus_message_new_error(request, "org.freedesktop.portal.Error.InvalidArgument", "Invalid request handle");
    if (!dbus_connection_register_object_path(settings->service.bus, slot->path, &table, settings))
        return dbus_message_new_error(request, PORTAL_FAILED, "The request handle is in use");
    snprintf(slot->sender, sizeof(slot->sender), "%s", dbus_message_get_sender(request));
    slot->id = id;
    if (!settings->open_uri || settings->open_uri(settings->owner, id, uri)) {
        forget(settings, slot);
        return dbus_message_new_error(request, PORTAL_FAILED, "The Android host is unavailable");
    }
    DBusMessage *reply = dbus_message_new_method_return(request);
    const char *handle = slot->path;
    if (reply && !dbus_message_append_args(reply, DBUS_TYPE_OBJECT_PATH, &handle, DBUS_TYPE_INVALID)) {
        dbus_message_unref(reply);
        reply = NULL;
    }
    /* Without a handle the caller cannot see the result; the host's late result is ignored. */
    if (!reply) forget(settings, slot);
    return reply;
}

static DBusHandlerResult message(DBusConnection *bus, DBusMessage *request, void *data) {
    MdSettings *settings = data;
    if (dbus_message_get_type(request) != DBUS_MESSAGE_TYPE_METHOD_CALL) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    DBusMessage *reply;
    const char *path = dbus_message_get_path(request);
    if (!path || strcmp(path, PATH))
        reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_OBJECT, "Unknown object");
    else if (dbus_message_is_method_call(request, OPEN_URI, "OpenURI")) reply = open_uri(settings, request);
    else if (dbus_message_is_method_call(request, SETTINGS, "ReadAll")) reply = read_all(settings, request);
    else if (dbus_message_is_method_call(request, SETTINGS, "ReadOne")) reply = read_one(settings, request, 0);
    else if (dbus_message_is_method_call(request, SETTINGS, "Read")) reply = read_one(settings, request, 1);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_PROPERTIES, "Get")) reply = properties(request, 0);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_PROPERTIES, "GetAll")) reply = properties(request, 1);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_INTROSPECTABLE, "Introspect")
            && dbus_message_has_signature(request, "")) {
        reply = dbus_message_new_method_return(request);
        const char *xml = introspection;
        if (reply && !dbus_message_append_args(reply, DBUS_TYPE_STRING, &xml, DBUS_TYPE_INVALID)) {
            dbus_message_unref(reply); reply = NULL;
        }
    } else reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_METHOD,
            "Only read-only Settings and OpenURI are provided");
    if (!reply) return DBUS_HANDLER_RESULT_NEED_MEMORY;
    dbus_bool_t sent = dbus_connection_send(bus, reply, NULL);
    dbus_message_unref(reply);
    return sent ? DBUS_HANDLER_RESULT_HANDLED : DBUS_HANDLER_RESULT_NEED_MEMORY;
}

int md_settings_open(MdSettings *settings, DBusConnection *bus, unsigned scheme, MdOpenUri open_uri, void *owner) {
    static const DBusObjectPathVTable table = {.message_function = message};
    *settings = (MdSettings){.scheme = scheme, .open_uri = open_uri, .owner = owner};
    return md_service_claim(&settings->service, bus, NAME, PATH, &table, settings);
}

void md_settings_uri_opened(MdSettings *settings, uint32_t request, int opened) {
    MdUriRequest *slot = settings->service.bus && request ? pending_request(settings, request, NULL) : NULL;
    if (slot) respond(settings, slot, opened ? 0 : 2);
}

void md_settings_close(MdSettings *settings) {
    if (!settings->service.bus) return;
    for (unsigned i = 0; i < MD_URI_PENDING; i++)
        if (settings->pending[i].id) respond(settings, settings->pending + i, 2);
    md_service_drop(&settings->service);
}

void md_settings_changed(MdSettings *settings, unsigned scheme) {
    if (!settings->service.bus || settings->scheme == scheme) return;
    settings->scheme = scheme;
    for (unsigned i = 0; i < 2; i++) {
        DBusMessage *signal = dbus_message_new_signal(PATH, SETTINGS, "SettingChanged");
        if (!signal) continue;
        DBusMessageIter root;
        dbus_message_iter_init_append(signal, &root);
        if (dbus_message_iter_append_basic(&root, DBUS_TYPE_STRING, &entries[i].space)
                && dbus_message_iter_append_basic(&root, DBUS_TYPE_STRING, &entries[i].key)
                && value(&root, entries + i, scheme)) dbus_connection_send(settings->service.bus, signal, NULL);
        dbus_message_unref(signal);
    }
}
