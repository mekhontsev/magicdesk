/* Check Present's cadence, target ordering and earliest pixmap completion. */
#undef NDEBUG
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <xcb/present.h>
#include <xcb/randr.h>

static double rate(xcb_connection_t *c, xcb_window_t root) {
    xcb_randr_get_screen_resources_current_reply_t *r = xcb_randr_get_screen_resources_current_reply(
        c, xcb_randr_get_screen_resources_current(c, root), NULL);
    assert(r && r->num_crtcs);
    xcb_randr_crtc_t crtc = xcb_randr_get_screen_resources_current_crtcs(r)[0];
    xcb_randr_get_crtc_info_reply_t *info = xcb_randr_get_crtc_info_reply(
        c, xcb_randr_get_crtc_info(c, crtc, r->config_timestamp), NULL);
    assert(info && info->mode);
    xcb_randr_mode_info_t *modes = xcb_randr_get_screen_resources_current_modes(r);
    double hz = 0;
    for (unsigned i = 0; i < r->num_modes; i++) {
        xcb_randr_mode_info_t m = modes[i];
        if (m.id == info->mode) hz = (double)m.dot_clock / m.htotal / m.vtotal;
    }
    free(info);
    free(r);
    assert(hz > 0);
    return hz;
}

int main(void) {
    xcb_connection_t *c = xcb_connect(NULL, NULL);
    assert(!xcb_connection_has_error(c));
    xcb_screen_t *screen = xcb_setup_roots_iterator(xcb_get_setup(c)).data;
    xcb_window_t window = xcb_generate_id(c);
    uint16_t width = screen->width_in_pixels, height = screen->height_in_pixels;
    xcb_create_window(c, XCB_COPY_FROM_PARENT, window, screen->root, 0, 0, width, height, 0,
        XCB_WINDOW_CLASS_INPUT_OUTPUT, screen->root_visual, XCB_CW_BACK_PIXEL, &screen->white_pixel);
    xcb_present_select_input(c, xcb_generate_id(c), window, XCB_PRESENT_EVENT_MASK_COMPLETE_NOTIFY);
    static const char title[] = "Present";
    xcb_change_property(c, XCB_PROP_MODE_REPLACE, window, XCB_ATOM_WM_NAME,
        XCB_ATOM_STRING, 8, sizeof(title) - 1, title);
    xcb_map_window(c, window);
    xcb_present_notify_msc(c, window, 1, 0, 0, 0);
    xcb_flush(c);
    uint64_t start = 0, first = 0, target = 0;
    uint32_t expected = 1;
    double hz = 0, measured = 0;
    for (;;) {
        xcb_generic_event_t *event = xcb_wait_for_event(c);
        assert(event && event->response_type);
        if (event->response_type == XCB_GE_GENERIC) {
            xcb_present_complete_notify_event_t *e = (void *)event;
            assert(e->event_type == XCB_PRESENT_COMPLETE_NOTIFY);
            assert(e->serial == expected);
            ++expected;
            if (e->serial == 1) {
                start = e->ust;
                first = e->msc;
                hz = rate(c, screen->root);
                // Submit in reverse deadline order. A stalled server may
                // deliver both at one MSC, but must service the nearer one first.
                xcb_present_notify_msc(c, window, 3, first + 60, 0, 0);
                xcb_present_notify_msc(c, window, 2, first + 20, 0, 0);
                xcb_flush(c);
            } else if (e->serial == 2) {
                assert(e->kind == XCB_PRESENT_COMPLETE_KIND_NOTIFY_MSC && e->msc >= first + 20);
            } else if (e->serial == 3) {
                assert(e->kind == XCB_PRESENT_COMPLETE_KIND_NOTIFY_MSC && e->msc >= first + 60 && e->ust > start);
                measured = 1e6 * (e->msc - first) / (e->ust - start);
                printf("RandR %.2f Hz, Present %.2f Hz\n", hz, measured);
                fflush(stdout);
                target = e->msc + 4;
                xcb_pixmap_t pixmap = xcb_generate_id(c);
                xcb_create_pixmap(c, screen->root_depth, pixmap, window, width, height);
                xcb_present_pixmap(c, window, pixmap, 4, XCB_NONE, XCB_NONE, 0, 0,
                    XCB_NONE, XCB_NONE, XCB_NONE, 0, target, 0, 0, 0, NULL);
                xcb_flush(c);
            } else {
                assert(e->serial == 4 && e->kind == XCB_PRESENT_COMPLETE_KIND_PIXMAP);
                printf("Present mode=%u target=%llu completed=%llu\n", e->mode,
                    (unsigned long long)target, (unsigned long long)e->msc);
                fflush(stdout);
                assert(e->msc >= target);
                free(event);
                xcb_disconnect(c);
                return fabs(measured - hz) < hz * .1 ? EXIT_SUCCESS : EXIT_FAILURE;
            }
        }
        free(event);
    }
}
