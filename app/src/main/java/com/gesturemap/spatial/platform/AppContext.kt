package com.gesturemap.spatial.platform

import android.content.Context

/** 应用级 Context 持有器（供读取 assets 二进制网格用）。 */
object AppContext {
    lateinit var app: Context
}
