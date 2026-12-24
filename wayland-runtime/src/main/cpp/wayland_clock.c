#include "wayland_clock.h"
#include <stdlib.h>
#include <stdio.h>
#include <time.h>
#include <wlr/backend/interface.h>
#include <wlr/interfaces/wlr_output.h>
#include <wlr/render/swapchain.h>
#include <wlr/types/wlr_buffer.h>
#include <wlr/types/wlr_output_layer.h>

struct Clock {
    struct wlr_backend base;
    struct wl_event_loop *loop;
    struct wl_event_source *timer;
    struct wl_list outputs;
    struct wl_listener loop_destroy;
    void (*request)(void *);
    void *context;
    uint64_t sequence;
    unsigned next_output;
    int refresh;
    int64_t deadline;
    struct Output *ticking;
    bool armed, started;
};

struct Output {
    struct wlr_output base;
    struct Clock *clock;
    struct wl_list link;
    struct wl_listener needs_frame;
    struct wl_event_source *present;
    uint32_t present_sequence;
    uint64_t scheduled;
    int refresh;
    int64_t deadline;
};

static int64_t monotonic_ns(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (int64_t)now.tv_sec * 1000000000 + now.tv_nsec;
}

int mdw_clock_refresh(struct wlr_output *base) {
    struct Output *output = wl_container_of(base, output, base);
    return output->refresh ? output->refresh : output->clock->refresh;
}

static int64_t period(struct Output *output) {
    int rate = mdw_clock_refresh(&output->base);
    return (1000000000000LL + rate / 2) / rate;
}

static bool uses_host(struct Output *output) {
    return output->clock->request && mdw_clock_refresh(&output->base) == output->clock->refresh;
}

static void arm(struct Output *output) {
    struct Clock *clock = output->clock;
    if (uses_host(output)) {
        if (!clock->armed) {
            clock->armed = true;
            clock->request(clock->context);
        }
        return;
    }
    if (clock->deadline && output->deadline && output->deadline >= clock->deadline) return;
    int64_t now = monotonic_ns();
    if (!output->deadline) output->deadline = now;
    if (clock->deadline && output->deadline >= clock->deadline) return;
    clock->deadline = output->deadline;
    int64_t remaining = clock->deadline - now;
    /* EVENT_WAIT: earliest independent output deadline; no periodic wakeups. */
    wl_event_source_timer_update(clock->timer, remaining > 0 ? (remaining + 999999) / 1000000 : 1);
}

static void schedule(struct Output *output) {
    if (output->scheduled) return;
    output->scheduled = ++output->clock->sequence;
    arm(output);
}

static void unschedule(struct Output *output) {
    struct Clock *clock = output->clock;
    output->scheduled = 0;
    if (!clock->deadline || output->deadline != clock->deadline) return;
    clock->deadline = 0;
    wl_event_source_timer_update(clock->timer, 0);
    struct Output *other;
    wl_list_for_each(other, &clock->outputs, link)
        if (other->scheduled && !uses_host(other)) arm(other);
}

static void needs_frame(struct wl_listener *listener, void *data) {
    (void)data;
    struct Output *output = wl_container_of(listener, output, needs_frame);
    if (output->base.enabled) schedule(output);
}

static void present(void *data) {
    struct Output *output = data;
    output->present = NULL;
    struct wlr_output_event_present event = {
        .commit_seq = output->present_sequence, .presented = true,
        .refresh = period(output),
    };
    wlr_output_send_present(&output->base, &event);
}

static bool test(struct wlr_output *base, const struct wlr_output_state *state) {
    (void)base;
    uint32_t supported = WLR_OUTPUT_STATE_BACKEND_OPTIONAL | WLR_OUTPUT_STATE_BUFFER |
        WLR_OUTPUT_STATE_ENABLED | WLR_OUTPUT_STATE_MODE;
    if (state->committed & ~supported) return false;
    if ((state->committed & WLR_OUTPUT_STATE_MODE) && state->mode_type != WLR_OUTPUT_STATE_MODE_CUSTOM) return false;
    if (state->committed & WLR_OUTPUT_STATE_LAYERS)
        for (size_t i = 0; i < state->layers_len; ++i) state->layers[i].accepted = true;
    return true;
}

