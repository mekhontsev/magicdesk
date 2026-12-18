#pragma once
#include "window.h"
#include <xcb/xcb.h>

void x11_drop_open(struct md_window *w, xcb_connection_t *x, xcb_window_t target);
bool x11_drop_event(xcb_generic_event_t *event);
int x11_drop_timeout(void);
int x11_drop_output(void);
void x11_drop_write(void);
void x11_drop_close(void);
