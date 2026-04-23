package com.rk.fixsms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.lang.reflect.Field

class ModuleMain : XposedModule() {
    private var hasToggledOff = false

    companion object {
        const val TAG = "XposedExample"
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(Log.INFO, TAG, "onModuleLoaded: " + param.processName)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onPackageLoaded(param: PackageLoadedParam) {
        // System hooks handled in onSystemServerStarting
    }

    override fun onPackageReady(param: PackageReadyParam) {
        // System hooks handled in onSystemServerStarting
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        // --- 1. HOOK SHUTDOWN/REBOOT ---
        try {
            val shutdownClazz = Class.forName("com.android.server.power.ShutdownThread", false, param.classLoader)

            val runMethod = shutdownClazz.getDeclaredMethod("run")

            hook(runMethod).intercept {
                var ctx: Context? = null
                val instance = it.getThisObject()

                if (instance != null) {
                    try {
                        // We use shutdownClazz directly for the field lookup
                        val contextField: Field = shutdownClazz.getDeclaredField("mContext")
                        contextField.isAccessible = true
                        ctx = contextField.get(instance) as? Context
                    } catch (e: Exception) {
                        log(Log.ERROR, TAG, "mContext reflection failed: ${e.message}")
                    }
                }

                log(Log.INFO, TAG, "ShutdownThread started: Enabling Airplane Mode before broadcast...")

                // 2. Do the work (safe to sleep/block here for a second or two)
                ctx?.let {
                    enableAirplaneMode(ctx)
                }


                // 3. Let the original shutdown sequence continue
                // It will now send ACTION_SHUTDOWN and turn off radios
                it.proceed()
            }

        } catch (e: Throwable) {
            log(Log.ERROR, TAG, "Failed to hook ShutdownThread.run: ${e.message}")
        }

        // --- 2. HOOK SYSTEM READY TO REGISTER SIM RECEIVER ---
        try {
            val amsClass = Class.forName("com.android.server.am.ActivityManagerService", false, param.classLoader)

            // Find systemReady method by name to avoid signature headaches
            val systemReadyMethod = amsClass.declaredMethods.firstOrNull { it.name == "systemReady" }

            if (systemReadyMethod != null) {
                // Use .forward().after to fix the "Unresolved reference" error
                hook(systemReadyMethod).intercept {
                    log(Log.INFO, TAG, "System Server Ready: Initializing SIM Listener")
                    registerSimReceiver(param.classLoader)
                    it.proceed()
                }
            } else {
                log(Log.ERROR, TAG, "Could not find systemReady method in AMS")
            }
        } catch (e: Throwable) {
            log(Log.ERROR, TAG, "Failed to hook systemReady: ${e.message}")
        }
    }

    private fun registerSimReceiver(classLoader: ClassLoader) {
        val filter = IntentFilter("android.intent.action.SIM_STATE_CHANGED")

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val state = intent.getStringExtra("ss") // "ss" = extra_sim_state
                log(Log.INFO, TAG, "SIM State Broadcast Received: $state")

                if (("LOADED" == state || "READY" == state) && !hasToggledOff) {
                    hasToggledOff = true
                    log(Log.INFO, TAG, "SIM is LOADED. Disabling Airplane Mode...")
                    Thread.sleep(5000)
                    disableAirplaneMode(context)
                }
            }
        }

        try {
            // Get the system context via ActivityThread to register the receiver
            val activityThreadClass = Class.forName("android.app.ActivityThread", false, classLoader)
            val currentActivityThread = activityThreadClass.getDeclaredMethod("currentActivityThread").invoke(null)
            val systemContext = activityThreadClass.getDeclaredMethod("getSystemContext").invoke(currentActivityThread) as Context

            systemContext.registerReceiver(receiver, filter)
            log(Log.INFO, TAG, "Successfully registered SIM state receiver")
        } catch (e: Exception) {
            log(Log.ERROR, TAG, "Failed to register receiver: ${e.message}")
        }
    }

    private fun enableAirplaneMode(context: Context) {
        try {
            Settings.Global.putInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 1)
            val intent = Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED).apply {
                putExtra("state", true)
            }
            context.sendBroadcast(intent)
            // Block briefly to let the radio services start shutting down
            Thread.sleep(10000)
        } catch (e: Exception) {
            log(Log.ERROR, TAG, "Error enabling Airplane Mode: ${e.message}")
        }
    }

    private fun disableAirplaneMode(context: Context) {
        try {
            Settings.Global.putInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
            val intent = Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED).apply {
                putExtra("state", false)
            }
            context.sendBroadcast(intent)
            log(Log.INFO, TAG, "Airplane Mode disabled successfully")
        } catch (e: Exception) {
            log(Log.ERROR, TAG, "Error disabling Airplane Mode: ${e.message}")
        }
    }
}