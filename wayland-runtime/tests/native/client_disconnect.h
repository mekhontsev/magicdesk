#ifndef MDW_TEST_CLIENT_DISCONNECT_H
#define MDW_TEST_CLIENT_DISCONNECT_H

#include "wayland_internal.h"
#include <assert.h>

static inline void dispatch_until_clients_disconnect(MdwServer *server) {
    // EVENT_WAIT: a client may still need replies after its last window closes.
    // Its socket disconnect ends dispatch; CTest bounds a stalled client.
    while (!wl_list_empty(wl_display_get_client_list(server->display)))
        assert(mdw_server_dispatch(server, -1) >= 0);
}

#endif
