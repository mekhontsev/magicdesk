package io.github.mekhontsev.magicdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import java.io.IOException;

/** What the user is authorizing: an entry point or one particular live task, never an arbitrary Intent. */
record AndroidWindowTarget(Context context, AppItem app, ComponentName component, TaskRepository.TaskEntry task,
        Installation installation, android.content.Intent builtIn) {
    record Installation(ComponentName component, int uid, long updated, android.os.IBinder authority) { }
    static AndroidWindowTarget resolve(Context context, AppItem app) throws IOException, PackageManager.NameNotFoundException {
        var pm = context.getPackageManager();
        var intent = app.launchTarget.resolve(pm);
        ComponentName component = intent == null ? null : intent.getComponent();
        if (component == null || !app.packageName.equals(component.getPackageName())
                || !AppProfile.current(context).owns(app.profile.userId)) {
            throw new IOException("Application no longer available");
        }
        var info = pm.getActivityInfo(component, 0);
        var authorization = AndroidActivityAuthorization.inspect(pm, info, context.getPackageName());
        if (!authorization.allowed() || authorization.requiresAppIdentity())
            throw new IOException("Application launch denied");
        TaskRepository.TaskEntry existing = null;
        if (!DesktopTaskInstancePolicy.supportsNewWindow(info.launchMode, info.documentLaunchMode)) {
            var tasks = TaskRepository.loadAllNow();
            if (!tasks.available) throw new IOException(tasks.error);
            var identity = LaunchActivityIdentity.resolve(app.profile.userId, pm, component);
            existing = ApplicationTaskPlacement.selectExisting(identity, tasks, -1);
            if (existing != null && !TaskRepository.isTransferable(existing))
                throw new IOException("Application task cannot be transferred");
        }
        var install = new Installation(component, info.applicationInfo.uid,
                pm.getPackageInfo(app.packageName, 0).lastUpdateTime, ShellAccess.windowServiceIdentity());
        return new AndroidWindowTarget(context, app, component, existing, install, null);
    }

    static AndroidWindowTarget builtIn(Context context, AppItem app, android.content.Intent intent)
            throws IOException, PackageManager.NameNotFoundException {
        var component = intent.getComponent();
        if (component == null || !context.getPackageName().equals(component.getPackageName())
                || !component.getPackageName().equals(app.packageName)
                || !component.getClassName().equals(app.launchTarget.activityClassName)
                || BuiltInDesktopAppCatalog.findComponent(component.getClassName()) == null
                || component.getClassName().equals(ComposedDesktopActivity.class.getName())
                || !AppProfile.current(context).owns(app.profile.userId))
            throw new IOException("Invalid built-in window");
        var pm = context.getPackageManager();
        var info = pm.getActivityInfo(component, 0);
        if (!info.exported || !info.enabled) throw new IOException("Unavailable built-in window");
        var installation = new Installation(component, info.applicationInfo.uid,
                pm.getPackageInfo(app.packageName, 0).lastUpdateTime, ShellAccess.windowServiceIdentity());
        return new AndroidWindowTarget(context, app, component, null, installation, new android.content.Intent(intent));
    }

    void revalidate() throws IOException, PackageManager.NameNotFoundException {
        var current = builtIn == null ? resolve(context, app) : builtIn(context, app, builtIn);
        if (!installation.equals(current.installation) || !sameTask(task, current.task))
            throw new IOException("Application or task changed during selection");
    }

    static boolean sameTask(TaskRepository.TaskEntry previous, TaskRepository.TaskEntry current) {
        if (previous == null || current == null) return previous == current;
        return previous.taskId == current.taskId && previous.displayId == current.displayId
                && previous.userId == current.userId && previous.packageName.equals(current.packageName)
                && java.util.Objects.equals(previous.componentName, current.componentName);
    }
}
