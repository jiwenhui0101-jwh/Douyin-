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
    private val byteDanceRetrofitHooked = AtomicBoolean(false)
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
        hookByteDanceRetrofit(loader)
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
        if (!tokenHooked.compareAndSet(false, true)) {
            HostFanQueryBridge.recordDiagnostic("request_hook", "install_skipped reason=already_attempted")
            return
        }
        val requestClassName = "okhttp3.Request\$Builder"
        HostFanQueryBridge.recordDiagnostic(
            "request_hook",
            "install_start class=$requestClassName loader=${loader.javaClass.name}"
        )
        val builder = runCatching {
            Class.forName(requestClassName, false, loader)
        }.getOrElse {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("builder_not_found:${it.javaClass.simpleName}")
            HostFanQueryBridge.recordFailure("load_okhttp_request_builder", it)
            return
        }
        val build: Method = runCatching {
            builder.getDeclaredMethod("build")
        }.getOrElse {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("build_method_not_found")
            HostFanQueryBridge.recordFailure("find_okhttp_build", it)
            return
        }
        runCatching {
            hook(build).intercept { chain ->
                val request = chain.proceed()
                runCatching { HostFanQueryBridge.observeRequest(request) }
                    .onFailure { HostFanQueryBridge.recordFailure("observe_okhttp_request", it) }
                request
            }
            HostFanQueryBridge.recordTokenHookStatus(
                "installed class=${builder.name} method=build loader=${loader.javaClass.simpleName}"
            )
        }.onFailure {
            tokenHooked.set(false)
            HostFanQueryBridge.recordTokenHookStatus("install_failed:${it.javaClass.simpleName}")
            HostFanQueryBridge.recordFailure("install_okhttp_request_hook", it)
        }
    }

    /**
     * Observe requests at ByteDance Retrofit's final call-server interceptor.
     * This covers the app's custom Retrofit/TTNet path when plain OkHttp Builder hooks see nothing.
     */
    private fun hookByteDanceRetrofit(loader: ClassLoader) {
        if (!byteDanceRetrofitHooked.compareAndSet(false, true)) return
        val className = "com.bytedance.retrofit2.CallServerInterceptor"
        val interceptorClass = runCatching {
            Class.forName(className, false, loader)
        }.getOrElse {
            HostFanQueryBridge.recordByteDanceRetrofitHookStatus("class_not_found:${it.javaClass.simpleName}")
            HostFanQueryBridge.recordFailure("load_bytedance_retrofit_interceptor", it)
            return
        }
        val methods = interceptorClass.declaredMethods.filter {
            it.name == "intercept" && it.parameterCount == 1
        }
        if (methods.isEmpty()) {
            HostFanQueryBridge.recordByteDanceRetrofitHookStatus("intercept_method_not_found")
            return
        }
        var installed = 0
        methods.forEach { method ->
            runCatching {
                hook(method).intercept { hookChain ->
                    val callChain = hookChain.getArg(0)
                    val request = runCatching {
                        callChain?.javaClass?.methods
                            ?.firstOrNull { it.name == "request" && it.parameterCount == 0 }
                            ?.invoke(callChain)
                    }.getOrNull()
                    if (request != null) {
                        runCatching { HostFanQueryBridge.observeByteDanceRequest(request) }
                            .onFailure {
                                HostFanQueryBridge.recordFailure("observe_bytedance_retrofit_request", it)
                            }
                    } else {
                        HostFanQueryBridge.recordDiagnostic(
                            "bytedance_retrofit_request",
                            "chain_request_unavailable chain_class=${callChain?.javaClass?.name ?: "null"}"
                        )
                    }
                    hookChain.proceed()
                }
                installed++
            }.onFailure {
                HostFanQueryBridge.recordFailure("install_bytedance_retrofit_intercept_hook", it)
            }
        }
        if (installed > 0) {
            HostFanQueryBridge.recordByteDanceRetrofitHookStatus(
                "installed class=${interceptorClass.name} methods=$installed loader=${loader.javaClass.simpleName}"
            )
        } else {
            byteDanceRetrofitHooked.set(false)
            HostFanQueryBridge.recordByteDanceRetrofitHookStatus("install_failed")
        }
    }

}
