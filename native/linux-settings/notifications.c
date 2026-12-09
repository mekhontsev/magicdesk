#include "notifications.h"
#include <string.h>

#define NAME "org.freedesktop.Notifications"
#define PATH "/org/freedesktop/Notifications"
#define INTERFACE NAME

static const char introspection[] =
    "<node><interface name='org.freedesktop.Notifications'>"
    "<method name='GetCapabilities'><arg type='as' direction='out'/></method>"
    "<method name='Notify'><arg type='s' direction='in'/><arg type='u' direction='in'/>"
    "<arg type='s' direction='in'/><arg type='s' direction='in'/><arg type='s' direction='in'/>"
    "<arg type='as' direction='in'/><arg type='a{sv}' direction='in'/><arg type='i' direction='in'/>"
    "<arg type='u' direction='out'/></method>"
    "<method name='CloseNotification'><arg type='u' direction='in'/></method>"
    "<method name='GetServerInformation'><arg type='s' direction='out'/><arg type='s' direction='out'/>"
    "<arg type='s' direction='out'/><arg type='s' direction='out'/></method>"
    "<signal name='NotificationClosed'><arg type='u'/><arg type='u'/></signal>"
    "<signal name='ActionInvoked'><arg type='u'/><arg type='s'/></signal>"
    "</interface><interface name='org.freedesktop.DBus.Introspectable'>"
    "<method name='Introspect'><arg type='s' direction='out'/></method>"
    "</interface></node>";

static void hints(DBusMessageIter *values, MdNotification *notification) {
    while (dbus_message_iter_get_arg_type(values) == DBUS_TYPE_DICT_ENTRY) {
        DBusMessageIter item, variant;
        const char *key;
        dbus_message_iter_recurse(values, &item);
        dbus_message_iter_get_basic(&item, &key);
        dbus_message_iter_next(&item);
        dbus_message_iter_recurse(&item, &variant);
        int type = dbus_message_iter_get_arg_type(&variant);
        if (!strcmp(key, "urgency") && type == DBUS_TYPE_BYTE) {
            unsigned char urgency;
            dbus_message_iter_get_basic(&variant, &urgency);
            if (urgency <= 2) notification->urgency = urgency;
        } else if ((!strcmp(key, "resident") || !strcmp(key, "suppress-sound")) && type == DBUS_TYPE_BOOLEAN) {
            dbus_bool_t value;
            dbus_message_iter_get_basic(&variant, &value);
            if (value) notification->flags |= key[0] == 'r' ? MD_NOTIFY_RESIDENT : MD_NOTIFY_SILENT;
        }
        dbus_message_iter_next(values);
    }
}

static DBusMessage *notify(MdNotifications *notifications, DBusMessage *request) {
    DBusMessageIter args, actions, values;
    const char *icon;
    dbus_uint32_t replaces;
    MdNotification notification = {.urgency = 1};
    if (!dbus_message_has_signature(request, "susssasa{sv}i") || !dbus_message_iter_init(request, &args))
        return dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected Notify arguments");
    dbus_message_iter_get_basic(&args, &notification.app); dbus_message_iter_next(&args);
    dbus_message_iter_get_basic(&args, &replaces); dbus_message_iter_next(&args);
    /* Android shows the session application's icon; guest icon names and files stay in the guest. */
    dbus_message_iter_get_basic(&args, &icon); dbus_message_iter_next(&args);
    (void)icon;
    dbus_message_iter_get_basic(&args, &notification.summary); dbus_message_iter_next(&args);
    dbus_message_iter_get_basic(&args, &notification.body); dbus_message_iter_next(&args);
    dbus_message_iter_recurse(&args, &actions);
    while (dbus_message_iter_get_arg_type(&actions) == DBUS_TYPE_STRING) {
        const char *key, *label;
        dbus_message_iter_get_basic(&actions, &key);
        dbus_message_iter_next(&actions);
        if (dbus_message_iter_get_arg_type(&actions) != DBUS_TYPE_STRING) break;
        dbus_message_iter_get_basic(&actions, &label);
        dbus_message_iter_next(&actions);
        /* "default" is the notification itself; Android shows up to three buttons. */
        if (!strcmp(key, "default")) notification.flags |= MD_NOTIFY_DEFAULT_ACTION;
        else if (*key && *label && strlen(key) <= MD_NOTIFY_ACTION_BYTES && notification.buttons < MD_NOTIFY_BUTTONS) {
            notification.keys[notification.buttons] = key;
            notification.labels[notification.buttons++] = label;
        }
    }
    dbus_message_iter_next(&args);
    dbus_message_iter_recurse(&args, &values);
    hints(&values, &notification);
    dbus_message_iter_next(&args);
    dbus_message_iter_get_basic(&args, &notification.timeout);
    /* A replacement keeps its identifier, as the specification requires. */
    if (replaces) {
        notification.id = replaces;
        if (replaces > notifications->next) notifications->next = replaces;
    } else {
        if (!++notifications->next) notifications->next = 1;
        notification.id = notifications->next;
    }
    if (!notifications->notify || notifications->notify(notifications->owner, &notification))
        return dbus_message_new_error(request, DBUS_ERROR_FAILED, "The Android host is unavailable");
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (reply && !dbus_message_append_args(reply, DBUS_TYPE_UINT32, &notification.id, DBUS_TYPE_INVALID)) {
        dbus_message_unref(reply);
        return NULL;
    }
    return reply;
}

