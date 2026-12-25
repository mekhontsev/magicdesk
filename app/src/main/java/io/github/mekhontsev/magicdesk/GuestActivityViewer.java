package io.github.mekhontsev.magicdesk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebMessage;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;

/** Owns a read-only attachment, never the launch or its terminal. */
public final class GuestActivityViewer extends Activity {
    private static final Uri ORIGIN = Uri.parse("https://shroot.invalid");
    private WebView page;
    private Closeable reader;
    private GuestActivityStream stream;
    private boolean visible, ready;

    static Intent intent(Context context, GuestEnvironmentCatalog.Entry entry, String id, int uid) {
        return new Intent(context, GuestActivityViewer.class)
                .putExtra("backend", entry.backend().wireName).putExtra("uid", uid)
                .putExtra("store", entry.store()).putExtra("environment", entry.name()).putExtra("launch", id);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        BuiltInWindowRegistry.register(this);
        DesktopTaskDescription.apply(this, R.string.guest_activity, R.drawable.ic_linux_install);
        var root = new FrameLayout(this);
        root.setBackgroundColor(0xff080f11);
        SystemBarInsets.addToPadding(root, false, this);
        setContentView(root);
        try {
            page = new WebView(this);
            page.setBackgroundColor(0xff080f11);
            var settings = page.getSettings();
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            // Only the bundled document executes. No Java bridge; incoming data is a message, never source code.
            settings.setJavaScriptEnabled(true);
            page.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return true;
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (view != page || ready) return;
                    ready = true;
                    attach();
                }
                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    detach();
                    releasePage();
                    finish();
                    return true;
                }
            });
            root.addView(page);
            CommandExecution.dispatch(this::loadPage);
        } catch (RuntimeException error) { failed(ShellAccess.usefulMessage(error)); }
    }

    private void loadPage() {
        try (var source = new BufferedReader(new InputStreamReader(
                getAssets().open("shroot-activity.html"), StandardCharsets.UTF_8))) {
            String html = source.lines().collect(Collectors.joining("\n"));
            runOnUiThread(() -> {
                if (page != null) page.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "UTF-8", null);
            });
        } catch (IOException | RuntimeException error) {
            runOnUiThread(() -> failed(ShellAccess.usefulMessage(error)));
        }
    }

    private void send(String data) {
        page.postWebMessage(new WebMessage(data), ORIGIN);
    }

    private void attach() {
        if (!visible || !ready || stream != null || page == null || isFinishing()) return;
        Intent request = getIntent();
        try {
            String id = request.getStringExtra("launch");
            if (id == null || !id.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid launch ID");
            var execution = new CommandExecution(this, DesktopExecBackend.parse(request.getStringExtra("backend")));
            if (execution.uid != request.getIntExtra("uid", -1)) throw new IllegalStateException("Executor changed");
            send(new JSONObject(Map.of(
                    "launch", id.substring(0, 8), "environment", request.getStringExtra("environment"),
                    "live", getString(R.string.activity_live), "end", getString(R.string.activity_ended),
                    "tasks", getString(R.string.activity_tasks), "shared", getString(R.string.activity_shared),
                    "reply", getString(R.string.activity_replies), "files", getString(R.string.activity_files),
                    "pause", getString(R.string.activity_pause), "play", getString(R.string.activity_resume)
            )).toString());
            stream = new GuestActivityStream(this::runOnUiThread, this::send);
            String command = GuestEnvironmentCatalog.storeCommand(request.getStringExtra("store"), "observe", id);
            reader = execution.start(command, "", null, stream, (result, error) -> runOnUiThread(() -> {
                if (stream == null) return;
                reader = null;
                stream.finish(() -> {
                    send("{\"end\":true}");
                    if (error != null || result.exitCode() != 0)
                        failed(error == null ? result.stderr() : ShellAccess.usefulMessage(error));
                });
            }));
        } catch (RuntimeException error) { failed(ShellAccess.usefulMessage(error)); }
    }

    private void failed(String message) {
        if (isDestroyed() || isFinishing()) return;
        UiDialogs.builder(this).setTitle(R.string.guest_activity).setMessage(message)
                .setPositiveButton(android.R.string.ok, null).setOnDismissListener(dialog -> finish()).show();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (page != null) page.onResume();
        if (stream != null) stream.setVisible(true);
        else attach();
    }

    private void detach() {
        if (stream != null) stream.setVisible(false);
        stream = null;
        if (reader != null) {
            try { reader.close(); } catch (IOException ignored) { }
            reader = null;
        }
    }

    @Override protected void onStop() {
        visible = false;
        if (isFinishing()) detach();
        else if (stream != null) stream.setVisible(false);
        if (page != null) page.onPause();
        super.onStop();
    }

    private void releasePage() {
        if (page == null) return;
        if (page.getParent() instanceof android.view.ViewGroup parent) parent.removeView(page);
        page.destroy();
        page = null;
    }

    @Override protected void onDestroy() {
        detach();
        releasePage();
        BuiltInWindowRegistry.unregister(this);
        super.onDestroy();
    }
}
