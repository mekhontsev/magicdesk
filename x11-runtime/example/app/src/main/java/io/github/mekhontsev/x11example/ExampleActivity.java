package io.github.mekhontsev.x11example;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.RemoteException;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.mekhontsev.magicdesk.x11.IX11Owner;
import io.github.mekhontsev.magicdesk.x11.IX11Server;
import io.github.mekhontsev.magicdesk.x11.X11Session;
import io.github.mekhontsev.magicdesk.x11.X11Server;
import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal embedding example: two outputs may share a server or use independent servers. */
public final class ExampleActivity extends Activity {
    private final Map<String, Connection> connections = new LinkedHashMap<>();
    private String token;
    private boolean registered;

    // Each retained server receives its own host. This example presents neither URIs nor notifications.
    private static IX11Owner hostFor(IX11Server server) {
        return new IX11Owner.Stub() {
            @Override public void openUri(int peer, int request, String uri) throws RemoteException {
                server.uriOpened(peer, request, false);
            }
            @Override public void postNotification(int peer, int id, int urgency, int flags, int timeout,
                    String app, String summary, String body, String[] actions) { }
            @Override public void withdrawNotification(int peer, int id) { }
            @Override public void notificationPeerClosed(int peer) { }
            @Override public void trayItem(int peer, byte[] item) { }
            @Override public void trayMenu(int peer, byte[] menu) { }
            @Override public void trayRemoved(int peer, int id) { }
            @Override public void trayPeerClosed(int peer) { }
        };
    }

    private final class Connection {
        final Map<Integer, Pane> panes = new LinkedHashMap<>();
        final X11Session session = new X11Session(io.github.mekhontsev.magicdesk.hosted.HostedRenderer.AUTOMATIC,
                getMainExecutor(), new X11Session.Listener() {
            @Override public void onFrame(X11Session.Output output, int width, int height, boolean available) {
                Pane pane = panes.get(output.id());
                if (pane != null) {
                    pane.frameWidth = available ? width : 0;
                    pane.frameHeight = available ? height : 0;
                    if (!available) pane.buttons = 0;
                    pane.status.setText(pane.name + (available ? " / " + width + " x " + height : " / unmapped"));
                }
            }
            @Override public void onDisconnected() {
                for (Pane pane : panes.values()) {
                    pane.resetFrame();
                    pane.status.setText(pane.name + " / disconnected");
                }
            }
        });
        IX11Server server;
    }

