#ifndef MAGICDESK_FRAME_TICKET_H
#define MAGICDESK_FRAME_TICKET_H

#include <stddef.h>
#include <stdint.h>

/* AChoreographer has no cancellation primitive. Only an opaque serial leaves
 * the Looper; revoking a request releases the owner immediately, even if the
 * display stays off. Posting, consumption and revocation run on this Looper. */
struct FrameTicket {
    uintptr_t serial;
    void *owner;
    struct FrameTicket *next;
};

struct FrameInbox {
    struct FrameTicket *pending;
    uintptr_t serial;
};

static inline void *frame_ticket_post(struct FrameInbox *inbox, struct FrameTicket *ticket, void *owner) {
    if (ticket->serial) return NULL;
    if (!++inbox->serial) ++inbox->serial;
    *ticket = (struct FrameTicket){inbox->serial, owner, inbox->pending};
    inbox->pending = ticket;
    return (void *)ticket->serial;
}

static inline void *frame_ticket_take(struct FrameInbox *inbox, void *token) {
    struct FrameTicket **link = &inbox->pending;
    while (*link) {
        struct FrameTicket *ticket = *link;
        if (ticket->serial == (uintptr_t)token) {
            void *owner = ticket->owner;
            *link = ticket->next;
            *ticket = (struct FrameTicket){0};
            return owner;
        }
        link = &ticket->next;
    }
    return NULL;
}

static inline void frame_ticket_cancel(struct FrameInbox *inbox, struct FrameTicket *ticket) {
    if (ticket->serial) frame_ticket_take(inbox, (void *)ticket->serial);
}

#endif
