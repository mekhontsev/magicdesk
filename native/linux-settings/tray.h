#pragma once
#include "bus_service.h"
#include <stddef.h>
#include <stdint.h>

/* org.kde.StatusNotifierWatcher, and the host behind it, for one application session bus. Each
 * registered StatusNotifierItem becomes an Android tray icon; its com.canonical.dbusmenu menu is
 * fetched when it changes, and the host's activations and menu choices return as the usual
 * method calls. Icons are ARGB pixmaps or PNG files from the item's icon theme; SVG icons are not
 * decoded. */
#define MD_TRAY_ITEMS 16
#define MD_TRAY_TEXT_BYTES 256
#define MD_TRAY_TOOLTIP_BYTES 1024
#define MD_TRAY_ID_BYTES 128
/* Pixmaps above this edge are scaled down; PNG files above the byte limit are skipped. */
#define MD_TRAY_PIXMAP_EDGE 64
#define MD_TRAY_PNG_BYTES 49152
#define MD_TRAY_MENU_ENTRIES 96
#define MD_TRAY_MENU_DEPTH 3
#define MD_TRAY_LABEL_BYTES 128
/* Encoded payloads never exceed these sizes. */
#define MD_TRAY_ITEM_FRAME_BYTES 65535
#define MD_TRAY_MENU_FRAME_BYTES 16384

/* Item status. */
#define MD_TRAY_PASSIVE 0u
#define MD_TRAY_ACTIVE 1u
#define MD_TRAY_ATTENTION 2u
/* Item flags. */
#define MD_TRAY_ITEM_IS_MENU 1u
#define MD_TRAY_HAS_MENU 2u
/* Icon formats. */
#define MD_TRAY_ICON_NONE 0u
#define MD_TRAY_ICON_ARGB 1u
#define MD_TRAY_ICON_PNG 2u
/* Host actions. */
#define MD_TRAY_ACTIVATE 1u
#define MD_TRAY_SECONDARY 2u
#define MD_TRAY_CONTEXT 3u
#define MD_TRAY_SCROLL_UP 4u
#define MD_TRAY_SCROLL_DOWN 5u
/* Menu entry flags. */
#define MD_TRAY_ENTRY_ENABLED 1u
#define MD_TRAY_ENTRY_SEPARATOR 2u
#define MD_TRAY_ENTRY_CHECK 4u
#define MD_TRAY_ENTRY_RADIO 8u
#define MD_TRAY_ENTRY_CHECKED 16u
#define MD_TRAY_ENTRY_SUBMENU 32u

/* Independent from portal and notification frames in main.c. */
#define MD_TRAY_FRAME_ITEM 6
#define MD_TRAY_FRAME_REMOVED 7
#define MD_TRAY_FRAME_MENU 8

typedef int (*MdTraySend)(void *owner, unsigned char kind, const unsigned char *payload, size_t length);
typedef struct MdTrayItem MdTrayItem;
typedef struct {
    MdBusService service;
    MdTraySend send; void *owner;
    uint32_t next;
    MdTrayItem *items[MD_TRAY_ITEMS];
} MdTray;

/* 1 when this bus had no watcher, 0 when one exists (it keeps its name), -1 on failure. */
int md_tray_open(MdTray *tray, DBusConnection *bus, MdTraySend send, void *owner);
/* Host events for item {@code id}; unknown items are ignored. */
void md_tray_action(MdTray *tray, uint32_t id, unsigned action);
/* The host showed the item's menu: lazily populated menus refresh now. */
void md_tray_menu_shown(MdTray *tray, uint32_t id);
void md_tray_menu_event(MdTray *tray, uint32_t id, int32_t entry);
void md_tray_close(MdTray *tray);