    private final BroadcastReceiver ready = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!token.equals(intent.getStringExtra("token"))) return;
            Connection connection = connections.get(intent.getStringExtra("session"));
            Bundle bundle = intent.getExtras();
            if (connection == null || bundle == null) return;
            IX11Server server = IX11Server.Stub.asInterface(bundle.getBinder("server"));
            if (server == null) return;
            try {
                if ("attach".equals(intent.getStringExtra("phase"))) {
                    if (connection.server != null) return;
                    server.retain(hostFor(server));
                    connection.server = server;
                } else if ("ready".equals(intent.getStringExtra("phase")) && connection.server != null &&
                        server.asBinder().equals(connection.server.asBinder())) {
                    connection.session.connect(server.openConnection());
                }
            } catch (RemoteException | RuntimeException e) {
                for (Pane pane : connection.panes.values()) pane.status.setText(pane.name + " / " + e);
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        token = getIntent().getStringExtra("token");
        if (token == null || token.length() < 24) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(layout);
        registerReceiver(ready, new IntentFilter(X11Server.ACTION), RECEIVER_EXPORTED);
        registered = true;
        for (String name : new String[] {"left", "right"}) {
            String identity = getIntent().getStringExtra(name + "Session");
            if (identity == null) identity = name;
            Connection connection = connections.get(identity);
            if (connection == null) {
                connection = new Connection();
                connections.put(identity, connection);
            }
            String window = getIntent().getStringExtra(name + "Window");
            X11Session.Output output = connection.session.openOutput(window == null ? 0 : Long.decode(window));
            Pane pane = new Pane(name + " / " + identity, output);
            connection.panes.put(output.id(), pane);
            layout.addView(pane, new LinearLayout.LayoutParams(-1, 0, 1));
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!token.equals(intent.getStringExtra("token"))) return;
        Connection connection = connections.get(intent.getStringExtra("session"));
        if (connection == null || connection.server == null) return;
        String command = intent.getStringExtra("command");
        try {
            if ("reconnect".equals(command)) connection.session.connect(connection.server.openConnection());
            else if ("stop".equals(command)) connection.server.stop();
            else if ("recreate".equals(command)) {
                Pane[] panes = connection.panes.values().toArray(new Pane[0]);
                for (Pane pane : panes) {
                    int previous = pane.output.id();
                    pane.output.close();
                    pane.resetFrame();
                    pane.output = connection.session.openOutput(pane.output.windowId());
                    connection.panes.remove(previous);
                    connection.panes.put(pane.output.id(), pane);
                    if (pane.surface.getHolder().getSurface().isValid()) {
                        pane.bindSurface(pane.surface.getHolder(), pane.surface.getWidth(), pane.surface.getHeight());
                    }
                }
            }
        } catch (RemoteException | RuntimeException e) {
            for (Pane pane : connection.panes.values()) pane.status.setText(pane.name + " / " + e);
        }
    }

    private final class Pane extends LinearLayout implements SurfaceHolder.Callback {
        final String name;
        X11Session.Output output;
        final SurfaceView surface;
        final TextView status;
        int frameWidth, frameHeight, buttons;
        float x, y;
        boolean attached;

        Pane(String name, X11Session.Output output) {
            super(ExampleActivity.this);
            this.name = name;
            this.output = output;
            setOrientation(VERTICAL);
            status = new TextView(ExampleActivity.this);
            status.setText(name + " / waiting");
            addView(status);
            surface = new SurfaceView(ExampleActivity.this);
            surface.setFocusable(true);
            surface.setFocusableInTouchMode(true);
            surface.getHolder().addCallback(this);
            surface.setOnFocusChangeListener((v, focused) -> {
                if (focused) this.output.focus();
                else setButtons(0);
            });
            surface.setOnKeyListener((v, key, event) -> {
                if (key == KeyEvent.KEYCODE_BACK) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP) {
                    int scan = event.getScanCode();
                    this.output.key(key, scan >= 0 && scan <= 247 ? scan : 0, event.getAction() == KeyEvent.ACTION_DOWN);
                    return true;
                }
                return false;
            });
            surface.setOnTouchListener((v, event) -> pointer(event));
            surface.setOnGenericMotionListener((v, event) -> pointer(event));
            addView(surface, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        private boolean pointer(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_CANCEL) { setButtons(0); return true; }
            int sw = surface.getWidth(), sh = surface.getHeight();
            if (!attached || frameWidth <= 0 || frameHeight <= 0 || sw <= 0 || sh <= 0) return false;
            float scale = Math.min(sw / (float)frameWidth, sh / (float)frameHeight);
            float width = frameWidth * scale, height = frameHeight * scale;
            x = (event.getX() - (sw - width) / 2) / width;
            y = (event.getY() - (sh - height) / 2) / height;
            switch (action) {
                case MotionEvent.ACTION_SCROLL -> output.scroll(x, y, event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        -event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                case MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> output.pointer(x, y, 0, false);
                case MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_DOWN,
                        MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_UP -> {
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS) surface.requestFocus();
                    int next = event.getButtonState();
                    if (action == MotionEvent.ACTION_DOWN && event.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE && next == 0)
                        next = MotionEvent.BUTTON_PRIMARY;
                    setButtons(next);
                }
                default -> { return false; }
            }
            return true;
        }
        private void setButtons(int next) {
            int changed = buttons ^ next;
            buttons = next;
            while (changed != 0) {
                int bit = Integer.lowestOneBit(changed);
                changed ^= bit;
                int button = switch (bit) {
                    case MotionEvent.BUTTON_PRIMARY -> 1;
                    case MotionEvent.BUTTON_TERTIARY -> 2;
                    case MotionEvent.BUTTON_SECONDARY -> 3;
                    case MotionEvent.BUTTON_BACK -> 8;
                    case MotionEvent.BUTTON_FORWARD -> 9;
                    default -> 0;
                };
                if (button != 0) output.pointer(x, y, button, (next & bit) != 0);
            }
        }
        private void resetFrame() {
            frameWidth = frameHeight = buttons = 0;
        }
        @Override public void surfaceCreated(SurfaceHolder holder) {}
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            bindSurface(holder, width, height);
        }
        @Override public void surfaceDestroyed(SurfaceHolder holder) { bindSurface(holder, 0, 0); }
        private void bindSurface(SurfaceHolder holder, int width, int height) {
            attached = width > 0 && height > 0;
            if (!attached) setButtons(0);
            output.setSurface(attached ? holder.getSurface() : null, width, height);
        }
    }

    @Override public void onDestroy() {
        if (registered) unregisterReceiver(ready);
        for (Connection connection : connections.values()) {
            connection.session.close();
            if (connection.server != null) try { connection.server.stop(); } catch (RemoteException ignored) {}
        }
        connections.clear();
        super.onDestroy();
    }
}