static bool commit(struct wlr_output *base, const struct wlr_output_state *state) {
    struct Output *output = wl_container_of(base, output, base);
    if (!test(base, state)) return false;
    bool enabled = state->committed & WLR_OUTPUT_STATE_ENABLED ? state->enabled : base->enabled;
    if (enabled) {
        output->present_sequence = base->commit_seq + 1;
        if (!output->present) output->present = wl_event_loop_add_idle(output->clock->loop, present, output);
        schedule(output);
    } else unschedule(output);
    return true;
}

static void output_destroy(struct wlr_output *base) {
    struct Output *output = wl_container_of(base, output, base);
    unschedule(output);
    if (output->present) wl_event_source_remove(output->present);
    wl_list_remove(&output->needs_frame.link);
    wl_list_remove(&output->link);
    wlr_output_lock_attach_render(base, false);
    wlr_output_finish(base);
    free(output);
}

static const struct wlr_output_impl output_impl = {.test = test, .commit = commit, .destroy = output_destroy};

struct wlr_output *mdw_clock_output(struct wlr_backend *base, unsigned width, unsigned height) {
    struct Clock *clock = wl_container_of(base, clock, base);
    struct Output *output = calloc(1, sizeof(*output));
    if (!output) return NULL;
    output->clock = clock;
    struct wlr_output_state state;
    wlr_output_state_init(&state);
    wlr_output_state_set_custom_mode(&state, width, height, clock->refresh);
    wlr_output_init(&output->base, base, &output_impl, clock->loop, &state);
    wlr_output_state_finish(&state);
    output->needs_frame.notify = needs_frame;
    wl_signal_add(&output->base.events.needs_frame, &output->needs_frame);
    wl_list_insert(&clock->outputs, &output->link);
    char name[48];
    snprintf(name, sizeof(name), "MagicDesk-%u", ++clock->next_output);
    wlr_output_set_name(&output->base, name);
    // Android presenters consume our renderer's images, never a client's buffer.
    wlr_output_lock_attach_render(&output->base, true);
    wlr_output_set_description(&output->base, "MagicDesk hosted output");
    if (clock->started) wl_signal_emit_mutable(&base->events.new_output, &output->base);
    return &output->base;
}

static void tick(struct Clock *clock, int64_t time_ns, bool host) {
    uint64_t through = clock->sequence;
    struct Output *output, *next;
    wl_list_for_each_safe(output, next, &clock->outputs, link) {
        if (!output->scheduled || output->scheduled > through || uses_host(output) != host) continue;
        if (!host && output->deadline > time_ns) {
            arm(output);
            continue;
        }
        // Keep sub-millisecond phase across timer rounding, but never catch up
        // missed frames in a burst after backpressure or idle.
        if (!host) {
            int64_t step = period(output);
            output->deadline += step;
            if (output->deadline <= time_ns) output->deadline = time_ns + step;
        }
        output->scheduled = 0;
        clock->ticking = output;
        wlr_output_send_frame(&output->base);
        clock->ticking = NULL;
    }
}

void mdw_clock_tick(struct wlr_backend *base, int64_t time_ns) {
    struct Clock *clock = wl_container_of(base, clock, base);
    if (!clock->armed) return;
    clock->armed = false;
    tick(clock, time_ns, true);
}

bool mdw_clock_frame_ready(struct wlr_output *base) {
    struct Output *output = wl_container_of(base, output, base);
    if (output->clock->ticking == output) return true;
    if (base->enabled) schedule(output);
    return false;
}

static int timer_tick(void *data) {
    struct Clock *clock = data;
    clock->deadline = 0;
    tick(clock, monotonic_ns(), false);
    return 0;
}

