package io.github.soclear.edgex.hook

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import io.github.soclear.edgex.hook.util.getChromeClassLoader
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicInteger

/** Edge Stable 158.0.4370.61 only. Do not carry obfuscated names across builds. */
internal object Bing158 {
    private const val PARAMS = "org.chromium.content_public.browser.LoadUrlParams"
    private const val GURL = "org.chromium.url.GURL"
    private const val TAB = "org.chromium.chrome.browser.tab.TabImpl"
    private const val CONTROLLER = "org.chromium.content.browser.framehost.NavigationControllerImpl"
    private const val RESULT = "org.chromium.content_public.browser.NavigationResult"
    private const val MATCH = "org.chromium.components.omnibox.AutocompleteMatch"
    private const val OUTER = "io.github.soclear.edgex.Bing158.outer"

    private val installed = mutableSetOf<Method>()
    private class Pending(val params: Any, val www: String)
    private val pending = ThreadLocal<Pending>()

    // Process-local status only. No URLs, headers or search terms in diagnostics.
    @Volatile var active = false
        private set
    @Volatile var helper = false
        private set
    @Volatile var navigation = false
        private set
    @Volatile var omnibox = false
        private set
    val corrected = AtomicInteger()
    val passed = AtomicInteger()

    fun supports(context: Context): Boolean = context.packageName == "com.microsoft.emmx" &&
        context.packageManager.getPackageInfo(context.packageName, 0).versionName == "158.0.4370.61"

    @Synchronized
    fun start(context: Context) {
        if (active) return
        active = true
        runCatching { bind(context.getChromeClassLoader()) }
        runCatching { bind(context.classLoader) }
        // On isolated splits the activity may use a different loader from Application.attach.
        // Retry once there, even if a parent loader exposed a copy of the classes.
        runCatching {
            val create = Instrumentation::class.java.getDeclaredMethod(
                "callActivityOnCreate", Activity::class.java, Bundle::class.java
            )
            var once: XC_MethodHook.Unhook? = null
            once = XposedBridge.hookMethod(create, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val activity = param.args[0] as? Activity ?: return
                    runCatching { once?.unhook() }
                    runCatching { bind(activity.classLoader) }
                    runCatching { bind(activity.getChromeClassLoader()) }
                }
            })
        }
    }

    @Synchronized
    private fun bind(loader: ClassLoader) {
        runCatching { installHelper(loader); helper = true }
        runCatching { installNavigation(loader); navigation = true }
        runCatching { installOmnibox(loader); omnibox = true }
    }

    private fun hook(target: Method, callback: XC_MethodHook) {
        if (target in installed) return
        checkNotNull(XposedBridge.hookMethod(target, callback))
        installed.add(target)
    }

    private fun Class<*>.instance(name: String, returns: String, vararg args: Class<*>) =
        getDeclaredMethod(name, *args).also {
            check(Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) &&
                !Modifier.isAbstract(it.modifiers) && it.returnType.name == returns)
        }

    private fun Class<*>.field(name: String, type: String) = getDeclaredField(name).also {
        check(Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && it.type.name == type)
    }

    private fun installHelper(loader: ClassLoader) {
        val gurl = loader.loadClass(GURL)
        val host = gurl.instance("e", "java.lang.String")
        val rewrite = loader.loadClass("bf00").getDeclaredMethod("a", gurl)
        check(Modifier.isStatic(rewrite.modifiers) && Modifier.isPublic(rewrite.modifiers) &&
            rewrite.returnType == gurl)
        hook(rewrite, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val input = param.args[0] ?: return
                val output = param.result ?: return
                if (input === output) return
                runCatching {
                    if (host.invoke(input) == "www.bing.com" && host.invoke(output) == "cn.bing.com") {
                        param.result = input
                        corrected.incrementAndGet()
                    }
                }
            }
        })
    }

    private fun installNavigation(loader: ClassLoader) {
        val params = loader.loadClass(PARAMS)
        val tab = loader.loadClass(TAB)
        val caller = tab.instance("h", "upw", params)
        val handoff = tab.instance("y0", "upw", params, loader.loadClass(GURL))
        val controller = loader.loadClass(CONTROLLER).instance("h", RESULT, params)
        val url = params.field("a", "java.lang.String")
        val type = params.field("c", "byte")
        val body = params.field("j", "org.chromium.content_public.common.ResourceRequestBody")
        val extra = params.field("f", "java.util.HashMap")
        val headers = params.field("h", "java.lang.String")

        // TabImpl.y0 copies the outgoing GURL *over* LoadUrlParams.a. Check after that
        // write, immediately before NavigationControllerImpl.h reads the field for JNI.
        hook(controller, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val current = pending.get() ?: return
                if (current.params !== param.args[0]) return
                pending.remove()
                runCatching {
                    val p = current.params
                    val outgoing = url.get(p) as? String ?: return
                    if (Bing158Policy.original(outgoing) != null) {
                        passed.incrementAndGet()
                        return
                    }
                    if (type.getByte(p).toInt() != 0 || body.get(p) != null ||
                        !(headers.get(p) as String?).isNullOrEmpty() ||
                        !(extra.get(p) as Map<*, *>?).isNullOrEmpty()) return
                    val fixed = Bing158Policy.restore(current.www, outgoing) ?: return
                    url.set(p, fixed)
                    corrected.incrementAndGet()
                    passed.incrementAndGet()
                }
            }
        })
        val fresh = caller !in installed
        hook(caller, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                param.setObjectExtra(OUTER, pending.get())
                pending.remove()
                runCatching {
                    val p = param.args[0] ?: return
                    val original = Bing158Policy.original(url.get(p) as? String) ?: return
                    pending.set(Pending(p, original))
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                pending.remove()
                (param.getObjectExtra(OUTER) as? Pending)?.let { pending.set(it) }
            }
        })
        // Optional LSPosed API: neither absence nor a false return means success.
        // Do not depend on it, and never report it as proof a callback ran.
        if (!fresh) return
        val deopt = runCatching {
            XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
        }.getOrNull() ?: return
        for (method in listOf(caller, handoff)) {
            runCatching { deopt.invoke(null, method) }
        }
    }

    private fun installOmnibox(loader: ClassLoader) {
        val input = loader.loadClass("oan")
        val method = loader.loadClass("fkj").instance("a", PARAMS, input, String::class.java)
        val url = input.field("a", "java.lang.String")
        val transition = input.field("b", "int")
        val body = input.field("g", "[B")
        val extra = input.field("h", "java.util.Map")
        // ts1.onResult stores the original AutocompleteMatch in oan.i -> ss1.a.
        val source = input.field("i", "ss1")
        val match = source.type.field("a", MATCH)
        val search = match.type.field("c", "boolean")
        hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = param.args[0] ?: return
                val target = param.args[1] as? String ?: return
                if (!target.startsWith("https://cn.bing.com/", true)) return
                runCatching {
                    if (url.get(p) != target) return
                    val suggestion = match.get(source.get(p) ?: return) ?: return
                    val fixed = Bing158Policy.generated(
                        target, transition.getInt(p), search.getBoolean(suggestion),
                        extra.get(p) as? Map<*, *>, body.get(p) as? ByteArray
                    ) ?: return
                    // Before fkj.a creates geolocation headers for this destination.
                    param.args[1] = fixed
                    corrected.incrementAndGet()
                }
            }
        })
    }
}
