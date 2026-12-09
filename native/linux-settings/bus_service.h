#pragma once
#include <dbus/dbus.h>

/* Independently owned names on one private connection, each with its own object path. */
typedef struct { DBusConnection *bus; const char *name, *path; } MdBusService;

int md_service_claim(MdBusService *service, DBusConnection *bus, const char *name,
        const char *path, const DBusObjectPathVTable *table, void *owner);
void md_service_drop(MdBusService *service);
