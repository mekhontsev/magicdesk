#include "wayland_internal.h"
#include <stdlib.h>
#include <time.h>
#include <wlr/types/wlr_pointer_constraints_v1.h>
#include <wlr/types/wlr_relative_pointer_v1.h>
#include <wlr/types/wlr_seat.h>
#include <wlr/types/wlr_subcompositor.h>

struct LockTarget {
    struct wlr_pointer_constraint_v1 *constraint;
    double x, y;
};

struct MdwPointer {
    MdwServer *server;
    struct wlr_pointer_constraints_v1 *constraints;
    struct wlr_relative_pointer_manager_v1 *relative;
    struct wlr_pointer_constraint_v1 *constraint;
    MdwOutput *owner;
    struct wl_listener created, focus, destroyed, region;
    uint64_t next_serial, serial;
    enum { READY, REQUESTED, ACTIVE, REFUSED, RELEASED } state;
};

static void listen(struct wl_signal *signal, struct wl_listener *listener,
        void (*notify)(struct wl_listener *, void *)) {
    listener->notify = notify;
    wl_signal_add(signal, listener);
}

static void publish(struct MdwPointer *pointer, uint64_t serial) {
    MdwEvents *events = &pointer->server->events;
    if (pointer->owner && events->pointer_capture)
        events->pointer_capture(events->context, pointer->owner, serial);
}

static void clear(struct MdwPointer *pointer, bool deactivate) {
    struct wlr_pointer_constraint_v1 *constraint = pointer->constraint;
    bool active = pointer->state == ACTIVE;
    if (constraint) {
        wl_list_remove(&pointer->destroyed.link);
        wl_list_remove(&pointer->region.link);
    }
    if (pointer->serial) publish(pointer, 0);
    pointer->constraint = NULL;
    pointer->owner = NULL;
    pointer->serial = 0;
    pointer->state = READY;
    // Deactivation can synchronously destroy a one-shot constraint.
    if (active && deactivate) wlr_pointer_constraint_v1_send_deactivated(constraint);
}

static void destroyed(struct wl_listener *listener, void *data);

static void region_changed(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwPointer *pointer = wl_container_of(listener, pointer, region);
    mdw_pointer_refresh(pointer->server);
}

static struct LockTarget lock_target(struct MdwPointer *pointer, struct wlr_pointer_constraint_v1 *removed) {
    MdwServer *server = pointer->server;
    if (!server->pointer_owner || server->pointer_owner != server->keyboard_owner) return (struct LockTarget){0};
    struct wlr_seat_pointer_state *seat = &server->seat->pointer_state;
    struct wlr_surface *surface = seat->focused_surface;
    double x = seat->sx, y = seat->sy;
    // A client can present its locked surface through nested subsurfaces.
    // Only traverse that role, never popup or transient parents.
    while (surface && surface->mapped) {
        struct wlr_pointer_constraint_v1 *constraint =
            wlr_pointer_constraints_v1_constraint_for_surface(pointer->constraints, surface, server->seat);
        if (constraint && constraint != removed) {
            return (struct LockTarget){constraint, x, y};
        }
        struct wlr_subsurface *sub = wlr_subsurface_try_from_wlr_surface(surface);
        if (!sub) break;
        x += sub->current.x;
        y += sub->current.y;
        surface = sub->parent;
    }
    return (struct LockTarget){0};
}

static bool inside(struct LockTarget target) {
    struct wlr_surface *surface = target.constraint->surface;
    return target.x >= 0 && target.x < surface->current.width &&
        target.y >= 0 && target.y < surface->current.height &&
        pixman_region32_contains_point(&target.constraint->region, (int)target.x, (int)target.y, NULL);
}

static bool awaiting_lock(const struct MdwPointer *pointer) {
    // Visible confinement shadows an ancestor lock, but cannot use hidden Android capture.
    return pointer->constraint && pointer->constraint->type == WLR_POINTER_CONSTRAINT_V1_LOCKED &&
        (pointer->state == READY || pointer->state == REQUESTED);
}

static struct LockTarget refresh(struct MdwPointer *pointer, struct wlr_pointer_constraint_v1 *removed) {
    MdwServer *server = pointer->server;
    struct LockTarget target = lock_target(pointer, removed);
    if (pointer->constraint != target.constraint || (target.constraint && pointer->owner != server->pointer_owner)) {
        bool transfer = target.constraint && target.constraint == pointer->constraint;
        clear(pointer, true);
        if (transfer) target = lock_target(pointer, removed); // A one-shot may have expired.
        if (target.constraint) {
            pointer->constraint = target.constraint;
            pointer->owner = server->pointer_owner;
            listen(&target.constraint->events.destroy, &pointer->destroyed, destroyed);
            listen(&target.constraint->events.set_region, &pointer->region, region_changed);
        }
    }
    if (!awaiting_lock(pointer)) return target;
    bool request = server->events.pointer_capture && inside(target);
    if (request != (pointer->state == REQUESTED)) {
        pointer->state = request ? REQUESTED : READY;
        pointer->serial = request ? ++pointer->next_serial : 0;
        publish(pointer, pointer->serial);
    }
    return target;
}

