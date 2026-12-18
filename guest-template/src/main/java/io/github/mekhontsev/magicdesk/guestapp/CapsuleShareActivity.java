package io.github.mekhontsev.magicdesk.guestapp;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.mekhontsev.magicdesk.SharedContent;
import io.github.mekhontsev.magicdesk.documents.LinuxImport;
import io.github.mekhontsev.magicdesk.documents.LocalLinuxCommand;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Sharing is a confirmed write, not a launch, a published folder or an implicit terminal paste. */
public final class CapsuleShareActivity extends Activity {
    private Transfer transfer;
    private EditText directory, filename;
    private TextView message, filenameCaption;
    private Button save;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        transfer=(Transfer)getLastNonConfigurationInstance();
        if (transfer==null) {
            if (state!=null && state.getBoolean("saving")) {
                fail(getString(R.string.capsule_interrupted)); return;
            }
            if (!Files.isDirectory(EnvironmentCommand.store(getDataDir()))) {
                fail(getString(R.string.capsule_empty)); return;
            }
            try {
                transfer=new Transfer(getApplicationContext(),SharedContent.receive(getIntent()));
                transfer.inspect(state==null ? 0 : state.getInt("completed"));
            } catch (RuntimeException invalid) { fail(getString(R.string.capsule_invalid_share)); return; }
        }
        var scroll=new ScrollView(this);
        var form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.round(20*getResources().getDisplayMetrics().density);
        form.setPadding(pad,pad,pad,pad);
        var title=new TextView(this);
        title.setTextSize(20);
        title.setText(getString(R.string.capsule_save_to,getApplicationInfo().loadLabel(getPackageManager())));
        form.addView(title);
        message=new TextView(this);
        message.setPadding(0,pad/2,0,pad/2);
        form.addView(message);
        directory=field(form,R.string.capsule_directory);
        directory.setText(state==null ? "~" : state.getString("directory","~"));
        filename=field(form,R.string.capsule_filename);
        if (state!=null) filename.setText(state.getString("filename",""));
        var buttons=new LinearLayout(this);
        buttons.setGravity(android.view.Gravity.END);
        var cancel=new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(v -> finish());
        buttons.addView(cancel);
        save=new Button(this);
        save.setText(R.string.capsule_save);
        save.setFilterTouchesWhenObscured(true);
        save.setOnClickListener(v -> {
            String path=directory.getText().toString().strip();
            String name=filename.getText().toString().strip();
            if (name.isEmpty() && transfer.items.size()==1) name=transfer.items.get(0).name();
            transfer.save(path,name);
        });
        buttons.addView(save);
        form.addView(buttons);
        scroll.addView(form);
        setContentView(scroll);
        transfer.changed=this::render;
        render();
    }

    private EditText field(LinearLayout form, int label) {
        var field=new EditText(this);
        field.setSingleLine();
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setHint(label);
        field.setId(View.generateViewId());
        var caption=new TextView(this);
        if (label==R.string.capsule_filename) filenameCaption=caption;
        caption.setText(label);
        caption.setLabelFor(field.getId());
        form.addView(caption);
        form.addView(field);
        return field;
    }

    private void fail(String message) { Toast.makeText(this,message,Toast.LENGTH_LONG).show(); finish(); }

    private void render() {
        if (isFinishing() || isDestroyed()) return;
        if (transfer.complete) {
            Toast.makeText(this,transfer.message,Toast.LENGTH_LONG).show();
            setResult(RESULT_OK);
            finish();
            return;
        }
        boolean edit=transfer.items!=null && !transfer.saving;
        boolean single=edit && transfer.items.size()==1;
        save.setEnabled(edit);
        directory.setEnabled(edit);
        filename.setVisibility(single ? View.VISIBLE : View.GONE);
        filenameCaption.setVisibility(filename.getVisibility());
        if (single) filename.setHint(transfer.items.get(0).name());
        message.setText(transfer.message);
    }

    @Override public Object onRetainNonConfigurationInstance() { return transfer; }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (directory==null) return;
        state.putString("directory",directory.getText().toString());
        state.putString("filename",filename.getText().toString());
        state.putBoolean("saving",transfer.saving || transfer.complete);
        state.putInt("completed",transfer.completed);
    }
    @Override protected void onDestroy() {
        if (transfer!=null) {
            transfer.changed=null;
            if (!isChangingConfigurations()) transfer.cancel.cancel();
        }
        super.onDestroy();
    }

    private static final class Transfer {
        final Context context;
        final String user;
        final SharedContent content;
        final CancellationSignal cancel=new CancellationSignal();
        final Handler main=new Handler(Looper.getMainLooper());
        List<LinuxImport.Item> items;
        Runnable changed;
        int completed;
        boolean saving, complete;
        String message;

        Transfer(Context context, SharedContent content) {
            this.context=context; this.content=content;
            user=EnvironmentCommand.settings(context).defaults().user();
            message=context.getString(R.string.capsule_reading);
        }

        void inspect(int alreadySaved) {
            completed=alreadySaved;
            new Thread(() -> {
                try {
                    content.requireReadGrants(context);
                    var sources=new ArrayList<LinuxImport.Item>();
                    var resolver=context.getContentResolver();
                    for (var file : content.files()) {
                        cancel.throwIfCanceled();
                        String fallback="file-"+(sources.size()+1);
                        String suggested=SharedContent.displayName(resolver,file,fallback,cancel);
                        sources.add(new LinuxImport.Item(LinuxImport.suggested(suggested,fallback), () -> {
                            var descriptor=resolver.openAssetFileDescriptor(file,"r",cancel);
                            if (descriptor==null) throw new IOException("Cannot open shared file");
                            try { return descriptor.createInputStream(); }
                            catch (IOException | RuntimeException error) { descriptor.close(); throw error; }
                        }));
                    }
                    String text=content.text().isEmpty() && !content.html().isEmpty()
                            ? android.text.Html.fromHtml(content.html(),android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                            : content.text();
                    if (!text.isEmpty()) sources.add(new LinuxImport.Item("text.txt",
                            () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
                    var pending=LinuxImport.remaining(sources,alreadySaved);
                    main.post(() -> {
                        items=pending;
                        showRemaining(null);
                    });
                } catch (RuntimeException error) {
                    main.post(() -> { message=context.getString(R.string.capsule_invalid_share); notifyChanged(); });
                }
            },"CapsuleShare-read").start();
        }

        void showRemaining(Exception failure) {
            var lines=new ArrayList<String>();
            if (completed>0 || failure!=null)
                lines.add(context.getString(R.string.capsule_failed,completed,items.size()));
            if (failure!=null && failure.getMessage()!=null) lines.add(failure.getMessage());
            if (!user.isEmpty()) lines.add(user);
            for (var item : items) lines.add(item.name());
            message=String.join("\n",lines);
            notifyChanged();
        }

        void save(String path, String name) {
            if (items==null || saving) return;
            saving=true;
            message=context.getString(R.string.capsule_saving);
            notifyChanged();
            new Thread(() -> {
                var saved=new ArrayList<String>();
                try {
                    var batch=items.size()==1 ? List.of(new LinuxImport.Item(name,items.get(0).source())) : items;
                    var store=EnvironmentCommand.store(context.getDataDir());
                    LinuxImport.save(LocalLinuxCommand.capsule(context).files(store),user,path,batch,cancel,saved::add);
                    main.post(() -> {
                        complete=true;
                        message=path+"/"+String.join(", ",saved);
                        notifyChanged();
                    });
                } catch (RuntimeException | IOException error) {
                    main.post(() -> {
                        completed+=saved.size();
                        items=LinuxImport.remaining(items,saved.size());
                        saving=false;
                        showRemaining(error);
                    });
                }
            },"CapsuleShare-copy").start();
        }

        void notifyChanged() { if (changed!=null) changed.run(); }
    }
}
