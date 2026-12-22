package io.github.mekhontsev.magicdesk;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

/** Shared command execution; transport adapters own framing and client authorization. */
final class AutomationCommands implements AutoCloseable {
    private final Context mContext;
    private final DesktopAutomationController mAutomation;
    private final DesktopAutomationFileTools mFiles =
            new DesktopAutomationFileTools();
    private final DesktopAutomationConsoleSessions mConsole =
            new DesktopAutomationConsoleSessions();
    private final DesktopAutomationTerminalWindows mTerminals =
            new DesktopAutomationTerminalWindows();
    private final DesktopAutomationTmuxSessions mTmux;
    private final AutomationFileTransfers mTransfers;
    private final UiAutomation mUi;
    private final ShellFileSystem mAppFiles = new ShellFileSystem();
    private final AutomationPointer mPointer = new AutomationPointer();
    private final DbusAutomation mDbus = new DbusAutomation();
    private UserInteractions mInteractions;
    private volatile boolean mClosed;

    AutomationCommands(final Context context) {
        mContext = context.getApplicationContext();
        mAutomation = new DesktopAutomationController(mContext);
        mUi = new UiAutomation(mContext);
        mTmux = new DesktopAutomationTmuxSessions(mContext, mTerminals);
        mTransfers = new AutomationFileTransfers(mContext.getFilesDir().toPath().resolve("automation-transfers"),
                new ShellAutomationTransferStorage());
    }

