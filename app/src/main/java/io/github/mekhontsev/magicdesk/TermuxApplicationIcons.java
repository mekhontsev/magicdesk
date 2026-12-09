package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Optional catalog artwork. Transport and decoding never run inside icon binding. */
final class TermuxApplicationIcons {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static void load(Context context, TermuxIntegration.Endpoint endpoint, Executor decoder,
            List<String> keys, Consumer<Map<String, Bitmap>> complete) {
        decoder.execute(() -> {
            final Map<String,Bitmap> images=new HashMap<>();
            try {
                var execution=new CommandExecution(context,DesktopExecBackend.TERMUX);
                if (execution.uid!=endpoint.uid || !execution.scope.equals(endpoint.packageName))
                    throw new IllegalStateException("Termux identity changed");
                try (var session=execution.session("",false)) {
                    var resolver=new TermuxResourceFiles(session).icons(execution.home);
                    for (var item:resolver.resolve(keys).entrySet()) {
                        Bitmap bitmap=ApplicationIconBitmap.decode(item.getValue());
                        if (bitmap!=null) images.put(item.getKey(),bitmap);
                    }
                    execution.requireCurrent();
                }
            } catch (Exception unavailable) {
                images.clear();
                android.util.Log.d("MagicDeskIcons","Termux artwork unavailable",unavailable);
            }
            MAIN.post(()->complete.accept(images));
        });
    }

    private TermuxApplicationIcons() { }
}
