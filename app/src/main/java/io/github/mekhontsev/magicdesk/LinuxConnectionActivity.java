package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import java.util.List;

/** Interactive authorization for a captured caller; the result is a revocable capability. */
public final class LinuxConnectionActivity extends Activity {
    private Model model;
    private AlertDialog dialog;
    private record Target(boolean media, GraphicalProtocol create, String sessionId) {
        static final Target TERMINAL = new Target(false, null, null);
        static final Target AUDIO = new Target(true, null, null);
        static Target create(GraphicalProtocol protocol) { return new Target(true, protocol, null); }
        static Target borrow(String id) { return new Target(true, null, id); }

        boolean supportsWindows() {
            return create != null || sessionId != null && AndroidWindowService.supports(GraphicalSessions.find(sessionId));
        }
    }
    private RadioGroup selection;
    private android.widget.CheckBox internet,automation,windows;
    private List<String> displayed;
    private final Runnable sessionsChanged = () -> runOnUiThread(this::refreshChoices);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            String caller=getCallingPackage();
            if (caller==null) throw new SecurityException("Connection requires an Activity result caller");
            int uid=getPackageManager().getPackageUid(caller,0);
            var extras=getIntent().getExtras();
            if (extras!=null && extras.containsKey(LinuxConnectionContract.VIEWER_CONNECTION)) {
                var session=LinuxConnections.viewer(extras.getBinder(LinuxConnectionContract.VIEWER_CONNECTION),uid,caller);
                GraphicalSessions.openWindow(this,session,0,error -> {
                    if (error==null) setResult(RESULT_OK);
                    else setResult(RESULT_CANCELED,new Intent().putExtra("error",ShellAccess.usefulMessage(error)));
                    finish();
                });
                return;
            }
            var binder=extras==null ? null : extras.getBinder("endpoints");
            if (binder==null) throw new IllegalArgumentException("Missing executor endpoints");
            model=(Model)getLastNonConfigurationInstance();
            if (model==null) model=new Model(getApplicationContext(),uid,IExecutorUnixEndpoints.Stub.asInterface(binder),
                    caller,extras.getBoolean("sessionServices"),extras.getBoolean("privateNetwork"),
                    extras.getBoolean("androidWindows"),extras.getString(LinuxConnectionContract.NEW_DISPLAY));
            if (model.uid!=uid || !model.caller.equals(caller)) throw new SecurityException("Connection caller changed");
            model.changed=this::render;
            CharSequence label=getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(caller,0));
            selection=new RadioGroup(this);
            int padding=Math.round(24*getResources().getDisplayMetrics().density);
            var choices=new android.widget.LinearLayout(this); choices.setOrientation(android.widget.LinearLayout.VERTICAL);
            choices.setPadding(padding,0,padding,0); choices.addView(selection);
            if (model.sessionServices) {
                if (model.windowClient) windows=option(choices, R.string.linux_connection_windows, model.windows,
                        value -> model.windows=value);
                if (model.privateNetwork) internet=option(choices, R.string.linux_connection_internet, model.internet,
                        value -> model.internet=value);
                automation=option(choices, R.string.linux_connection_mcp, model.automation, value -> model.automation=value);
            }
            dialog=UiDialogs.builder(this).setTitle(R.string.linux_connection_title)
                    .setMessage(getString(model.sessionServices ? R.string.linux_connection_scope : R.string.linux_connection_permission,label)
                            + "\n" + caller)
                    .setView(UiToolLayout.scroll(choices,640))
                    .setNegativeButton(android.R.string.cancel,(d,w)->finish())
                    .setOnCancelListener(d->finish()).setPositiveButton(R.string.linux_connection_connect,null).create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->model.start(label.toString()));
            refreshChoices();
            render();
        } catch (Exception error) {
            setResult(RESULT_CANCELED,new Intent().putExtra("error",ShellAccess.usefulMessage(error))); finish();
        }
    }

    private android.widget.CheckBox option(android.widget.LinearLayout choices, int label, boolean checked,
            java.util.function.Consumer<Boolean> change) {
        var box=new android.widget.CheckBox(this);
        box.setText(label);
        box.setFilterTouchesWhenObscured(true);
        box.setChecked(checked);
        box.setOnCheckedChangeListener((button,value) -> { change.accept(value); render(); });
        choices.addView(box);
        return box;
    }

    @Override protected void onStart() {
        super.onStart();
        if (model==null) return;
        GraphicalSessions.listen(sessionsChanged);
        refreshChoices();
    }

    @Override protected void onStop() {
        if (model!=null) GraphicalSessions.unlisten(sessionsChanged);
        super.onStop();
    }

    private void refreshChoices() {
        if (dialog==null || model.started || isFinishing() || isDestroyed()) return;
        if (model.dedicated != null) {
            if (selection.getChildCount()==0)
                addChoice(model.selected,getString(R.string.linux_connection_new_display,title(model.dedicated)));
            return;
        }
        var sessions=GraphicalSessions.list().stream().filter(GraphicalSessions.Session::ready).toList();
        var ids=sessions.stream().map(GraphicalSessions.Session::id).toList();
        if (ids.equals(displayed)) return;
        displayed=ids;
        var target=model.selected;
        if (target!=null && target.sessionId()!=null && !ids.contains(target.sessionId())) select(null);
        selection.removeAllViews();
        if (model.sessionServices) addChoice(Target.TERMINAL,getString(R.string.linux_connection_terminal));
        for (var protocol:GraphicalProtocol.values())
            addChoice(Target.create(protocol),getString(R.string.linux_connection_new_display,title(protocol)));
        for (var session:sessions) addChoice(Target.borrow(session.id()),getString(R.string.linux_connection_graphics,
                title(session.protocol()),session.name()));
        addChoice(Target.AUDIO,getString(R.string.linux_connection_audio));
        render();
    }

    private String title(GraphicalProtocol protocol) {
        return getString(switch (protocol) {
            case X11 -> R.string.x11_title;
            case WAYLAND -> R.string.wayland_title;
        });
    }

    private void addChoice(Target target,String label) {
        var row=new RadioButton(this);
        row.setId(View.generateViewId());
        row.setText(label);
        // The selection decides which session is exposed, so it needs the same overlay filter as Connect.
        row.setFilterTouchesWhenObscured(true);
        selection.addView(row);
        if (target.equals(model.selected)) selection.check(row.getId());
        row.setOnClickListener(v->select(target));
    }

    private void select(Target target) {
        if (model.started || java.util.Objects.equals(target,model.selected)) return;
        model.selected=target;
        if (windows!=null) windows.setChecked(false);
        render();
    }

    private void render() {
        if (dialog==null || isFinishing()) return;
        if (model.connection!=null) {
            Bundle reply=new Bundle(); reply.putBinder("connection",model.connection);
            model.delivered=true;
            setResult(RESULT_OK,new Intent().putExtras(reply)); finish(); return;
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!model.started && model.selected!=null
                && (model.selected.media() || model.internet || model.automation));
        if (internet!=null) internet.setEnabled(!model.started);
        if (automation!=null) automation.setEnabled(!model.started);
        if (windows!=null) {
            boolean available=model.selected!=null && model.selected.supportsWindows();
            windows.setVisibility(available ? View.VISIBLE : View.GONE);
            windows.setEnabled(!model.started);
        }
        for (int i=0;i<selection.getChildCount();i++) selection.getChildAt(i).setEnabled(!model.started);
        if (model.error!=null) dialog.setMessage(ShellAccess.usefulMessage(model.error));
        else if (model.started) dialog.setMessage(getString(R.string.linux_connection_pending));
    }

    @Override public Object onRetainNonConfigurationInstance() { return model; }
    @Override protected void onDestroy() {
        if (model!=null) {
            model.changed=null;
            if (isFinishing() && !model.delivered) model.cancel();
        }
        if (dialog!=null) dialog.dismiss();
        super.onDestroy();
    }

    private static final class Model {
        final android.content.Context context;
        final int uid;
        final String caller;
        final boolean sessionServices,privateNetwork,windowClient;
        final GraphicalProtocol dedicated;
        boolean internet,automation,windows;
        final IExecutorUnixEndpoints endpoints;
        final OperationResources resources=new OperationResources();
        final Handler main=new Handler(Looper.getMainLooper());
        Target selected;
        GraphicalSessions.Session created;
        final Runnable ready=this::serverChanged;
        boolean started,delivered;
        Runnable changed;
        LinuxConnections.Connection connection;
        Throwable error;
        Model(android.content.Context context,int uid,IExecutorUnixEndpoints endpoints,String caller,boolean sessionServices,
                boolean privateNetwork,boolean windowClient,String newDisplay) {
            this.context=context; this.uid=uid; this.endpoints=endpoints;
            this.caller=caller; this.sessionServices=sessionServices; this.privateNetwork=privateNetwork;
            this.windowClient=windowClient;
            dedicated=newDisplay==null ? null : GraphicalProtocol.parse(newDisplay);
            selected=dedicated!=null ? Target.create(dedicated)
                    : sessionServices ? Target.TERMINAL : Target.create(GraphicalProtocol.X11);
        }
        void start(String label) {
            if (started || selected==null) return;
            started=true; if (changed!=null) changed.run();
            try {
                var protocol=selected.create();
                if (protocol!=null) {
                    String name=label.isBlank() ? "Linux" : label.strip();
                    created=GraphicalSessions.start(context,protocol,name.substring(0,Math.min(name.length(),128)),
                            "","",DesktopExecBackend.APP,"",true);
                    created.listen(ready);
                    serverChanged();
                } else {
                    String id=selected.sessionId();
                    var graphics=id==null ? null : GraphicalSessions.find(id);
                    if (id!=null && (graphics==null || !graphics.ready()))
                        throw new IllegalStateException("The selected graphical session is no longer ready");
                    acquire(graphics);
                }
            } catch (RuntimeException failure) { failed(failure); }
        }
        void serverChanged() {
            if (created==null) return;
            if (created.stopped()) { failed(new IllegalStateException(created.error().isBlank()
                    ? "The new graphical session stopped" : created.error())); return; }
            if (!created.ready()) return;
            created.unlisten(ready);
            acquire(created);
        }
        void acquire(GraphicalSessions.Session graphics) {
            var access = new LinuxConnections.Access(selected.media(), internet, automation, windows);
            new Thread(() -> {
                try {
                    var ready=LinuxConnections.acquire(context,uid,endpoints,graphics,access,caller,resources);
                    main.post(() -> {
                        if (resources.isClosed()) return;
                        connection=ready;
                        if (created!=null) {
                            var owned=created;
                            ready.resources.reserve().attach(()->main.post(owned::close));
                            created=null;
                        }
                        if (changed!=null) changed.run();
                    });
                } catch (Exception problem) {
                    android.util.Log.w("LinuxConnection", "Cannot authorize Linux services", problem);
                    main.post(() -> failed(problem));
                }
            },"LinuxConnection").start();
        }
        void cancel() {
            if (created!=null) {
                created.unlisten(ready);
                created.close();
                created=null;
            }
            resources.close();
        }
        void failed(Throwable problem) {
            cancel();
            error=problem;
            if (changed!=null) changed.run();
        }
    }
}
