#pragma once
#include "bus_service.h"

/* The bus implementation belongs to libdbus; this adapter exports only read-only settings. */
typedef struct { MdBusService service; unsigned scheme; } MdSettings;
int md_settings_open(MdSettings *settings, DBusConnection *bus, unsigned scheme);
void md_settings_changed(MdSettings *settings, unsigned scheme);
