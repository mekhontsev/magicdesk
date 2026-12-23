package io.github.mekhontsev.magicdesk.documents;

import io.github.mekhontsev.magicdesk.TypedExtras;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.SimpleAdapter;
import io.github.mekhontsev.magicdesk.connections.R;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Non-exported. The calling environment, not a global "current Linux", owns the selection. */
public class AndroidFoldersActivity extends Activity {
    public static final String SCOPE="scope", LABEL="label";
    private static final int PICK_TREE=1, REQUEST_STORAGE=2;
    private final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor();
    private FolderMounts catalog;
    private String scope;
    private ListView list;
    private Button add, share;
    private String label;
    private LinuxDocumentsProvider provider;
    private List<Row> rows=List.of();
    private final android.os.CancellationSignal cancellation=new android.os.CancellationSignal();
    private Uri pending;
    private String pendingName;
    private int offered;
    private boolean writeSelected;
    private AlertDialog accessDialog;
    private PhoneStorage pendingStorage;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        scope=getIntent().getStringExtra(SCOPE);
        if (scope==null || scope.isBlank()) { finish(); return; }
        catalog=new FolderMounts(this);
        provider=LinuxDocumentsProvider.local(this);
        label=getIntent().getStringExtra(LABEL);
        if (label==null) label=getApplicationInfo().loadLabel(getPackageManager()).toString();
        var layout=new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL);
        var toolbar=new android.widget.Toolbar(this); toolbar.setTitle(R.string.folder_title);
        toolbar.setSubtitle(label);
        toolbar.setNavigationIcon(android.R.drawable.ic_menu_close_clear_cancel);
        toolbar.setNavigationContentDescription(android.R.string.cancel); toolbar.setNavigationOnClickListener(v -> finish());
        layout.addView(toolbar); list=new ListView(this);
        layout.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        add=new Button(this); add.setText(R.string.folder_connect); add.setOnClickListener(v -> pick()); layout.addView(add);
        share=new Button(this); share.setText(R.string.folder_publish); share.setOnClickListener(v -> publish()); layout.addView(share);
        layout.setOnApplyWindowInsetsListener((v,insets) -> {
            var bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom); return insets;
        });
        setContentView(layout);
        list.setOnItemClickListener((parent,v,pos,id) -> rows.get(pos).select().run());
        if (state!=null) {
            pending=TypedExtras.get(state, "tree",Uri.class); offered=state.getInt("offered");
            pendingName=state.getString("name");
            writeSelected=state.getBoolean("writeSelected");
            String mode=state.getString("storage");
            if (mode!=null) pendingStorage=PhoneStorage.valueOf(mode);
        }
        if (pendingStorage==null) refresh();
    }
    /** Publish the committed configuration to the selected executor. Runs on the IO worker. */
    protected void changed(String scope) throws Exception { }
    protected PhoneStorage.Settings storageSettings(String scope) throws java.io.IOException {
        return PhoneStorage.capsule(this);
    }

    private record Row(String path, String detail, Runnable select) { }

    private void refresh() {
        work(() -> {
            var entries=new java.util.ArrayList<Row>();
            entries.add(storageRow());
            for (var status:catalog.status(scope)) {
                var mount=status.mount();
                entries.add(new Row(mount.target(), "Android → Linux · " + getString(!status.available()
                        ? R.string.folder_unavailable : mount.writable() ? R.string.folder_rw : R.string.folder_ro),
                        () -> confirmRemoval(mount.target(),R.string.folder_forget,R.string.folder_forget_message,() -> {
                            catalog.forget(mount); changed(scope); return null;
                        })));
            }
            for (var root:provider.shares(scope)) {
                String path=(root.user().isEmpty() ? "" : root.user()+": ")+root.directory();
                entries.add(new Row(path,"Linux → Android · "+getString(root.writable() ? R.string.folder_rw : R.string.folder_ro),
                        () -> confirmRemoval(path,R.string.folder_stop,R.string.folder_stop_message,() -> {
                            provider.unpublish(root); return null;
                        })));
            }
            return entries;
        }, entries -> {
            rows=entries;
            var labels=rows.stream().map(row -> java.util.Map.of("path",row.path(),"mode",row.detail())).toList();
            list.setAdapter(new SimpleAdapter(this,labels,android.R.layout.simple_list_item_2,
                    new String[]{"path","mode"},new int[]{android.R.id.text1,android.R.id.text2}));
            if (pending!=null) access();
        });
    }

    private void confirmRemoval(String path,int action,int message,Callable<Void> remove) {
        new AlertDialog.Builder(this).setTitle(action).setMessage(getString(message,path))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(action,(dialog,i) -> work(remove,unused -> refresh())).show();
    }

    private String storageLabel(PhoneStorage mode) {
        return getString(switch (mode) {
            case OFF -> R.string.folder_storage_off;
            case READ_ONLY -> R.string.folder_ro;
            case READ_WRITE -> R.string.folder_rw;
        });
    }

    private Row storageRow() {
        String title=getString(R.string.folder_storage);
        try {
            var settings=storageSettings(scope);
            PhoneStorage mode=settings.phoneStorage();
            String detail=storageLabel(mode);
            if (settings.missingGrant(mode)) detail+=" · "+getString(R.string.folder_unavailable);
            return new Row(title,detail,() -> chooseStorage(settings,mode));
        } catch (java.io.IOException | IllegalStateException | IllegalArgumentException error) {
            // A bad launch record must not block removal of this mount or management of other grants.
            return new Row(title,getString(R.string.folder_unavailable),() -> new AlertDialog.Builder(this)
                    .setTitle(title).setMessage(error.getMessage())
                    .setPositiveButton(R.string.folder_storage_off,(d,i) -> saveStorage(PhoneStorage.OFF))
                    .setNegativeButton(android.R.string.cancel,null).show());
        }
    }

    private void chooseStorage(PhoneStorage.Settings settings,PhoneStorage current) {
        var choices=List.of(PhoneStorage.OFF,PhoneStorage.READ_ONLY,PhoneStorage.READ_WRITE);
        String[] labels=choices.stream().map(this::storageLabel).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(R.string.folder_storage)
                .setSingleChoiceItems(labels,choices.indexOf(current),null)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok,(dialog,i) -> {
                    int selected=((AlertDialog)dialog).getListView().getCheckedItemPosition();
                    var mode=choices.get(selected);
                    if (settings.missingGrant(mode)) requestStorage(mode);
                    else if (mode!=current) saveStorage(mode);
                    else refresh();
                }).show();
    }

    private void requestStorage(PhoneStorage mode) {
        new AlertDialog.Builder(this).setTitle(R.string.folder_storage)
                .setMessage(R.string.folder_storage_permission)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.folder_storage_settings,(dialog,i) -> {
                    pendingStorage=mode;
                    try {
                        startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.fromParts("package",getPackageName(),null)),REQUEST_STORAGE);
                    } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                        pendingStorage=null;
                        error(unavailable);
                    }
                }).show();
    }

    private void saveStorage(PhoneStorage mode) {
        work(() -> {
            var settings=storageSettings(scope);
            if (settings.missingGrant(mode))
                throw new java.io.IOException(getString(R.string.folder_storage_denied));
            settings.phoneStorage(mode);
            return storageLabel(mode);
        },label -> {
            android.widget.Toast.makeText(this,getString(R.string.folder_next,PhoneStorage.TARGET+": "+label),
                    android.widget.Toast.LENGTH_LONG).show();
            refresh();
        });
    }

    private void publish() {
        var fields=new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding=Math.round(20*getResources().getDisplayMetrics().density);
        fields.setPadding(padding,0,padding,0);
        var path=new android.widget.EditText(this);
        path.setSingleLine(); path.setHint(R.string.folder_path); fields.addView(path);
        var user=new android.widget.EditText(this);
        // A publication captures its account; never reinterpret an existing grant after a settings change.
        user.setText(new io.github.mekhontsev.magicdesk.GuestSessionSettings(this, scope).defaults().user());
        user.setSingleLine(); user.setHint(R.string.folder_user); fields.addView(user);
        var write=new android.widget.CheckBox(this);
        write.setText(R.string.folder_rw); fields.addView(write);
        var dialog=new AlertDialog.Builder(this).setTitle(R.string.folder_publish)
                .setMessage(R.string.folder_publication).setView(fields)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.folder_publish,null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String directory=path.getText().toString(),name=user.getText().toString().strip();
            boolean writable=write.isChecked();
            if (directory.isEmpty()) { path.setError(getString(R.string.folder_path)); return; }
            dialog.dismiss();
            work(() -> provider.publish(scope,label,directory,name,writable,cancellation),root -> refresh());
        });
    }

    private void pick() {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                FolderMounts.READ|FolderMounts.WRITE|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),PICK_TREE); }
        catch (RuntimeException e) { error(e); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==REQUEST_STORAGE) {
            var mode=pendingStorage;
            pendingStorage=null;
            // Android Settings does not return the permission in the activity result.
            if (mode!=null && PhoneStorage.granted()) saveStorage(mode);
            else refresh();
            return;
        }
        if (request!=PICK_TREE) return;
        if (result!=RESULT_OK || data==null || data.getData()==null) return;
        if ((data.getFlags()&(FolderMounts.READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) !=
                (FolderMounts.READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) {
            error(new IllegalArgumentException("This provider did not grant persistent read access")); return;
        }
        int flags=data.getFlags();
        Uri tree=data.getData();
        work(() -> {
            catalog.checkSource(scope,tree);
            var source=new DocumentTree(getContentResolver(),new FolderMounts.Mount(scope,tree,"",true),true,cancellation);
            return source.stat(source.root());
        },info -> {
            pendingName=info.name();
            offered=(info.flags()&android.provider.DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE)!=0
                    ? flags : flags&~FolderMounts.WRITE;
            pending=tree; writeSelected=false; access();
        });
    }
    private void access() {
        if (accessDialog!=null) return;
        Uri tree=pending;
        boolean write=(offered&FolderMounts.WRITE)!=0;
        String ro=getString(R.string.folder_ro),rw=getString(R.string.folder_rw);
        var dialog=new AlertDialog.Builder(this).setTitle(R.string.folder_access)
                .setSingleChoiceItems(write ? new String[]{ro,rw} : new String[]{ro},write && writeSelected ? 1 : 0,
                        (d,i) -> writeSelected=i==1)
                .setNegativeButton(android.R.string.cancel,(d,i) -> pending=null)
                .setOnCancelListener(d -> pending=null)
                .setPositiveButton(R.string.folder_connect,(d,i) -> {
                    boolean writable=((AlertDialog)d).getListView().getCheckedItemPosition()==1;
                    pending=null;
                    work(() -> {
                        var row=catalog.remember(scope,tree,pendingName,offered,writable);
                        changed(scope);
                        return row;
                    },row -> {
                        android.widget.Toast.makeText(this,getString(R.string.folder_next,row.target()),android.widget.Toast.LENGTH_LONG).show();
                        refresh();
                    });
                }).create();
        accessDialog=dialog;
        dialog.setOnDismissListener(d -> accessDialog=null);
        dialog.show();
    }
    private <T> void work(Callable<T> task,Consumer<T> done) {
        add.setEnabled(false); share.setEnabled(false); list.setEnabled(false);
        worker.execute(() -> {
            try { var value=task.call(); runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) {
                add.setEnabled(true); share.setEnabled(true); list.setEnabled(true); done.accept(value);
            }}); }
            catch (Exception e) { runOnUiThread(() -> { if (!isDestroyed() && !isFinishing()) {
                add.setEnabled(true); share.setEnabled(true); list.setEnabled(true); error(e);
            }}); }
        });
    }
    private void error(Exception e) {
        new AlertDialog.Builder(this).setMessage(e.getMessage()==null ? e.toString() : e.getMessage())
                .setPositiveButton(android.R.string.ok,null).show();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("tree",pending); state.putInt("offered",offered);
        state.putString("name",pendingName);
        state.putBoolean("writeSelected",writeSelected);
        if (pendingStorage!=null) state.putString("storage",pendingStorage.name());
    }
    @Override protected void onDestroy() {
        if (accessDialog!=null) accessDialog.dismiss();
        cancellation.cancel(); worker.shutdown(); super.onDestroy();
    }
}