static DBusMessage *capabilities(DBusMessage *request) {
    static const char *const values[] = {"actions", "body", "persistence"};
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (!reply) return NULL;
    DBusMessageIter root, list;
    dbus_message_iter_init_append(reply, &root);
    dbus_bool_t ok = dbus_message_iter_open_container(&root, DBUS_TYPE_ARRAY, "s", &list);
    for (unsigned i = 0; ok && i < sizeof(values) / sizeof(values[0]); i++)
        ok = dbus_message_iter_append_basic(&list, DBUS_TYPE_STRING, &values[i]);
    if (ok && dbus_message_iter_close_container(&root, &list)) return reply;
    dbus_message_unref(reply);
    return NULL;
}

static DBusMessage *information(DBusMessage *request) {
    const char *name = "MagicDesk", *vendor = "MagicDesk", *version = "1", *specification = "1.2";
    DBusMessage *reply = dbus_message_new_method_return(request);
    if (reply && !dbus_message_append_args(reply, DBUS_TYPE_STRING, &name, DBUS_TYPE_STRING, &vendor,
            DBUS_TYPE_STRING, &version, DBUS_TYPE_STRING, &specification, DBUS_TYPE_INVALID)) {
        dbus_message_unref(reply);
        return NULL;
    }
    return reply;
}

static DBusHandlerResult message(DBusConnection *bus, DBusMessage *request, void *data) {
    MdNotifications *notifications = data;
    if (dbus_message_get_type(request) != DBUS_MESSAGE_TYPE_METHOD_CALL) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;
    DBusMessage *reply;
    dbus_uint32_t closed = 0;
    if (dbus_message_is_method_call(request, INTERFACE, "Notify")) reply = notify(notifications, request);
    else if (dbus_message_is_method_call(request, INTERFACE, "CloseNotification")) {
        if (!dbus_message_get_args(request, NULL, DBUS_TYPE_UINT32, &closed, DBUS_TYPE_INVALID) || !closed)
            reply = dbus_message_new_error(request, DBUS_ERROR_INVALID_ARGS, "Expected a notification identifier");
        else if (!notifications->close || notifications->close(notifications->owner, closed))
            reply = dbus_message_new_error(request, DBUS_ERROR_FAILED, "The Android host is unavailable");
        else reply = dbus_message_new_method_return(request);
    } else if (dbus_message_is_method_call(request, INTERFACE, "GetCapabilities")
            && dbus_message_has_signature(request, "")) reply = capabilities(request);
    else if (dbus_message_is_method_call(request, INTERFACE, "GetServerInformation")
            && dbus_message_has_signature(request, "")) reply = information(request);
    else if (dbus_message_is_method_call(request, DBUS_INTERFACE_INTROSPECTABLE, "Introspect")
            && dbus_message_has_signature(request, "")) {
        reply = dbus_message_new_method_return(request);
        const char *xml = introspection;
        if (reply && !dbus_message_append_args(reply, DBUS_TYPE_STRING, &xml, DBUS_TYPE_INVALID)) {
            dbus_message_unref(reply); reply = NULL;
        }
    } else reply = dbus_message_new_error(request, DBUS_ERROR_UNKNOWN_METHOD, "Unsupported notification method");
    if (!reply) return DBUS_HANDLER_RESULT_NEED_MEMORY;
    dbus_bool_t sent = dbus_connection_send(bus, reply, NULL);
    /* The closing application learns it through the same signal as every other client. */
    if (sent && closed && dbus_message_get_type(reply) == DBUS_MESSAGE_TYPE_METHOD_RETURN)
        md_notifications_closed(notifications, closed, 3);
    dbus_message_unref(reply);
    return sent ? DBUS_HANDLER_RESULT_HANDLED : DBUS_HANDLER_RESULT_NEED_MEMORY;
}

