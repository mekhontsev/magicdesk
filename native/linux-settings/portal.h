#pragma once
#include <dbus/dbus.h>

/* The bus implementation belongs to libdbus; this adapter exports read-only settings and
 * forwards web and mail addresses to the Android host. Its filter answers only the portal
 * object, so other objects can share the connection. */
#define MD_URI_LIMIT 8192
typedef int (*MdOpenUri)(void *owner, const char *uri);
typedef struct {
    DBusConnection *bus; unsigned scheme; int replaced;
    MdOpenUri open_uri; void *owner; unsigned requests;
} MdSettings;
/* Accepts http, https and mailto addresses without whitespace or control bytes. */
int md_uri_forwardable(const char *uri);
int md_settings_open(MdSettings *settings, unsigned scheme, MdOpenUri open_uri, void *owner);
void md_settings_changed(MdSettings *settings, unsigned scheme);
void md_settings_close(MdSettings *settings);