    @Override
    public void close() {
        final UserInteractions interactions;
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
            interactions = mInteractions;
            mInteractions = null;
        }
        ResourceCleanup.run(() -> { if (interactions != null) interactions.close(); },
                mPointer::close, mAppFiles::close, mUi::close, mDbus::close, mConsole::closeAll);
    }

    DesktopAutomationStateReader stateReader() { return mAutomation.stateReader(); }
    void restoreUpdatePower(AppUpdatePowerState state) { mUi.restoreUpdatePower(state); }

    private synchronized UserInteractions interactions() {
        if (mClosed) throw new IllegalStateException("command runtime is closed");
        if (mInteractions == null) mInteractions = UserInteractions.get(mContext);
        return mInteractions;
    }

    DesktopAutomationResult execute(
            final String name,
            final JSONObject arguments) throws JSONException {
        return execute(name, arguments, mConsole);
    }

    DesktopAutomationResult execute(String name, JSONObject arguments,
            DesktopAutomationConsoleSessions consoles) throws JSONException {
        return execute(name, arguments, consoles, consoles);
    }

    void revokePointer(Object owner) { mPointer.revoke(owner); }

    DesktopAutomationResult executeScoped(String name, JSONObject arguments, Object owner) throws JSONException {
        return execute(name, arguments, mConsole, owner);
    }

    private DesktopAutomationResult execute(String name, JSONObject arguments,
            DesktopAutomationConsoleSessions consoles, Object owner) throws JSONException {
        if (mClosed) return DesktopAutomationResult.failure(DesktopAutomationErrorCode.HOST_UNAVAILABLE,
                "Command runtime is closed", false);
        try {
            AutomationCommandCatalog.check(name, arguments);
            if (name.startsWith("input.pointer_")) return mPointer.execute(owner, name, arguments);
            if (name.equals("move_pointer") || name.equals("click_pointer") || name.equals("input.gesture"))
                return mPointer.once(() -> executeChecked(name, arguments, consoles));
            return AutomationFollowUp.attach(name, arguments, executeChecked(name, arguments, consoles));
        } catch (IllegalArgumentException | JSONException error) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.INVALID_ARGUMENT,
                    ShellAccess.usefulMessage(error), false);
        } catch (RuntimeException error) {
            return DesktopAutomationResult.failure(
                    DesktopAutomationErrorCode.ACTION_FAILED,
                    ShellAccess.usefulMessage(error), false);
        }
    }

    private DesktopAutomationResult executeChecked(
            final String name,
            final JSONObject arguments, DesktopAutomationConsoleSessions consoles) throws JSONException {
        final JSONObject args = arguments == null
                ? new JSONObject() : arguments;
        final JSONObject data;
        if (name.equals("device.set_black_screen")) return AutomationBlackScreen.execute(args);
        if (args.has("graphicsSessionId")) return AutomationGraphicsOutput.execute(name, args);
        if (name.startsWith("appearance.")) return AutomationAppearance.execute(name, args);
        if (name.equals("get_operation")) return DesktopAutomationResult.success("ok",
                consoles.operations.require(args.getString("operationId")).status(
                        AutomationJsonArguments.optionalInt(args, "timeoutMillis", 0)));
        if (name.startsWith("graphics.")) return AutomationGraphics.execute(name, args, consoles.operations);
        if (name.startsWith("guest.")) return AutomationGuestEnvironments.execute(name, args);
        if (name.equals("dialog.show") || name.equals("notification.post")
                || name.equals("interaction.result") || name.equals("interaction.close")) {
            return DesktopAutomationResult.success("ok", interactions().execute(name, args));
        }
        if (name.startsWith("ui.") || name.startsWith("input.") || name.equals("send_key") || name.startsWith("device.") || name.startsWith("dbus.") || name.startsWith("linux.")) {
            try {
                final JSONObject result = name.startsWith("dbus.") ? mDbus.execute(name, args)
                        : name.startsWith("linux.") ? LinuxSessionCommands.execute(name, args) : mUi.execute(name, args);
                if (result.has("accepted") && !result.getBoolean("accepted")) {
                    return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED,
                            "Application declined the UI action", false, result);
                }
                return DesktopAutomationResult.success("ok", result);
            } catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED,
                        ShellAccess.usefulMessage(error), false);
            }
        }
        if (name.equals("app.update") || name.equals("app.update_status")) {
            try {
                return DesktopAutomationResult.success("ok", name.equals("app.update") ? MagicDeskAppUpdates.start(mContext, args, mUi, mTransfers)
                        : MagicDeskAppUpdates.observe(mContext, args.getString("updateId")));
            } catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.ACTION_FAILED,
                        ShellAccess.usefulMessage(error), name.equals("app.update_status"));
            }
        }
        if (name.startsWith("files.upload_") || name.startsWith("files.download_")) {
            try {
                return DesktopAutomationResult.success("ok", args.has("consoleSessionId")
                        ? mTransfers.execute(name, args, consoles.transferStorage(args.getString("consoleSessionId"), mAppFiles))
                        : mTransfers.execute(name, args));
            } catch (java.io.IOException error) {
                return DesktopAutomationResult.failure(DesktopAutomationErrorCode.FILE_ACCESS_FAILED,
                        ShellAccess.usefulMessage(error), true);
            }
        }
        switch (name) {
            case "inspect_workspace":
                return AutomationWorkspace.inspect(args);
            case "set_task_state":
                return AutomationWorkspace.setTaskState(args);
            case "get_state":
                data = mAutomation.stateReader().state();
                data.put("automationAwake", mUi.awakeState());
                return DesktopAutomationResult.success("ok", data);
            case "get_pointer_state":
                data = mAutomation.stateReader().pointerState(args);
                return DesktopAutomationResult.success("ok", data);
            case "list_displays":
                data = mAutomation.stateReader().displays();
                return DesktopAutomationResult.success("ok", data);
            case "list_tasks":
                data = mAutomation.stateReader().tasks(args);
                return DesktopAutomationResult.success("ok", data);
            case "list_apps":
                data = mAutomation.stateReader().apps(args);
                return DesktopAutomationResult.success("ok", data);
            case "get_app_presentation":
                data = mAutomation.stateReader().appPresentation(args);
                return DesktopAutomationResult.success("ok", data);
            case "list_ui_elements":
                data = mAutomation.stateReader().uiElements(args);
                return DesktopAutomationResult.success("ok", data);
            case "get_events":
                data = mAutomation.stateReader().events(
                        args.has("afterId") ? Math.max(0L, AutomationJsonArguments.requiredLong(args, "afterId")) : 0L,
                        Math.max(1, AutomationJsonArguments.optionalInt(args, "limit", 100)));
                return DesktopAutomationResult.success("ok", data);
            case "get_diagnostics":
                data = mAutomation.stateReader().diagnostics(args.optString("section", "full"));
                return DesktopAutomationResult.success("ok", data);
            case "get_self_test":
                data = mAutomation.stateReader().selfTest(args.optBoolean("includeReport", false));
                return DesktopAutomationResult.success("ok", data);
            case "wait_for_state":
                return mAutomation.waitFor(args);
            default:
                break;
        }
        if (name.startsWith("files.")
                || name.startsWith("console.")
                || name.startsWith("terminal.")
                || name.startsWith("tmux.")) {
            switch (name) {
                case "files.list":
                    return mFiles.list(args);
                case "files.stat":
                    return mFiles.stat(args);
                case "files.create":
                    return mFiles.create(args);
                case "files.rename":
                    return mFiles.rename(args);
                case "console.open":
                    return consoles.open(args);
                case "console.list":
                    return consoles.list();
                case "console.cancel":
                    return consoles.cancel(args);
                case "console.execute":
                    return consoles.execute(mContext, args);
                case "console.status":
                    return consoles.status(args);
                case "console.close":
                    return consoles.close(args);
                case "terminal.open":
                    return mTerminals.open(args);
                case "terminal.attach":
                    return mTerminals.attach(args);
                case "terminal.detach":
                    return mTerminals.detach(args);
                case "terminal.list":
                    return mTerminals.list();
                case "terminal.status":
                    return mTerminals.status(args);
                case "terminal.read":
                    return mTerminals.read(args);
                case "terminal.write":
                    return mTerminals.write(args);
                case "terminal.emit":
                case "tmux.emit":
                    return DesktopAutomationPtyOutput.emit(MagicDeskApplication.applicationContext(), args,
                            name.equals("tmux.emit"));
                case "terminal.send_key":
                    return mTerminals.sendKey(args);
                case "terminal.close":
                    return mTerminals.close(args);
                case "tmux.list":
                    return mTmux.list();
                case "tmux.panes":
                    return mTmux.panes(args);
                case "tmux.open":
                    return mTmux.open(args);
                default:
                    return DesktopAutomationResult.failure("unknown gated tool");
            }
        }
        final DesktopAutomationResult result = mAutomation.execute(
                name,
                args,
                true); // The adapter has established its caller's authority.
        return result;
    }

}
