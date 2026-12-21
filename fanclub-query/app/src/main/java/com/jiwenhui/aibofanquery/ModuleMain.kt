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
        HostFanQueryBridge.recordModuleLoaded(processName)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        HostFanQueryBridge.recordPackageReady(param.packageName)
        if (param.packageName != "com.ss.android.ugc.aweme") {
            HostFanQueryBridge.recordDiagnostic("package_skipped", "reason=not_douyin package=${param.packageName}")
            return
        }
        if (processName != param.packageName) {
            HostFanQueryBridge.recordDiagnostic("package_skipped", "reason=not_main_process process=$processName package=${param.packageName}")
            return
        }
        val loader = param.classLoader
        HostFanQueryBridge.recordDiagnostic("package_scope", "douyin_main_process=true")
        hookApplicationAttach(loader)
        hookOkHttpRequestBuild(loader)
    }

    private fun hookApplicationAttach(loader: ClassLoader) {
        val attach = runCatching {
            Application::class.java.getDeclaredMethod("attach", Context::class.java)
        }.getOrElse {
            HostFanQueryBridge.recordFailure("find_Application_attach", it)
            HostFanQueryBridge.recordAttachHookInstalled(false)
            return
        }

        runCatching {
            hook(attach).intercept { chain ->
                val result = chain.proceed()
                HostFanQueryBridge.recordAttachInvoked()
                if (attached.compareAndSet(false, true)) {
                    val raw = chain.getArg(0) as? Context
                    if (raw == null) {
                        HostFanQueryBridge.recordDiagnostic("application_attach", "context_argument_missing")
                    } else {
                        runCatching {
                            HostFanQueryBridge.start(raw.applicationContext ?: raw, loader)
                        }.onFailure {
                            attached.set(false)
                            HostFanQueryBridge.recordFailure("bridge_start_from_attach", it)
                        }
                    }
                }
                result
            }
        }.onSuccess {
            HostFanQueryBridge.recordAttachHookInstalled(true)
        }.onFailure {
            HostFanQueryBridge.recordAttachHookInstalled(false)
            HostFanQueryBridge.recordFailure("install_Application_attach_hook", it)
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
        }.getOrElse {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("okhttp_builder_not_found:${it.javaClass.simpleName}")
            return
        }
        val build: Method = runCatching { builder.getDeclaredMethod("build") }.getOrElse {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("request_build_method_not_found")
            HostFanQueryBridge.recordFailure("find_okhttp_build", it)
            return
        }

        runCatching {
            hook(build).intercept { chain ->
                val request = chain.proceed()
                if (HostFanQueryBridge.captureEnabled()) {
                    runCatching { HostFanQueryBridge.observeRequest(request) }
                        .onFailure { HostFanQueryBridge.recordFailure("observe_okhttp_request", it) }
                }
                request
            }

            var headerHooks = 0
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
                headerHooks++
            }
            HostFanQueryBridge.recordTokenHookStatus("installed build_hook=true header_hooks=$headerHooks")
        }.onFailure {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("install_failed:${it.javaClass.simpleName}")
            HostFanQueryBridge.recordFailure("install_okhttp_token_hooks", it)
        }
    }
}