bool mdw_clock_commit_geometry(struct wlr_output *native, struct wlr_output_state *state) {
    // This backend consumes no pixels. Attach a modeset buffer without
    // wlroots' implicit GPU clear, independently of any in-flight render.
    if (native->renderer) {
        if (!wlr_output_configure_primary_swapchain(native, state, &native->swapchain)) return false;
        struct wlr_buffer *buffer = wlr_swapchain_acquire(native->swapchain);
        if (!buffer) return false;
        wlr_output_state_set_buffer(state, buffer);
        wlr_buffer_unlock(buffer);
    }
    return wlr_output_commit_state(native, state);
}

static bool apply_refresh(struct Output *output) {
    struct wlr_output *base = &output->base;
    int rate = mdw_clock_refresh(base);
    if (!base->enabled || rate == base->refresh) return true;
    struct wlr_output_state state;
    wlr_output_state_init(&state);
    wlr_output_state_set_custom_mode(&state, base->width, base->height, rate);
    bool ok = mdw_clock_commit_geometry(base, &state);
    wlr_output_state_finish(&state);
    return ok;
}

bool mdw_clock_set_refresh(struct wlr_output *base, int refresh) {
    if (refresh && (refresh < 1000 || refresh > 1000000)) return false;
    struct Output *output = wl_container_of(base, output, base);
    if (output->refresh == refresh) return true;
    bool pending = output->scheduled != 0;
    if (pending) unschedule(output);
    int previous = output->refresh;
    output->refresh = refresh;
    output->deadline = 0;
    bool ok = apply_refresh(output);
    if (!ok) output->refresh = previous;
    if (pending) schedule(output);
    return ok;
}

bool mdw_clock_set_host(struct wlr_backend *base, int refresh, void (*request)(void *), void *context) {
    struct Clock *clock = wl_container_of(base, clock, base);
    if (clock->deadline) wl_event_source_timer_update(clock->timer, 0);
    clock->deadline = 0;
    clock->refresh = refresh >= 1000 && refresh <= 1000000 ? refresh : 60000;
    clock->request = request;
    clock->context = context;
    clock->armed = false;
    bool ok = true;
    struct Output *output;
    wl_list_for_each(output, &clock->outputs, link) {
        // Do not restart the cadence of an unrelated external display.
        if (!output->refresh || uses_host(output)) output->deadline = 0;
        if (!apply_refresh(output)) ok = false;
        if (output->scheduled) arm(output);
    }
    return ok;
}

static bool start(struct wlr_backend *base) {
    struct Clock *clock = wl_container_of(base, clock, base);
    clock->started = true;
    struct Output *output;
    wl_list_for_each(output, &clock->outputs, link)
        wl_signal_emit_mutable(&base->events.new_output, &output->base);
    return true;
}

static void destroy(struct wlr_backend *base) {
    struct Clock *clock = wl_container_of(base, clock, base);
    wlr_backend_finish(base);
    struct Output *output, *next;
    wl_list_for_each_safe(output, next, &clock->outputs, link) wlr_output_destroy(&output->base);
    wl_event_source_remove(clock->timer);
    wl_list_remove(&clock->loop_destroy.link);
    free(clock);
}

static const struct wlr_backend_impl backend_impl = {.start = start, .destroy = destroy};

static void loop_destroy(struct wl_listener *listener, void *data) {
    (void)data;
    struct Clock *clock = wl_container_of(listener, clock, loop_destroy);
    destroy(&clock->base);
}

struct wlr_backend *mdw_clock_create(struct wl_event_loop *loop) {
    struct Clock *clock = calloc(1, sizeof(*clock));
    if (!clock) return NULL;
    clock->loop = loop;
    clock->refresh = 60000;
    clock->timer = wl_event_loop_add_timer(loop, timer_tick, clock);
    if (!clock->timer) { free(clock); return NULL; }
    wlr_backend_init(&clock->base, &backend_impl);
    clock->base.buffer_caps = WLR_BUFFER_CAP_DATA_PTR | WLR_BUFFER_CAP_DMABUF | WLR_BUFFER_CAP_SHM;
    wl_list_init(&clock->outputs);
    clock->loop_destroy.notify = loop_destroy;
    wl_event_loop_add_destroy_listener(loop, &clock->loop_destroy);
    return &clock->base;
}
