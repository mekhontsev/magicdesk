#include "bus_service.h"

int md_service_claim(MdBusService *service, DBusConnection *bus, const char *name,
        const char *path, const DBusObjectPathVTable *table, void *owner) {
    if (!dbus_connection_register_object_path(bus, path, table, owner)) return -1;
    int reply = dbus_bus_request_name(bus, name,
            DBUS_NAME_FLAG_DO_NOT_QUEUE | DBUS_NAME_FLAG_ALLOW_REPLACEMENT, NULL);
    if (reply != DBUS_REQUEST_NAME_REPLY_PRIMARY_OWNER) {
        dbus_connection_unregister_object_path(bus, path);
        return reply < 0 ? -1 : 0;
    }
    *service = (MdBusService){bus, name, path};
    return 1;
}

void md_service_drop(MdBusService *service) {
    if (!service->bus) return;
    dbus_connection_unregister_object_path(service->bus, service->path);
    *service = (MdBusService){0};
}
