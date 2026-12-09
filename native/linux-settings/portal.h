#pragma once
#include "bus_service.h"
#include <stdint.h>

/* The bus implementation belongs to libdbus. This adapter exports read-only settings and
 * OpenURI. OpenURI forwards web and mail addresses to the Android host and answers each
 * request object with the host's dispatch result. */
#define MD_URI_LIMIT 8192
/* Requests awaiting the host's result; further requests fail until one is answered. */
#define MD_URI_PENDING 16
#define MD_URI_PATH_BYTES 512
/* Returns 0 once the host has the request. */
typedef int (*MdOpenUri)(void *owner, uint32_t request, const char *uri);
typedef struct { uint32_t id; char path[MD_URI_PATH_BYTES], sender[256]; } MdUriRequest;
typedef struct {
    MdBusService service; unsigned scheme;
    MdOpenUri open_uri; void *owner; uint32_t next;
    MdUriRequest pending[MD_URI_PENDING];
} MdSettings;
int md_settings_open(MdSettings *settings, DBusConnection *bus, unsigned scheme, MdOpenUri open_uri, void *owner);
void md_settings_changed(MdSettings *settings, unsigned scheme);
/* The host's dispatch result. Requests already answered or closed are ignored. */
void md_settings_uri_opened(MdSettings *settings, uint32_t request, int opened);
/* Answers each pending request as failed, then releases the portal objects. */
void md_settings_close(MdSettings *settings);
/* An http or https address with a host and no user information, or a mailto address,
 * without whitespace or control bytes and within MD_URI_LIMIT bytes. */
int md_uri_forwardable(const char *uri);
