#include <gtk/gtk.h>
#include <errno.h>
#include <fcntl.h>
#include <glib/gstdio.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

static GtkTargetEntry file_types[] = {{"text/uri-list", 0, 0}};
static void file_data(GtkWidget *widget, GdkDragContext *context, GtkSelectionData *selection,
        guint info, guint time, gpointer path) {
    (void)widget; (void)context; (void)info; (void)time;
    gchar *uri = g_filename_to_uri(path, NULL, NULL);
    gchar *uris[] = {uri, NULL};
    gtk_selection_data_set_uris(selection, uris);
    g_free(uri);
}
static gboolean file_receipt(const gchar *uri) {
    gchar *host = NULL;
    gchar *path = g_filename_from_uri(uri, &host, NULL);
    int fd = path && (!host || !g_ascii_strcasecmp(host, "localhost"))
            ? g_open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC, 0) : -1;
    g_free(path); g_free(host);
    if (fd < 0) return FALSE;
    struct stat info;
    gboolean ok = fstat(fd, &info) == 0 && S_ISREG(info.st_mode);
    GChecksum *hash = g_checksum_new(G_CHECKSUM_SHA256);
    guint64 size = 0;
    guchar buffer[65536];
    while (ok) {
        ssize_t n = read(fd, buffer, sizeof(buffer));
        if (n == 0) break;
        if (n < 0) { if (errno == EINTR) continue; ok = FALSE; break; }
        g_checksum_update(hash, buffer, n);
        size += (guint64)n;
    }
    close(fd);
    if (ok) printf("FILE:%" G_GUINT64_FORMAT ":%s\n", size, g_checksum_get_string(hash));
    g_checksum_free(hash);
    return ok;
}
static gboolean drop_files(GtkWidget *widget, GdkDragContext *context, gint x, gint y,
        guint time, gpointer data) {
    (void)x; (void)y; (void)data;
    GdkAtom target = gtk_drag_dest_find_target(widget, context, NULL);
    if (target == GDK_NONE) return FALSE;
    gtk_drag_get_data(widget, context, target, time);
    return TRUE;
}
static void files_received(GtkWidget *widget, GdkDragContext *context, gint x, gint y,
        GtkSelectionData *selection, guint info, guint time, gpointer data) {
    (void)widget; (void)x; (void)y; (void)info; (void)data;
    gchar **uris = gtk_selection_data_get_uris(selection);
    gboolean ok = uris && uris[0];
    for (int i = 0; uris && uris[i]; ++i) {
        if (!file_receipt(uris[i])) { ok = FALSE; break; }
    }
    fflush(stdout); g_strfreev(uris);
    gtk_drag_finish(context, ok, FALSE, time);
}

static void changed(GtkEditable *entry, gpointer data) {
    (void)data;
    printf("TEXT:%s\n", gtk_entry_get_text(GTK_ENTRY(entry)));
    fflush(stdout);
}
static gboolean scrolled(GtkWidget *widget, GdkEventScroll *event, gpointer data) {
    (void)widget; (void)data;
    gdouble x, y;
    if (gdk_event_get_scroll_deltas((GdkEvent *)event, &x, &y)) {
        printf("SCROLL:%.4f:%.4f\n", x, y);
        fflush(stdout);
    }
    return FALSE;
}
static void fullscreen(GtkButton *button, gpointer data) {
    (void)button;
    gtk_window_fullscreen(GTK_WINDOW(data));
}
static void minimize(GtkButton *button, gpointer data) {
    (void)button;
    gtk_window_iconify(GTK_WINDOW(data));
}
static gboolean key(GtkWidget *widget, GdkEventKey *event, gpointer data) {
    (void)data;
    if (event->keyval != GDK_KEY_Escape) return FALSE;
    gtk_window_unfullscreen(GTK_WINDOW(widget));
    return TRUE;
}
static gboolean closing(GtkWidget *window, GdkEvent *event, gpointer data) {
    (void)event; (void)data;
    GtkWidget *dialog = gtk_message_dialog_new(GTK_WINDOW(window), GTK_DIALOG_MODAL,
        GTK_MESSAGE_QUESTION, GTK_BUTTONS_OK_CANCEL, "Close test window?");
    int response = gtk_dialog_run(GTK_DIALOG(dialog));
    gtk_widget_destroy(dialog);
    return response != GTK_RESPONSE_OK;
}
int main(int argc, char **argv) {
    if (argc == 3 && !g_strcmp0(argv[1], "--file-receipt")) return file_receipt(argv[2]) ? 0 : 1;
    gtk_init(&argc, &argv);
    GtkWidget *window = gtk_window_new(GTK_WINDOW_TOPLEVEL);
    gtk_window_set_title(GTK_WINDOW(window), "Wayland interaction");
    gtk_window_set_default_size(GTK_WINDOW(window), 600, 360);
    GtkWidget *box = gtk_box_new(GTK_ORIENTATION_VERTICAL, 12);
    gtk_container_set_border_width(GTK_CONTAINER(box), 20);
    gtk_container_add(GTK_CONTAINER(window), box);
    GtkWidget *entry = gtk_entry_new();
    gtk_entry_set_placeholder_text(GTK_ENTRY(entry), "IME and clipboard");
    gtk_box_pack_start(GTK_BOX(box), entry, FALSE, FALSE, 0);
    GtkWidget *text = gtk_text_view_new();
    gtk_widget_add_events(text, GDK_SCROLL_MASK | GDK_SMOOTH_SCROLL_MASK);
    g_signal_connect(text, "scroll-event", G_CALLBACK(scrolled), NULL);
    gtk_text_buffer_set_text(gtk_text_view_get_buffer(GTK_TEXT_VIEW(text)), "Select, copy and drag this text.", -1);
    gtk_box_pack_start(GTK_BOX(box), text, TRUE, TRUE, 0);
    GtkWidget *files = gtk_button_new_with_label(argc > 1 ? "Drag file / drop file here" : "Drop file here");
    gtk_drag_dest_set(files, GTK_DEST_DEFAULT_MOTION | GTK_DEST_DEFAULT_HIGHLIGHT, file_types, 1, GDK_ACTION_COPY);
    g_signal_connect(files, "drag-drop", G_CALLBACK(drop_files), NULL);
    g_signal_connect(files, "drag-data-received", G_CALLBACK(files_received), NULL);
    if (argc > 1) {
        gtk_drag_source_set(files, GDK_BUTTON1_MASK, file_types, 1, GDK_ACTION_COPY);
        g_signal_connect(files, "drag-data-get", G_CALLBACK(file_data), argv[1]);
    }
    gtk_box_pack_start(GTK_BOX(box), files, FALSE, FALSE, 0);
    GtkWidget *button = gtk_button_new_with_label("Fullscreen");
    gtk_box_pack_start(GTK_BOX(box), button, FALSE, FALSE, 0);
    g_signal_connect(entry, "changed", G_CALLBACK(changed), NULL);
    g_signal_connect(button, "clicked", G_CALLBACK(fullscreen), window);
    GtkWidget *minimize_button = gtk_button_new_with_label("Minimize");
    gtk_box_pack_start(GTK_BOX(box), minimize_button, FALSE, FALSE, 0);
    g_signal_connect(minimize_button, "clicked", G_CALLBACK(minimize), window);
    g_signal_connect(window, "key-press-event", G_CALLBACK(key), NULL);
    g_signal_connect(window, "delete-event", G_CALLBACK(closing), NULL);
    g_signal_connect(window, "destroy", G_CALLBACK(gtk_main_quit), NULL);
    gtk_widget_show_all(window);
    gtk_main();
}
