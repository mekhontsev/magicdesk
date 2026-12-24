package io.github.mekhontsev.magicdesk.guestapp;

import io.github.mekhontsev.magicdesk.NotificationPermission;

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

/** Ordinary Android host for its own retained Linux session. No MagicDesk dependency. */
public final class EnvironmentActivity extends Activity {
    private EnvironmentService service;
    private EnvironmentTerminalView terminal;
    private TextView status;
    private LinearLayout empty;
    private boolean bound;
    private boolean resumed;
    private static final int VIEWER=12, STARTUP=13, START_DEFAULT=14, USB_SETTINGS=15;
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
        if (pending!=null && pendingAction!=EnvironmentService.Archive.IMPORT) {
            Uri archive=pending; pending=null;
            if (service.installed() && !service.active()) service.archive(archive,pendingAction);
            else service.status=getString(R.string.capsule_backup_idle);
        } else if (pending!=null && !service.installed() && !service.active()) {
            Uri archive=pending;
            EnvironmentService selected=service;
            if (confirmation!=null) confirmation.dismiss();
            confirmation=new AlertDialog.Builder(this).setTitle(R.string.capsule_import_confirm)
                    .setMessage(R.string.capsule_import_detail)
                    .setNegativeButton(android.R.string.cancel,(dialog,which) -> pending=null)
                    .setOnCancelListener(dialog -> pending=null)
                    .setPositiveButton(R.string.capsule_import,(dialog,which) -> { pending=null; selected.archive(archive,EnvironmentService.Archive.IMPORT); }).show();
        } else if (service.firstLaunch()) startDefault();
        refresh();
    }

    private void startDefault() {
        var launch=CapsuleLaunch.read(this);
        if (launch.graphical()) connect(launch);
        else service.startTerminal();
    }

    private void connect(CapsuleLaunch launch) {
        if (!service.canConnectHost()) return;
        try { startActivityForResult(service.connectHost(launch),5); }
        catch (Exception error) {
            service.disconnectHost();
            if (launch.graphical()) service.startTerminal();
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
        var explanation=new TextView(this); explanation.setText(R.string.capsule_empty);
        empty.addView(explanation,new LinearLayout.LayoutParams(-1,-2));
        var choose=new android.widget.Button(this); choose.setText(R.string.capsule_import);
        choose.setOnClickListener(v -> chooseArchive(1));
        empty.addView(choose,new LinearLayout.LayoutParams(-2,-2));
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
        boolean installed=service.installed();
        empty.setVisibility(!installed && !service.active() ? View.VISIBLE : View.GONE);
        terminal.setVisibility(installed ? View.VISIBLE : View.GONE);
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
        menu.add(0,VIEWER,0,R.string.capsule_viewer).setIcon(android.R.drawable.ic_menu_view)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0,START_DEFAULT,0,R.string.capsule_start_default);
        menu.add(0,STARTUP,3,R.string.capsule_startup);
        menu.add(0,1,0,R.string.capsule_import); menu.add(0,2,1,R.string.capsule_new); menu.add(0,3,2,R.string.capsule_end);
        boolean internet=io.github.mekhontsev.magicdesk.StandaloneNetwork.allowed(this);
        if (internet && android.os.Build.VERSION.SDK_INT>=37) menu.add(0,4,3,R.string.capsule_local);
        menu.add(0,5,4,R.string.capsule_connect);
        menu.add(0,6,5,R.string.capsule_disconnect);
        menu.add(0,7,6,R.string.capsule_backup);
        menu.add(0,10,7,R.string.capsule_export);
        menu.add(0,8,7,io.github.mekhontsev.magicdesk.connections.R.string.folder_title);
        if (internet) menu.add(0,9,8,io.github.mekhontsev.magicdesk.connections.R.string.net_title);
        menu.add(0,11,3,io.github.mekhontsev.magicdesk.connections.R.string.session_defaults);
        if (io.github.mekhontsev.magicdesk.UsbSettings.supported(this))
            menu.add(0,USB_SETTINGS,7,io.github.mekhontsev.magicdesk.connections.R.string.usb_title);
        return true;
    }
    @Override public boolean onPrepareOptionsMenu(Menu menu) {
        boolean idle=service!=null && service.canStart();
        menu.findItem(VIEWER).setVisible(service!=null && service.hasViewer());
        menu.findItem(START_DEFAULT).setVisible(idle && !service.connected() && CapsuleLaunch.read(this).graphical());
        menu.findItem(1).setVisible(service!=null && !service.installed() && !service.active());
        menu.findItem(2).setVisible(idle);
        menu.findItem(3).setVisible(service!=null && service.active())
                .setTitle(service!=null && service.archiving() ? android.R.string.cancel : R.string.capsule_end);
        menu.findItem(11).setEnabled(service!=null && service.installed());
        menu.findItem(7).setVisible(idle);
        menu.findItem(10).setVisible(idle);
        menu.findItem(5).setVisible(service!=null && service.canConnectHost());
        menu.findItem(6).setVisible(service!=null && service.connected()); return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (service==null) return false;
        int id=item.getItemId();
        if (id==1 || id==7 || id==10) chooseArchive(id);
        else if (id==VIEWER) showViewer();
        else if (id==START_DEFAULT) startDefault();
        else if (id==STARTUP) confirmation=CapsuleLaunchDialog.show(this);
        else if (item.getItemId()==2) service.startTerminal();
        else if (id==USB_SETTINGS) io.github.mekhontsev.magicdesk.UsbSettings.show(new AlertDialog.Builder(this),
                io.github.mekhontsev.magicdesk.documents.FolderMounts.INDEPENDENT, () -> { });
        else if (id==3 && service.archiving()) service.endTerminal();
        else if (item.getItemId()==3) {
            EnvironmentService selected=service;
            confirmation=new AlertDialog.Builder(this).setTitle(R.string.capsule_end_confirm)
                    .setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.capsule_end,(dialog,which) -> selected.endTerminal()).show();
        } else if (item.getItemId()==4 && android.os.Build.VERSION.SDK_INT>=37)
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_LOCAL_NETWORK},3);
        else if (id==5) connect(CapsuleLaunch.TERMINAL);
        else if (item.getItemId()==6) { service.disconnectHost(); refresh(); }
        else if (item.getItemId()==8) startActivity(new Intent(this,
                io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity.class)
                .putExtra(io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity.SCOPE,
                        io.github.mekhontsev.magicdesk.documents.FolderMounts.INDEPENDENT));
        else if (item.getItemId()==9) startActivity(new Intent(this,io.github.mekhontsev.magicdesk.NetworkSettingsActivity.class));
        else if (id==11) EnvironmentCommand.settings(this).showDefaults(new AlertDialog.Builder(this).setTitle(item.getTitle()));
        else return super.onOptionsItemSelected(item);
        return true;
    }
    private void chooseArchive(int request) {
        if (waitingForArchive) return;
        Intent picker=switch(request) {
            case 1 -> new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            case 7 -> new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zstd").putExtra(Intent.EXTRA_TITLE,"linux-backup.tar.zst");
            case 10 -> new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            default -> throw new IllegalArgumentException();
        };
        waitingForArchive=true;
        startActivityForResult(picker,request);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if ((request==VIEWER || request==5) && result!=RESULT_OK && data!=null && data.hasExtra("error"))
            showError(data.getStringExtra("error"));
        if (request==1 || request==7 || request==10) {
            waitingForArchive=false;
            if (result==RESULT_OK && data!=null && data.getData()!=null) {
                pending=data.getData();
                pendingAction=request==10 ? EnvironmentService.Archive.TRANSFER : request==7
                        ? EnvironmentService.Archive.BACKUP : EnvironmentService.Archive.IMPORT;
                openPending();
            }
        }
        if (request==5) {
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
