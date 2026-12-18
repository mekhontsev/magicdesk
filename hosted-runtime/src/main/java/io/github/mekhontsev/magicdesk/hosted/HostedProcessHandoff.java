package io.github.mekhontsev.magicdesk.hosted;

import android.annotation.SuppressLint;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import io.github.mekhontsev.magicdesk.TypedExtras;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Package-directed app_process startup. No receiver survives the admission window. */
public final class HostedProcessHandoff extends BroadcastReceiver implements java.io.Closeable {
    private static final String TOKEN = "token";
    private static final String RECEIPT = "receipt";
    private final Context context;
    private final HostedProcessAdmission admission;
    private final AtomicReference<Consumer<Bundle>> listener;
    @SuppressLint("UnspecifiedRegisterReceiverFlag") // API 30-32: cross-UID by design, authenticated below.
    public HostedProcessHandoff(Context context, String action, HostedProcessAdmission admission,
            Consumer<Bundle> listener) {
        this.context = context.getApplicationContext();
        this.admission = admission;
        this.listener = new AtomicReference<>(listener);
        IntentFilter filter = new IntentFilter(action);
        Handler main = new Handler(Looper.getMainLooper());
        if (Build.VERSION.SDK_INT >= 33)
            this.context.registerReceiver(this, filter, null, main, Context.RECEIVER_EXPORTED);
        else this.context.registerReceiver(this, filter, null, main);
    }

    public static void send(Context context, String host, int hostUid, String action, Bundle payload) {
        Intent request = new Intent(action).setPackage(host);
        if (Build.VERSION.SDK_INT >= 34) {
            context.sendBroadcast(request.putExtras(payload), null,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            return;
        }
        // The helper has no ActivityManager application record. Use an ordinary
        // broadcast only to route the reply; Messenger authenticates both peers.
        var callback = new Messenger(new Handler(Looper.getMainLooper(), requestMessage -> {
            if (requestMessage.sendingUid == hostUid && requestMessage.replyTo != null) {
                Message answer = Message.obtain();
                answer.setData(payload);
                send(requestMessage.replyTo, answer);
            }
            return true;
        }));
        context.sendBroadcast(request.putExtra(TOKEN, payload.getString(TOKEN)).putExtra(RECEIPT, callback));
    }

    private static void send(Messenger target, Message message) {
        try { target.send(message); }
        catch (RemoteException ended) { /* Peer exited during admission. */ }
    }

    @Override public void onReceive(Context ignored, Intent intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            int uid = getSentFromUid();
            if (admission.expects(uid)) deliver(uid, intent.getExtras());
            return;
        }
        if (!admission.routes(token(intent.getExtras()))) return;
        Messenger sender;
        try { sender = TypedExtras.get(intent, RECEIPT, Messenger.class); }
        catch (RuntimeException malformed) { return; }
        if (sender == null) return;
        Message request = Message.obtain();
        request.replyTo = new Messenger(new Handler(Looper.getMainLooper(), response -> {
            deliver(response.sendingUid, response.getData());
            return true;
        }));
        send(sender, request);
    }

    private static String token(Bundle payload) {
        // On older releases reading one extra may unmarshal the complete, untrusted Bundle.
        try { return payload == null ? null : payload.getString(TOKEN); }
        catch (RuntimeException malformed) { return null; }
    }

    private void deliver(int uid, Bundle payload) {
        Consumer<Bundle> current = listener.get();
        if (current != null && admission.accept(uid, token(payload)))
            current.accept(payload);
    }

    @Override public void close() {
        admission.close();
        if (listener.getAndSet(null) != null) context.unregisterReceiver(this);
    }
}