static void destroyed(struct wl_listener *listener, void *data) {
    struct MdwPointer *pointer = wl_container_of(listener, pointer, destroyed);
    struct wlr_pointer_constraint_v1 *removed = data;
    bool released = pointer->state == RELEASED;
    clear(pointer, false);
    // wlroots still lists the dying constraint during this notification.
    if (!released && removed->surface->mapped && wlr_subsurface_try_from_wlr_surface(removed->surface))
        refresh(pointer, removed);
}

void mdw_pointer_refresh(MdwServer *server) {
    struct MdwPointer *pointer = server->pointer;
    if (pointer && !wl_list_empty(&pointer->constraints->constraints)) refresh(pointer, NULL);
}

void mdw_pointer_moved(MdwServer *server) {
    // Focus and constraint events select the target. Motion within the same
    // surface only matters while a lock can enter or leave its region.
    struct MdwPointer *pointer = server->pointer;
    if (pointer && awaiting_lock(pointer)) refresh(pointer, NULL);
}

void mdw_pointer_refocus(MdwServer *server) {
    struct MdwPointer *pointer = server->pointer;
    // A repeated focus notification can retry a rejection, but must not
    // reclaim a cursor the user released while the window remained focused.
    if (pointer && pointer->state == REFUSED) {
        pointer->state = READY;
        refresh(pointer, NULL);
    }
}

static void created(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwPointer *pointer = wl_container_of(listener, pointer, created);
    mdw_pointer_refresh(pointer->server);
}

static void focus_changed(struct wl_listener *listener, void *data) {
    (void)data;
    struct MdwPointer *pointer = wl_container_of(listener, pointer, focus);
    mdw_pointer_refresh(pointer->server);
}

bool mdw_pointer_locked(MdwServer *server, MdwOutput *output) {
    struct MdwPointer *pointer = server->pointer;
    return pointer && pointer->owner == output && pointer->state == ACTIVE;
}

void mdw_pointer_enter(struct wlr_seat *seat, struct wlr_surface *surface, double x, double y) {
    const struct wlr_seat_pointer_state *state = &seat->pointer_state;
    // notify_enter resets held buttons on a surface change. Within one view
    // the same wl_pointer client still owns the press. Never bypass a grab.
    if (state->button_count && state->focused_surface != surface && state->focused_client &&
            state->focused_client->client == wl_resource_get_client(surface->resource) &&
            !wlr_seat_pointer_has_grab(seat)) {
        wlr_seat_pointer_enter(seat, surface, x, y);
    } else {
        wlr_seat_pointer_notify_enter(seat, surface, x, y);
    }
}

bool mdw_pointer_capture(MdwServer *server, MdwOutput *output, uint64_t serial, bool captured) {
    struct MdwPointer *pointer = server->pointer;
    if (!pointer || !serial || serial != pointer->serial || output != pointer->owner) return false;
    if (captured) {
        if (pointer->state == ACTIVE) return true;
        // Acknowledgements are asynchronous. Recheck the committed geometry
        // and give the locked surface pointer focus before sending locked.
        struct LockTarget target = refresh(pointer, NULL);
        if (serial != pointer->serial) return false;
        if (server->seat->pointer_state.focused_surface != target.constraint->surface) {
            mdw_pointer_enter(server->seat, target.constraint->surface, target.x, target.y);
            if (serial != pointer->serial) return false;
        }
        if (server->seat->pointer_state.focused_surface == target.constraint->surface) {
            pointer->state = ACTIVE;
            wlr_pointer_constraint_v1_send_activated(target.constraint);
            return true;
        }
    }
    bool active = pointer->state == ACTIVE;
    pointer->state = active ? RELEASED : REFUSED;
    pointer->serial = 0;
    publish(pointer, 0);
    if (active) wlr_pointer_constraint_v1_send_deactivated(pointer->constraint);
    return !captured;
}

void mdw_pointer_motion(MdwServer *server, double dx, double dy) {
    if (!server->pointer || (!dx && !dy)) return;
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    wlr_relative_pointer_manager_v1_send_relative_motion(server->pointer->relative, server->seat,
        (uint64_t)now.tv_sec * 1000000 + now.tv_nsec / 1000, dx, dy, dx, dy);
}

bool mdw_pointer_relative(MdwServer *server, MdwOutput *output, uint64_t serial, double dx, double dy) {
    if (!mdw_pointer_locked(server, output) || serial != server->pointer->serial) return false;
    mdw_pointer_motion(server, dx, dy);
    wlr_seat_pointer_notify_frame(server->seat);
    return true;
}

bool mdw_pointer_init(MdwServer *server) {
    struct wlr_pointer_constraints_v1 *constraints = wlr_pointer_constraints_v1_create(server->display);
    struct wlr_relative_pointer_manager_v1 *relative = wlr_relative_pointer_manager_v1_create(server->display);
    if (!constraints || !relative) return false;
    struct MdwPointer *pointer = calloc(1, sizeof(*pointer));
    if (!pointer) return false;
    server->pointer = pointer;
    pointer->server = server;
    pointer->constraints = constraints;
    pointer->relative = relative;
    listen(&constraints->events.new_constraint, &pointer->created, created);
    listen(&server->seat->pointer_state.events.focus_change, &pointer->focus, focus_changed);
    return true;
}

void mdw_pointer_finish(MdwServer *server) {
    struct MdwPointer *pointer = server->pointer;
    if (!pointer) return;
    clear(pointer, true);
    wl_list_remove(&pointer->created.link);
    wl_list_remove(&pointer->focus.link);
    free(pointer);
    server->pointer = NULL;
}
