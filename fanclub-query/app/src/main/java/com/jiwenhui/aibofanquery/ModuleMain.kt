package com.jiwenhui.aibofanquery

import android.app.Application
import android.content.Context
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 爱播只读粉丝团桥接模块。
 * 仅在用户启用 LSPosed 作用域的抖音主进程中运行。
 * 原始登录凭证只保留在本进程内存中，不写日志、不通过 IPC 返回。
 */
class ModuleMain : XposedModule() {
    private val attached = AtomicBoolean(false)
    private val tokenHooked = AtomicBoolean(false)
    @Volatile private var processName: String = ""

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != "com.ss.android.ugc.aweme" || processName != param.packageName) return
        val loader = param.classLoader
        hookApplicationAttach(loader)
        hookOkHttpRequestBuild(loader)
    }

    private fun hookApplicationAttach(loader: ClassLoader) {
        val attach = runCatching {
            Application::class.java.getDeclaredMethod("attach", Context::class.java)
        }.getOrNull() ?: return

        hook(attach).intercept { chain ->
            val result = chain.proceed()
            if (attached.compareAndSet(false, true)) {
                val raw = chain.getArg(0) as? Context
                raw?.let { context ->
                    runCatching {
                        HostFanQueryBridge.start(context.applicationContext ?: context, loader)
                    }.onFailure {
                        attached.set(false)
                    }
                }
            }
            result
        }
    }

    /**
     * 只观察抖音访问粉丝团域名时的请求头。
     * token 不会离开抖音进程；仅在用户从查询 APK 显式配对后才开始缓存。
     */
    private fun hookOkHttpRequestBuild(loader: ClassLoader) {
        if (!tokenHooked.compareAndSet(false, true)) return
        val builder = runCatching {
            Class.forName("okhttp3.Request\$Builder", false, loader)
        }.getOrNull() ?: run {
            tokenHooked.set(false)
            return
        }
        val build: Method = runCatching { builder.getDeclaredMethod("build") }.getOrNull()
            ?: run {
                tokenHooked.set(false)
                return
            }

        hook(build).intercept { chain ->
            val request = chain.proceed()
            if (HostFanQueryBridge.captureEnabled()) {
                runCatching { HostFanQueryBridge.observeRequest(request) }
            }
            request
        }

        // Some releases set the session header directly through Request.Builder.header/addHeader.
        for (method in builder.declaredMethods.filter {
            (it.name == "header" || it.name == "addHeader") &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == String::class.java
        }) {
            hook(method).intercept { chain ->
                val headerName = chain.getArg(0) as? String
                val headerValue = chain.getArg(1) as? String
                val result = chain.proceed()
                if (headerName.equals("X-Tt-Token", ignoreCase = true) && HostFanQueryBridge.captureEnabled()) {
                    HostFanQueryBridge.captureToken(headerValue)
                }
                result
            }
        }
    }
}
