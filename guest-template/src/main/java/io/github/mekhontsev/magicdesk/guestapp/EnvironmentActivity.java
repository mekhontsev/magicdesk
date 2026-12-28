package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.NotificationPermission;
import io.github.mekhontsev.magicdesk.VideoDecoding;

import io.github.mekhontsev.magicdesk.TypedExtras;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Ordinary Android host for its own retained capsule session. No MagicDesk dependency. */
public final class EnvironmentActivity extends Activity {
    private EnvironmentService service;
    private EnvironmentTerminalView terminal;
    private TextView status;
    private LinearLayout empty;
    private android.widget.Button first;
    private boolean bound;
    private boolean resumed;
    private static final int IMPORT=1, NEW=2, END=3, LOCAL=4, CONNECT=5, DISCONNECT=6,
            BACKUP=7, FOLDERS=8, NETWORK=9, EXPORT=10, DEFAULTS=11, VIEWER=12, STARTUP=13,
            START_DEFAULT=14, USB_SETTINGS=15, RESTORE=16, LINUX_SETTINGS=17, TRANSFER=18, VIDEO=19;
    private Uri pending;
    private EnvironmentService.Archive pendingAction=EnvironmentService.Archive.IMPORT;
    private boolean waitingForArchive;
    private Intent pendingConnection;
    private boolean pendingConnectionResult;
    private AlertDialog confirmation;
    private AlertDialog replacement;
    private final EnvironmentService.Observer updated=new EnvironmentService.Observer() {
        @Override public void stateChanged() { refresh(); }
        @Override public void screenChanged() { terminal.outputChanged(); }
    };
    private final ServiceConnection connection=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name,IBinder binder) {
            service=((EnvironmentService.Connection)binder).service();
            terminal.attach(service);
            service.observer=updated;
            deliverConnectionResult();
            openPending();
        }
        @Override public void onServiceDisconnected(ComponentName name) { detach(); finish(); }
    };

    private void openPending() {
        if (service==null) return;
        if (waitingForArchive) { refresh(); return; }
        if (pending!=null && !service.canArchive(pendingAction)) {
            pending=null;
            service.status=getString(R.string.capsule_backup_idle);
        } else if (pending!=null && (pendingAction==EnvironmentService.Archive.BACKUP ||
                pendingAction==EnvironmentService.Archive.TRANSFER)) {
            Uri archive=pending; pending=null; service.archive(archive,pendingAction);
        } else if (pending!=null) {
            Uri archive=pending;
            var action=pendingAction;
            boolean whole=action==EnvironmentService.Archive.RESTORE;
            EnvironmentService selected=service;
            if (confirmation!=null) confirmation.dismiss();
            confirmation=new AlertDialog.Builder(this).setTitle(whole ? R.string.capsule_restore : R.string.capsule_import_confirm)
                    .setMessage(whole ? R.string.capsule_restore_detail : R.string.capsule_import_detail)
                    .setNegativeButton(android.R.string.cancel,(dialog,which) -> pending=null)
                    .setOnCancelListener(dialog -> pending=null)
                    .setPositiveButton(whole ? R.string.capsule_restore : R.string.capsule_import,
                            (dialog,which) -> { pending=null; selected.archive(archive,action); }).show();
        } else if (service.firstLaunch()) startDefault();
        refresh();
    }

    private void startDefault() {
        var profile=service.defaults();
        if (profile!=CapsuleProfile.LINUX) { service.startTerminal(profile); return; }
        var launch=CapsuleLaunch.read(this);
        if (launch.graphical()) connect(launch);
        else service.startTerminal(CapsuleProfile.LINUX);
    }

    private void chooseTerminal() {
        var selected=service;
        if (selected.linux()) selected.startTerminal(CapsuleProfile.LINUX);
        else chooseNative(false);
    }

    private void chooseNative(boolean defaults) {
        var selected=service;
        var profiles=new CapsuleProfile[]{CapsuleProfile.NATIVE,CapsuleProfile.FULL};
        confirmation=new AlertDialog.Builder(this)
                .setTitle(defaults ? R.string.capsule_startup : R.string.capsule_new)
                .setSingleChoiceItems(new String[]{profiles[0].label,profiles[1].label},
                        selected.defaults()==CapsuleProfile.FULL ? 1 : 0,(dialog,index) -> {
                            dialog.dismiss();
                            if (selected!=service) return;
                            if (defaults) profiles[index].saveNative(this);
                            else selected.startTerminal(profiles[index]);
                        })
                .setNegativeButton(android.R.string.cancel,null).show();
    }

    private void connect(CapsuleLaunch launch) {
        if (!service.canConnectHost()) return;
        try { startActivityForResult(service.connectHost(launch),CONNECT); }
        catch (Exception error) {
            service.disconnectHost();
            if (launch.graphical()) service.startTerminal(CapsuleProfile.LINUX);
            showError(error.toString());
        }
    }

    private void showError(String error) {
        confirmation=new AlertDialog.Builder(this).setMessage(error).setPositiveButton(android.R.string.ok,null).show();
    }

    private void showViewer() {
        if (service==null || !service.hasViewer()) return;
        try { startActivityForResult(service.viewerIntent(),VIEWER); }
        catch (RuntimeException error) { showError(error.toString()); }
    }

    @Override protected void onResume() { super.onResume(); resumed=true; refresh(); }
    @Override protected void onPause() { resumed=false; super.onPause(); }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent); pending=intent.getData(); pendingAction=EnvironmentService.Archive.IMPORT; openPending();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        pending=state==null ? getIntent().getData() : TypedExtras.get(state, "pending",Uri.class);
        if (state!=null && state.containsKey("archiveAction"))
            pendingAction=EnvironmentService.Archive.valueOf(state.getString("archiveAction"));
        waitingForArchive=state!=null && state.getBoolean("waitingForArchive");
        pendingConnection=state==null ? null : TypedExtras.get(state, "connection",Intent.class);
        pendingConnectionResult=state!=null && state.getBoolean("connectionResult");
        var layout=new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL);
        var toolbar=new android.widget.Toolbar(this);
        toolbar.setTitle(getApplicationInfo().loadLabel(getPackageManager()));
        layout.addView(toolbar,new LinearLayout.LayoutParams(-1,-2)); setActionBar(toolbar);
        status=new TextView(this); status.setPadding(16,8,16,8);
        layout.addView(status,new LinearLayout.LayoutParams(-1,-2));
        empty=new LinearLayout(this); empty.setOrientation(LinearLayout.VERTICAL);
        int margin=Math.round(16*getResources().getDisplayMetrics().density);
        empty.setPadding(margin,margin,margin,margin);
        first=new android.widget.Button(this);
        first.setOnClickListener(v -> {
            if (service==null) return;
            if (service.linux()) chooseArchive(IMPORT); else startDefault();
        });
        empty.addView(first,new LinearLayout.LayoutParams(-2,-2));
        var restore=new android.widget.Button(this);
        restore.setText(R.string.capsule_restore);
        restore.setOnClickListener(v -> chooseArchive(RESTORE));
        empty.addView(restore,new LinearLayout.LayoutParams(-2,-2));
        empty.setVisibility(View.GONE);
        layout.addView(empty,new LinearLayout.LayoutParams(-1,-2));
        terminal=new EnvironmentTerminalView(this);
        layout.addView(terminal,new LinearLayout.LayoutParams(-1,0,1));
        layout.setOnApplyWindowInsetsListener((view,insets) -> {
            var bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.ime());
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom); return insets;
        });
        setContentView(layout);
        Intent intent=new Intent(this,EnvironmentService.class);
        startForegroundService(intent); bound=bindService(intent,connection,BIND_AUTO_CREATE);
        NotificationPermission.requestIfNeeded(this, 2);
    }
    private void refresh() {
        if (service==null) return;
        if (service.closed()) { finish(); return; }
        boolean choosing=!service.active() && !service.initialized();
        if (choosing) first.setText(service.linux() ? R.string.capsule_import : R.string.capsule_new);
        empty.setVisibility(choosing ? View.VISIBLE : View.GONE);
        terminal.setVisibility(choosing || service.archiving() ? View.GONE : View.VISIBLE);
        if (getActionBar()!=null) getActionBar().setSubtitle(service.running()==null ? null : service.running().label);
        String text=service.summary();
        status.setText(text); status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        terminal.refreshInput(); terminal.invalidate(); invalidateOptionsMenu();
        if (!service.awaitingTerminalChoice()) {
            if (replacement!=null) { replacement.dismiss(); replacement=null; }
        } else if (replacement==null && !isFinishing() && !isDestroyed()) {
            var selected=service;
            var prompt=new AlertDialog.Builder(this).setTitle(R.string.capsule_replace)
                    .setMessage(R.string.capsule_replace_info)
                    .setNegativeButton(android.R.string.cancel,(d,w)->{ selected.disconnectHost(); refresh(); })
                    .setOnCancelListener(d->{ selected.disconnectHost(); refresh(); })
                    .setPositiveButton(R.string.capsule_replace_now,(d,w)->selected.confirmTerminalReplacement());
            if (selected.canDefer()) prompt.setNeutralButton(R.string.capsule_defer,(d,w)->selected.defer());
            replacement=prompt.show();
        }
        if (resumed && service.takeViewerRequest()) showViewer();
    }
    @Override public boolean onCreateOptionsMenu(Menu menu) {
        if (service==null) return false;
        menu.add(0,NEW,1,R.string.capsule_new);
        menu.add(0,END,2,R.string.capsule_end);
        menu.add(0,STARTUP,4,R.string.capsule_startup);
        boolean internet=io.github.mekhontsev.magicdesk.StandaloneNetwork.allowed(this);
        if (internet && android.os.Build.VERSION.SDK_INT>=37) menu.add(0,LOCAL,5,R.string.capsule_local);
        if (!service.linux()) {
            menu.add(0,EXPORT,7,R.string.capsule_export);
            return true;
        }
        menu.add(0,VIEWER,0,R.string.capsule_viewer).setIcon(android.R.drawable.ic_menu_view)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0,START_DEFAULT,0,R.string.capsule_start_default);
        menu.add(0,CONNECT,3,R.string.capsule_connect);
        menu.add(0,DISCONNECT,3,R.string.capsule_disconnect);
        var linux=menu.addSubMenu(0,LINUX_SETTINGS,6,R.string.capsule_linux_settings);
        linux.add(0,DEFAULTS,0,io.github.mekhontsev.magicdesk.connections.R.string.session_defaults);
        linux.add(0,FOLDERS,1,io.github.mekhontsev.magicdesk.connections.R.string.folder_title);
        if (internet) linux.add(0,NETWORK,2,io.github.mekhontsev.magicdesk.connections.R.string.net_title);
        if (io.github.mekhontsev.magicdesk.UsbSettings.supported(this))
            linux.add(0,USB_SETTINGS,3,io.github.mekhontsev.magicdesk.connections.R.string.usb_title);
        linux.add(0,VIDEO,4,io.github.mekhontsev.magicdesk.connections.R.string.linux_video_decoding)
                .setCheckable(true).setChecked(VideoDecoding.enabled(this));
        var files=menu.addSubMenu(0,TRANSFER,7,R.string.capsule_data);
        files.add(0,EXPORT,0,R.string.capsule_export);
        files.add(0,BACKUP,2,R.string.capsule_backup);
        return true;
    }
    @Override public boolean onPrepareOptionsMenu(Menu menu) {
        if (service==null) return false;
        boolean idle=service.canStart(), initialized=service.initialized(), busy=service.archiving();
        menu.findItem(NEW).setVisible(idle && initialized);
        menu.findItem(END).setVisible(service.active())
                .setTitle(busy ? android.R.string.cancel : R.string.capsule_end);
        menu.findItem(STARTUP).setVisible((!service.linux() || initialized) && !busy);
        if (!service.linux()) {
            menu.findItem(EXPORT).setVisible(idle && initialized);
            return true;
        }
        menu.findItem(VIEWER).setVisible(service.hasViewer());
        menu.findItem(START_DEFAULT).setVisible(idle && initialized && !service.connected()
                && CapsuleLaunch.read(this).graphical());
        menu.findItem(LINUX_SETTINGS).setVisible(initialized && !busy);
        menu.findItem(TRANSFER).setVisible(idle && initialized);
        menu.findItem(CONNECT).setVisible(service.canConnectHost());
        menu.findItem(DISCONNECT).setVisible(service.connected());
        return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (service==null) return false;
        int id=item.getItemId();
        if (id==BACKUP || id==EXPORT) chooseArchive(id);
        else if (id==VIEWER) showViewer();
        else if (id==START_DEFAULT) connect(CapsuleLaunch.read(this));
        else if (id==STARTUP) {
            if (service.linux()) confirmation=CapsuleLaunchDialog.show(this); else chooseNative(true);
        } else if (id==NEW) chooseTerminal();
        else if (id==VIDEO) {
            item.setChecked(!item.isChecked());
            VideoDecoding.setEnabled(this,item.isChecked());
        }
        else if (id==USB_SETTINGS) io.github.mekhontsev.magicdesk.UsbSettings.show(new AlertDialog.Builder(this),
                io.github.mekhontsev.magicdesk.documents.FolderMounts.INDEPENDENT, () -> { });
        else if (id==END && service.archiving()) service.endTerminal();
        else if (id==END) {
            EnvironmentService selected=service;
            confirmation=new AlertDialog.Builder(this).setTitle(R.string.capsule_end_confirm)
                    .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.capsule_end,(dialog,which) -> selected.endTerminal()).show();
        } else if (id==LOCAL && android.os.Build.VERSION.SDK_INT>=37)
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_LOCAL_NETWORK},3);
        else if (id==CONNECT) connect(CapsuleLaunch.TERMINAL);
        else if (id==DISCONNECT) { service.disconnectHost(); refresh(); }
        else if (id==FOLDERS) startActivity(new Intent(this,
                io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity.class)
                .putExtra(io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity.SCOPE,
                        io.github.mekhontsev.magicdesk.documents.FolderMounts.INDEPENDENT));
        else if (id==NETWORK) startActivity(new Intent(this,io.github.mekhontsev.magicdesk.NetworkSettingsActivity.class));
        else if (id==DEFAULTS) EnvironmentCommand.settings(this).showDefaults(new AlertDialog.Builder(this).setTitle(item.getTitle()));
        else return super.onOptionsItemSelected(item);
        return true;
    }
    private void chooseArchive(int request) {
        if (waitingForArchive) return;
        Intent picker=switch(request) {
            case IMPORT -> new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            case BACKUP -> new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zstd").putExtra(Intent.EXTRA_TITLE,"linux-backup.tar.zst");
            case EXPORT, RESTORE -> new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            default -> throw new IllegalArgumentException();
        };
        waitingForArchive=true;
        startActivityForResult(picker,request);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if ((request==VIEWER || request==CONNECT) && result!=RESULT_OK && data!=null && data.hasExtra("error"))
            showError(data.getStringExtra("error"));
        if (request==IMPORT || request==BACKUP || request==EXPORT || request==RESTORE) {
            waitingForArchive=false;
            if (result==RESULT_OK && data!=null && data.getData()!=null) {
                pending=data.getData();
                pendingAction=switch(request) {
                    case EXPORT -> EnvironmentService.Archive.TRANSFER;
                    case RESTORE -> EnvironmentService.Archive.RESTORE;
                    case BACKUP -> EnvironmentService.Archive.BACKUP;
                    default -> EnvironmentService.Archive.IMPORT;
                };
                openPending();
            }
        }
        if (request==CONNECT) {
            pendingConnection=result==RESULT_OK ? data : null;
            pendingConnectionResult=true;
            deliverConnectionResult();
        }
    }
    private void deliverConnectionResult() {
        if (service==null || !pendingConnectionResult) return;
        Intent reply=pendingConnection;
        pendingConnection=null; pendingConnectionResult=false;
        if (reply!=null) service.acceptHost(reply); else service.cancelConnection();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state); state.putParcelable("pending",pending);
        state.putString("archiveAction",pendingAction.name());
        state.putBoolean("waitingForArchive",waitingForArchive);
        state.putParcelable("connection",pendingConnection);
        state.putBoolean("connectionResult",pendingConnectionResult);
    }
    private void detach() {
        if (service!=null) { if (service.observer==updated) service.observer=null; service=null; }
        if (terminal!=null) terminal.attach(null);
    }
    @Override protected void onDestroy() {
        if (replacement!=null) replacement.dismiss();
        if (confirmation!=null) confirmation.dismiss();
        detach(); if (bound) unbindService(connection); super.onDestroy();
    }
}
