package com.gesturemap.spatial.platform

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.core.app.ActivityCompat
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

/**
 * 入口 Activity。
 *
 * 手部追踪需要 `com.picovr.permission.HAND_TRACKING`（dangerous，Spatial SDK 6.2 起）。
 * 未授权时 HandTrackingProvider 返回 WITHOUT_PERMISSION 且不产生任何手部帧。
 * 这里进入应用时异步申请一次，不阻塞启动；拒绝后手部不可用由 HUD 状态体现，下次冷启动会再申请。
 */
class LaunchActivity : SpatialLaunchActivity() {

    private companion object {
        const val TAG = "GestureMapLaunch"
        const val REQ_HAND_TRACKING = 0x4841
        val STARTUP_PERMISSIONS = arrayOf("com.picovr.permission.HAND_TRACKING")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestStartupPermissions()
    }

    private fun requestStartupPermissions() {
        val missing = STARTUP_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            Log.i(TAG, "启动权限均已授权")
            return
        }
        Log.i(TAG, "申请启动权限 $missing")
        ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_HAND_TRACKING)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_HAND_TRACKING) {
            permissions.forEachIndexed { index, permission ->
                val granted = grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED
                Log.i(TAG, "权限结果 $permission granted=$granted")
            }
        }
    }
}
