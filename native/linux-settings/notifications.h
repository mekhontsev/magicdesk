#pragma once
#include "bus_service.h"
#include <stddef.h>
#include <stdint.h>

/* org.freedesktop.Notifications for one application session bus. The Android host shows each
 * notification and reports invoked actions and dismissals, which become the usual signals. */
#define MD_NOTIFY_APP_BYTES 128
#define MD_NOTIFY_SUMMARY_BYTES 1024
#define MD_NOTIFY_BODY_BYTES 4096
#define MD_NOTIFY_BUTTONS 3
#define MD_NOTIFY_ACTION_BYTES 128
/* Encoded payloads never exceed this size. */
#define MD_NOTIFY_FRAME_BYTES 8192
/* Frame flags. */
#define MD_NOTIFY_RESIDENT 1u
#define MD_NOTIFY_DEFAULT_ACTION 2u
#define MD_NOTIFY_SILENT 4u

typedef struct {
    uint32_t id; unsigned urgency, flags; int32_t timeout;
    const char *app, *summary, *body;
    unsigned buttons; const char *keys[MD_NOTIFY_BUTTONS], *labels[MD_NOTIFY_BUTTONS];
} MdNotification;
typedef int (*MdNotify)(void *owner, const MdNotification *notification);
typedef int (*MdNotifyClose)(void *owner, uint32_t id);
typedef struct {
    MdBusService service; uint32_t next;
    MdNotify notify; MdNotifyClose close; void *owner;
} MdNotifications;

/* 1 when this bus had no notification server, 0 when one exists (it keeps its name), -1 on failure. */
int md_notifications_open(MdNotifications *notifications, DBusConnection *bus,
        MdNotify notify, MdNotifyClose close, void *owner);
/* Host events; ignored when this bus has another notification server. */
void md_notifications_action(MdNotifications *notifications, uint32_t id, const char *key);
void md_notifications_closed(MdNotifications *notifications, uint32_t id, unsigned reason);
/* Big-endian payload: id u32, urgency u8, flags u8, timeout i32, app/summary/body as u16-length
 * UTF-8, then a button count and each key and label as u8-length UTF-8. Text is truncated at
 * character boundaries to the limits above. Returns the length, or 0 if {@code size} is too small. */
size_t md_notification_encode(const MdNotification *notification, unsigned char *out, size_t size);
