package de.ffuf.in_app_update

import android.app.Activity
import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.app.Application
import android.content.Intent
import android.content.IntentSender.SendIntentException
import android.os.Bundle
import android.util.Log
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallState
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.*
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result
import io.flutter.plugin.common.PluginRegistry

class InAppUpdatePlugin : FlutterPlugin, MethodCallHandler,
    PluginRegistry.ActivityResultListener, Application.ActivityLifecycleCallbacks, ActivityAware,
    EventChannel.StreamHandler {

    companion object {
        private const val REQUEST_CODE_START_UPDATE = 1276
    }

    private lateinit var channel: MethodChannel
    private lateinit var event: EventChannel
    private var installStateSink: EventChannel.EventSink? = null

    /**
     * The only install state listener, registered once on the manager: sends
     * every state (with the download progress) to Dart and finishes the
     * pending flexible update.
     */
    private val installStateUpdatedListener =
        InstallStateUpdatedListener { state -> onInstallState(state) }

    private var activityBinding: ActivityPluginBinding? = null
    private var lifecycleApplication: Application? = null

    private var updateResult: Result? = null
    private var appUpdateType: Int? = null
    private var appUpdateInfo: AppUpdateInfo? = null
    private var appUpdateManager: AppUpdateManager? = null

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        installStateSink = events
    }

    override fun onCancel(arguments: Any?) {
        installStateSink = null
    }

    private fun onInstallState(state: InstallState) {
        installStateSink?.success(
            mapOf(
                "installStatus" to state.installStatus(),
                "bytesDownloaded" to state.bytesDownloaded(),
                "totalBytesToDownload" to state.totalBytesToDownload(),
                "installErrorCode" to state.installErrorCode(),
                "packageName" to state.packageName()
            )
        )
        if (appUpdateType != AppUpdateType.FLEXIBLE) return
        val pending = updateResult ?: return
        when {
            state.installStatus() == InstallStatus.DOWNLOADED -> {
                updateResult = null
                pending.success(null)
            }
            state.installErrorCode() != InstallErrorCode.NO_ERROR -> {
                updateResult = null
                pending.error("IN_APP_UPDATE_FAILED", state.installErrorCode().toString(), null)
            }
            state.installStatus() == InstallStatus.FAILED -> {
                updateResult = null
                pending.error("IN_APP_UPDATE_FAILED", "The download failed.", null)
            }
            state.installStatus() == InstallStatus.CANCELED -> {
                updateResult = null
                pending.error("USER_DENIED_UPDATE", "The download was canceled.", null)
            }
        }
    }

    override fun onAttachedToEngine(flutterPluginBinding: FlutterPlugin.FlutterPluginBinding) {
        channel = MethodChannel(flutterPluginBinding.binaryMessenger, "de.ffuf.in_app_update/methods")
        channel.setMethodCallHandler(this)

        event = EventChannel(flutterPluginBinding.binaryMessenger, "de.ffuf.in_app_update/stateEvents")
        event.setStreamHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        event.setStreamHandler(null)
        appUpdateManager?.unregisterListener(installStateUpdatedListener)
        appUpdateManager = null
        lifecycleApplication?.unregisterActivityLifecycleCallbacks(this)
        lifecycleApplication = null
    }

    override fun onMethodCall(call: MethodCall, result: Result) {
        when (call.method) {
            "checkForUpdate" -> checkForUpdate(result)
            "performImmediateUpdate" -> performImmediateUpdate(result)
            "startFlexibleUpdate" -> startFlexibleUpdate(result)
            "completeFlexibleUpdate" -> completeFlexibleUpdate(result)
            else -> result.notImplemented()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CODE_START_UPDATE) return false
        if (appUpdateType == AppUpdateType.IMMEDIATE) {
            when (resultCode) {
                RESULT_CANCELED -> {
                    updateResult?.error("USER_DENIED_UPDATE", resultCode.toString(), null)
                }
                RESULT_OK -> {
                    updateResult?.success(null)
                }
                else -> {
                    updateResult?.error("IN_APP_UPDATE_FAILED", "Some other error prevented either the user from providing consent or the update to proceed.", null)
                }
            }
            updateResult = null
        } else if (appUpdateType == AppUpdateType.FLEXIBLE) {
            // RESULT_OK = the player accepted: the result waits for the
            // download (DOWNLOADED in onInstallState).
            when (resultCode) {
                RESULT_CANCELED -> {
                    updateResult?.error("USER_DENIED_UPDATE", resultCode.toString(), null)
                    updateResult = null
                }
                ActivityResult.RESULT_IN_APP_UPDATE_FAILED -> {
                    updateResult?.error("IN_APP_UPDATE_FAILED", resultCode.toString(), null)
                    updateResult = null
                }
            }
        }
        return true
    }

    override fun onAttachedToActivity(activityPluginBinding: ActivityPluginBinding) {
        activityBinding = activityPluginBinding
        activityPluginBinding.addActivityResultListener(this)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
    }

    override fun onReattachedToActivityForConfigChanges(activityPluginBinding: ActivityPluginBinding) {
        onAttachedToActivity(activityPluginBinding)
    }

    override fun onDetachedFromActivity() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivityStarted(activity: Activity) {}

    override fun onActivityDestroyed(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivityResumed(activity: Activity) {
        if (appUpdateType != AppUpdateType.IMMEDIATE) return
        val manager = appUpdateManager ?: return
        manager.appUpdateInfo.addOnSuccessListener { info ->
            if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                try {
                    manager.startUpdateFlowForResult(
                        info,
                        activity,
                        AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                        REQUEST_CODE_START_UPDATE
                    )
                } catch (e: SendIntentException) {
                    Log.e("in_app_update", "Could not start update flow", e)
                }
            }
        }
    }

    /** The manager, created once (with the listener) for the whole engine. */
    private fun manager(activity: Activity): AppUpdateManager {
        appUpdateManager?.let { return it }
        val created = AppUpdateManagerFactory.create(activity.applicationContext)
        created.registerListener(installStateUpdatedListener)
        appUpdateManager = created
        return created
    }

    /**
     * Runs [block] with what a flow needs, or answers the error (instead of
     * throwing after answering, which crashed with "Reply already submitted").
     */
    private fun checkAppState(
        result: Result,
        block: (manager: AppUpdateManager, info: AppUpdateInfo, activity: Activity) -> Unit
    ) {
        val manager = appUpdateManager
        val info = appUpdateInfo
        if (manager == null || info == null) {
            result.error("REQUIRE_CHECK_FOR_UPDATE", "Call checkForUpdate first!", null)
            return
        }
        val activity = activityBinding?.activity
        if (activity == null) {
            result.error("REQUIRE_FOREGROUND_ACTIVITY", "in_app_update requires a foreground activity", null)
            return
        }
        block(manager, info, activity)
    }

    /**
     * Starts Play's flow. An AppUpdateInfo starts a flow only once, and a flow
     * that does not start used to leave the Dart future waiting forever.
     */
    private fun startFlow(
        manager: AppUpdateManager,
        info: AppUpdateInfo,
        activity: Activity,
        type: Int,
        result: Result
    ) {
        // A call still waiting (another flow) is answered, never left hanging.
        updateResult?.error("IN_APP_UPDATE_FAILED", "Replaced by a new update flow.", null)
        appUpdateType = type
        updateResult = result
        try {
            val started = manager.startUpdateFlowForResult(
                info,
                activity,
                AppUpdateOptions.defaultOptions(type),
                REQUEST_CODE_START_UPDATE
            )
            if (!started) {
                updateResult = null
                result.error(
                    "IN_APP_UPDATE_FAILED",
                    "The update flow did not start: no update allowed for this AppUpdateInfo (call checkForUpdate again).",
                    null
                )
            }
        } catch (e: SendIntentException) {
            updateResult = null
            result.error("IN_APP_UPDATE_FAILED", e.message, null)
        }
    }

    private fun performImmediateUpdate(result: Result) = checkAppState(result) { manager, info, activity ->
        startFlow(manager, info, activity, AppUpdateType.IMMEDIATE, result)
    }

    private fun startFlexibleUpdate(result: Result) = checkAppState(result) { manager, info, activity ->
        startFlow(manager, info, activity, AppUpdateType.FLEXIBLE, result)
    }

    private fun completeFlexibleUpdate(result: Result) {
        val manager = appUpdateManager
        if (manager == null) {
            result.error("REQUIRE_CHECK_FOR_UPDATE", "Call checkForUpdate first!", null)
            return
        }
        // On success Play restarts the app, usually before this answers.
        manager.completeUpdate()
            .addOnSuccessListener { result.success(null) }
            .addOnFailureListener { result.error("COMPLETE_UPDATE_FAILED", it.message, null) }
    }

    private fun checkForUpdate(result: Result) {
        val activity = activityBinding?.activity
        if (activity == null) {
            result.error("REQUIRE_FOREGROUND_ACTIVITY", "in_app_update requires a foreground activity", null)
            return
        }
        // Once: registered on every check, it restarted the immediate flow
        // once per check made.
        if (lifecycleApplication == null) {
            lifecycleApplication = activity.application
            lifecycleApplication?.registerActivityLifecycleCallbacks(this)
        }

        manager(activity).appUpdateInfo
            .addOnSuccessListener { info ->
                appUpdateInfo = info
                result.success(
                    mapOf(
                        "updateAvailability" to info.updateAvailability(),
                        "immediateAllowed" to info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE),
                        "immediateAllowedPreconditions" to info.getFailedUpdatePreconditions(AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE)).map { it.toInt() }.toList(),
                        "flexibleAllowed" to info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
                        "flexibleAllowedPreconditions" to info.getFailedUpdatePreconditions(AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE)).map { it.toInt() }.toList(),
                        "availableVersionCode" to info.availableVersionCode(), //Nullable according to docs
                        "installStatus" to info.installStatus(),
                        "packageName" to info.packageName(),
                        "clientVersionStalenessDays" to info.clientVersionStalenessDays(), //Nullable according to docs
                        "updatePriority" to info.updatePriority(),
                        "bytesDownloaded" to info.bytesDownloaded(),
                        "totalBytesToDownload" to info.totalBytesToDownload()
                    )
                )
            }
            .addOnFailureListener {
                result.error("TASK_FAILURE", it.message, null)
            }
    }
}
