package io.github.mekhontsev.magicdesk;

import android.annotation.TargetApi;
import android.app.appfunctions.AppFunctionException;
import android.app.appfunctions.AppFunctionService;
import android.app.appfunctions.ExecuteAppFunctionRequest;
import android.app.appfunctions.ExecuteAppFunctionResponse;
import android.app.appsearch.GenericDocument;
import android.content.pm.SigningInfo;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Android 16 system-agent adapter for the shared automation gateway. */
@TargetApi(36)
public final class MagicDeskAppFunctionService
        extends AppFunctionService {
    private static final String RESULT_NAMESPACE = "magicdesk-appfunctions";
    private static final String RESULT_SCHEMA = "MagicDeskAutomationResult";
    private static final AtomicLong NEXT_RESULT_ID = new AtomicLong();

    private volatile AppFunctionRequestQueue mRequests;

    @Override
    public void onCreate() {
        super.onCreate();
        mRequests = new AppFunctionRequestQueue(Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "MagicDeskAppFunctions")));
    }

    @Override
    public void onDestroy() {
        final AppFunctionRequestQueue requests = mRequests;
        mRequests = null;
        if (requests != null) {
            requests.close();
        }
        super.onDestroy();
    }

    @Override
    public void onExecuteFunction(
            final ExecuteAppFunctionRequest request,
            final String callingPackage,
            final SigningInfo callingPackageSigningInfo,
            final CancellationSignal cancellationSignal,
            final OutcomeReceiver<ExecuteAppFunctionResponse,
                    AppFunctionException> callback) {
        final AppFunctionRequestQueue requests = mRequests;
        if (requests == null) {
            callback.onError(error(
                    AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
                    "MagicDesk automation is unavailable"));
            return;
        }
        final AtomicBoolean delivered = new AtomicBoolean();
        final var future = requests.create(
                () -> execute(request, cancellationSignal, delivered, callback),
                failure -> {
                    final boolean cancelled = failure instanceof CancellationException;
                    deliverError(delivered, callback, cancelled ? AppFunctionException.ERROR_CANCELLED
                            : AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
                            cancelled ? "App Function cancelled or service stopped" : usefulMessage(failure));
                });
        cancellationSignal.setOnCancelListener(() -> future.cancel(true));
        future.submit();
    }

    private void execute(
            final ExecuteAppFunctionRequest request,
            final CancellationSignal cancellationSignal,
            final AtomicBoolean delivered,
            final OutcomeReceiver<ExecuteAppFunctionResponse,
                    AppFunctionException> callback) {
        if (cancellationSignal.isCanceled()) {
            deliverError(
                    delivered,
                    callback,
                    AppFunctionException.ERROR_CANCELLED,
                    "App Function cancelled");
            return;
        }
        try {
            final DesktopAutomationController automation =
                    new DesktopAutomationController(this);
            final String identifier = request.getFunctionIdentifier();
            final GenericDocument parameters = request.getParameters();
            final DesktopAutomationResult result;
            switch (identifier) {
                case MagicDeskAppFunctionCatalog.GET_DESKTOP_STATE:
                    result = DesktopAutomationResult.success(
                            "ok", automation.stateReader().state());
                    break;
                case MagicDeskAppFunctionCatalog.START_DESKTOP:
                    final JSONObject startArguments = displayArguments(parameters);
                    if (!startArguments.has("displayId")) {
                        startArguments.put("target", optionalString(parameters, "target", "auto"));
                    }
                    result = automation.execute(
                            "start_desktop", startArguments, false);
                    break;
                case MagicDeskAppFunctionCatalog.CLOSE_DESKTOP:
                    result = automation.execute(
                            "close_desktop", displayArguments(parameters), false);
                    break;
                case MagicDeskAppFunctionCatalog.LAUNCH_APP:
                    result = automation.execute(
                            "launch_app",
                            displayArguments(parameters)
                                    .put("appIdentity", requiredString(
                                            parameters, "appIdentity"))
                                    .put("mode", optionalString(
                                            parameters, "mode", "auto")),
                            false);
                    break;
                case MagicDeskAppFunctionCatalog.OPEN_SETTINGS:
                    result = automation.execute(
                            "open_settings", displayArguments(parameters), false);
                    break;
                case MagicDeskAppFunctionCatalog.INVOKE_ANDROID_ACTION:
                    final JSONObject actionParameters = objectArgument(parameters, "parametersJson");
                    actionParameters.put(
                            "actionId",
                            requiredString(parameters, "actionId"));
                    result = automation.execute(
                            "invoke_android_action",
                            actionParameters,
                            false);
                    break;
                case MagicDeskAppFunctionCatalog.LIST_ANDROID_ACTIONS:
                    result = automation.execute(
                            "list_android_actions", new JSONObject(), false);
                    break;
                case MagicDeskAppFunctionCatalog.GET_ANDROID_ACTIVITY_RESULT:
                    final JSONObject resultOptions = objectArgument(parameters, "optionsJson");
                    resultOptions.put(
                            "requestId",
                            requiredString(parameters, "requestId"));
                    result = automation.execute(
                            "get_intent_result", resultOptions, false);
                    break;
                default:
                    deliverError(
                            delivered,
                            callback,
                            AppFunctionException.ERROR_FUNCTION_NOT_FOUND,
                            "Unknown MagicDesk App Function");
                    return;
            }
            if (!result.success) {
                deliverError(
                        delivered,
                        callback,
                        AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
                        result.message);
                return;
            }
            final GenericDocument response = new GenericDocument.Builder<>(
                    RESULT_NAMESPACE,
                    Long.toString(NEXT_RESULT_ID.incrementAndGet()),
                    RESULT_SCHEMA)
                    .setPropertyString(
                            ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE,
                            result.toJson().toString())
                    .build();
            if (delivered.compareAndSet(false, true)) {
                callback.onResult(new ExecuteAppFunctionResponse(response));
            }
        } catch (IllegalArgumentException error) {
            deliverError(
                    delivered,
                    callback,
                    AppFunctionException.ERROR_INVALID_ARGUMENT,
                    usefulMessage(error));
        } catch (JSONException | RuntimeException error) {
            deliverError(
                    delivered,
                    callback,
                    AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
                    usefulMessage(error));
        }
    }

    static JSONObject displayArguments(final GenericDocument parameters)
            throws org.json.JSONException {
        final JSONObject result = new JSONObject();
        final Object value = parameters == null ? null : parameters.getProperty("displayId");
        if (value != null) {
            if (!(value instanceof long[] values) || values.length != 1 || values[0] < 0 || values[0] > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("displayId must be a nonnegative integer");
            }
            result.put("displayId", (int) values[0]);
        }
        return result;
    }

    private static String requiredString(
            final GenericDocument parameters, final String name) {
        final String value = optionalString(parameters, name, null);
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    static JSONObject objectArgument(GenericDocument parameters, String name) {
        String text = optionalString(parameters, name, null);
        if (text == null) return new JSONObject();
        try { return AutomationCommandArguments.parseObject(text); }
        catch (JSONException error) { throw new IllegalArgumentException(name + " must contain one JSON object", error); }
    }

    private static String optionalString(
            final GenericDocument parameters,
            final String name,
            final String defaultValue) {
        final Object value = parameters == null ? null : parameters.getProperty(name);
        if (value == null) return defaultValue;
        if (!(value instanceof String[] strings) || strings.length != 1 || strings[0] == null) {
            throw new IllegalArgumentException(name + " must be one string");
        }
        final String text = strings[0].trim();
        return text.isEmpty() ? defaultValue : text;
    }

    private static void deliverError(
            final AtomicBoolean delivered,
            final OutcomeReceiver<ExecuteAppFunctionResponse,
                    AppFunctionException> callback,
            final int code,
            final String message) {
        if (delivered.compareAndSet(false, true)) {
            callback.onError(error(code, message));
        }
    }

    private static AppFunctionException error(
            final int code, final String message) {
        return new AppFunctionException(code, message == null ? "" : message);
    }

    private static String usefulMessage(final Throwable error) {
        final String message = error.getMessage();
        return message == null || message.trim().isEmpty()
                ? error.getClass().getSimpleName() : message.trim();
    }
}