int md_notifications_open(MdNotifications *notifications, DBusConnection *bus,
        MdNotify notify, MdNotifyClose close, void *owner) {
    static const DBusObjectPathVTable table = {.message_function = message};
    *notifications = (MdNotifications){.notify = notify, .close = close, .owner = owner};
    DBusError error = DBUS_ERROR_INIT;
    /* The object exists before the name, so no request can arrive without its handler. */
    if (!dbus_connection_try_register_object_path(bus, PATH, &table, notifications, &error)) {
        dbus_error_free(&error);
        return -1;
    }
    int result = dbus_bus_request_name(bus, NAME, DBUS_NAME_FLAG_DO_NOT_QUEUE | DBUS_NAME_FLAG_ALLOW_REPLACEMENT, &error);
    dbus_error_free(&error);
    if (result != DBUS_REQUEST_NAME_REPLY_PRIMARY_OWNER) {
        dbus_connection_unregister_object_path(bus, PATH);
        return result < 0 ? -1 : 0;
    }
    notifications->bus = bus;
    return 1;
}

static void emit(MdNotifications *notifications, const char *member, int type, const void *value, uint32_t id) {
    if (!notifications->bus) return;
    DBusMessage *signal = dbus_message_new_signal(PATH, INTERFACE, member);
    if (!signal) return;
    if (dbus_message_append_args(signal, DBUS_TYPE_UINT32, &id, type, value, DBUS_TYPE_INVALID))
        dbus_connection_send(notifications->bus, signal, NULL);
    dbus_message_unref(signal);
}

void md_notifications_action(MdNotifications *notifications, uint32_t id, const char *key) {
    if (id && *key && dbus_validate_utf8(key, NULL)) emit(notifications, "ActionInvoked", DBUS_TYPE_STRING, &key, id);
}

void md_notifications_closed(MdNotifications *notifications, uint32_t id, unsigned reason) {
    dbus_uint32_t value = reason;
    if (id && reason >= 1 && reason <= 4) emit(notifications, "NotificationClosed", DBUS_TYPE_UINT32, &value, id);
}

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

size_t md_notification_encode(const MdNotification *notification, unsigned char *out, size_t size) {
    size_t at = 0;
    if (put(out, size, &at, notification->id, 4) || put(out, size, &at, notification->urgency, 1)
            || put(out, size, &at, notification->flags, 1) || put(out, size, &at, (uint32_t)notification->timeout, 4)
            || put_text(out, size, &at, notification->app, MD_NOTIFY_APP_BYTES, 2)
            || put_text(out, size, &at, notification->summary, MD_NOTIFY_SUMMARY_BYTES, 2)
            || put_text(out, size, &at, notification->body, MD_NOTIFY_BODY_BYTES, 2)
            || put(out, size, &at, notification->buttons, 1)) return 0;
    for (unsigned i = 0; i < notification->buttons; i++)
        if (put_text(out, size, &at, notification->keys[i], MD_NOTIFY_ACTION_BYTES, 1)
                || put_text(out, size, &at, notification->labels[i], MD_NOTIFY_ACTION_BYTES, 1)) return 0;
    return at;
}
