package io.github.soclear.edgex.hook

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import io.github.soclear.edgex.hook.util.HookConfig
import io.github.soclear.edgex.hook.util.afterAttach
import io.github.soclear.edgex.hook.util.getHookConfig
import kotlinx.serialization.Serializable
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Member
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

object Bing {
    /**
     * 阻止 Bing 在中国区把 www.bing.com 改写为 cn.bing.com。
     * 同时规范地址栏搜索模板直接生成的 cn.bing.com 搜索，不处理服务端跳转。
     */
    fun blockCnBingRedirect() = afterAttach {
        val logged = AtomicBoolean(false)
        try {
            val hookConfig = getHookConfig(
                file = File(filesDir, "EdgeXBingHostHookConfigV4.json")
            ) { getBingHostHookConfigFromDexKit() } ?: run {
                XposedBridge.log("EdgeX: bing host rewrite method not found")
                return@afterAttach
            }

            val rewriteMethod = DexMethod(hookConfig.methodRewriteBingHost)
                .getMethodInstance(classLoader)

            XposedBridge.hookMethod(rewriteMethod, object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    // 原样返回输入 GURL，跳过 www.bing.com -> cn.bing.com
                    return param.args[0]
                }
            })
            hookConfig.addressBar?.let { addressBar ->
                runCatching { installAddressBarSearchHook(classLoader, addressBar, logged) }
                    .onFailure { XposedBridge.log(it) }
            }
            // Some search inputs are converted to a URL inside TabImpl, after
            // LoadUrlParams was constructed. Normalize the generated URL there too.
            hookConfig.searchTemplateMethod?.let { descriptor ->
                runCatching { installSearchTemplateHook(classLoader, descriptor, logged) }
                    .onFailure { XposedBridge.log(it) }
            }
            // A compiled TabImpl navigation can inline the helper and miss its hook.
            // Legacy Xposed API 82 does not expose LSPosed's optional deoptimization API.
            val deopt = runCatching {
                XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
            }.getOrNull()
            val deoptimized = hookConfig.navigationCallers.count { descriptor ->
                deopt != null && runCatching {
                    deopt.invoke(null, DexMethod(descriptor).getMethodInstance(classLoader))
                }.isSuccess
            }
            XposedBridge.log("EdgeX: Bing rewrite hook installed; navigation callers deoptimized: " +
                    "$deoptimized/${hookConfig.navigationCallers.size}")
        } catch (t: Throwable) {
            XposedBridge.log(t)
        }
    }

    private fun installAddressBarSearchHook(
        loader: ClassLoader,
        config: AddressBarConfig,
        logged: AtomicBoolean,
    ) {
        val method = DexMethod(config.method).getMethodInstance(loader)
        val transition = DexField(config.transition).getFieldInstance(loader).apply { isAccessible = true }
        val headers = DexField(config.headers).getFieldInstance(loader).apply { isAccessible = true }
        val body = DexField(config.body).getFieldInstance(loader).apply { isAccessible = true }
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val input = param.args[0] ?: return
                val url = param.args[1] as? String ?: return
                if (!url.startsWith("https://cn.bing.com/", ignoreCase = true)) return
                val replacement = internationalBingSearchUrl(url, transition.getInt(input)) ?: return
                // Don't forward origin-specific headers or POST bodies. Edge creates
                // its own geolocation headers later using the normalized destination.
                val extra = headers.get(input) as? Map<*, *> ?: return
                if (extra.isNotEmpty() || (body.get(input) as? ByteArray)?.isNotEmpty() == true) return
                param.args[1] = replacement
                logSearchRewriteOnce(logged, "address-bar navigation")
            }
        })
        XposedBridge.log("EdgeX: Bing address-bar search hook installed")
    }

    private fun installSearchTemplateHook(
        loader: ClassLoader,
        descriptor: String,
        logged: AtomicBoolean,
    ) {
        val method = DexMethod(descriptor).getMethodInstance(loader)
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                val url = param.result as? String ?: return
                param.result = normalizeCnBingSearch(url) ?: return
                logSearchRewriteOnce(logged, "search template")
            }
        })
        XposedBridge.log("EdgeX: Bing search template hook installed")
    }

    private fun logSearchRewriteOnce(logged: AtomicBoolean, source: String) {
        if (logged.compareAndSet(false, true)) {
            XposedBridge.log("EdgeX: Bing search host normalized ($source)")
        }
    }

    @Serializable
    private data class AddressBarConfig(
        val method: String,
        val transition: String,
        val headers: String,
        val body: String,
    )

    @Serializable
    private data class EdgeBingHostHookConfig(
        override val versionCode: Long,
        val methodRewriteBingHost: String,
        val navigationCallers: List<String>,
        val searchTemplateMethod: String?,
        val addressBar: AddressBarConfig?,
    ) : HookConfig

    private fun Context.getBingHostHookConfigFromDexKit(): EdgeBingHostHookConfig? {
        System.loadLibrary("dexkit")
        // The Chrome context loader is authoritative for split installs. Only
        // retry the physical APK for monolithic installs: scanning splits separately
        // would lose cross-DEX callers and uniqueness across the complete install.
        val loaded = runCatching {
            DexKitBridge.create(classLoader, true).use { findBingHostHook(it) }
        }.onFailure { XposedBridge.log(it) }.getOrNull()
        if (loaded != null || !applicationInfo.splitSourceDirs.isNullOrEmpty()) return loaded
        return DexKitBridge.create(applicationInfo.sourceDir).use { findBingHostHook(it) }
    }

    private fun Context.findBingHostHook(bridge: DexKitBridge): EdgeBingHostHookConfig? {
        val rewrite = bridge.findMethod {
            matcher {
                modifiers = Modifier.PUBLIC or Modifier.STATIC
                paramTypes("org.chromium.url.GURL")
                returnType = "org.chromium.url.GURL"
                usingStrings(listOf("CN", "www.bing.com", "cn"), StringMatchType.Equals, false)
            }
        }.singleOrNull() ?: return null
        val callers = rewrite.callers.filter {
            it.declaredClassName == "org.chromium.chrome.browser.tab.TabImpl" &&
                    it.paramTypeNames == listOf("org.chromium.content_public.browser.LoadUrlParams")
        }
        val template = runCatching {
            callers.flatMap { it.invokes }.filter {
                it.declaredClassName == "org.chromium.components.search_engines.TemplateUrlService" &&
                    it.paramTypeNames == listOf("java.lang.String") &&
                    it.returnTypeName == "java.lang.String" &&
                    !Modifier.isStatic(it.modifiers)
            }.map { it.toDexMethod().serialize() }.distinct().singleOrNull()
        }.onFailure { XposedBridge.log(it) }.getOrNull()
        return EdgeBingHostHookConfig(
            versionCode = packageManager.getPackageInfo(packageName, 0).longVersionCode,
            methodRewriteBingHost = rewrite.toDexMethod().serialize(),
            navigationCallers = callers.map { it.toDexMethod().serialize() }.distinct(),
            searchTemplateMethod = template,
            addressBar = runCatching { findAddressBarConfig(bridge) }
                .onFailure { XposedBridge.log(it) }.getOrNull(),
        )
    }

    private fun findAddressBarConfig(bridge: DexKitBridge): AddressBarConfig? {
        val method = bridge.findMethod {
            matcher {
                returnType = "org.chromium.content_public.browser.LoadUrlParams"
                usingStrings(listOf("Android.Omnibox.SetGeolocationHeadersTime"), StringMatchType.Equals, false)
            }
        }.filter {
            it.paramTypeNames.size == 2 && it.paramTypeNames[1] == "java.lang.String"
        }.singleOrNull() ?: return null
        val inputClass = method.paramTypeNames[0]
        val inputFields = method.usingFields.filter {
            it.usingType.isRead() && it.field.declaredClassName == inputClass
        }.map { it.field }.distinctBy { it.name }
        fun field(type: String) = inputFields.singleOrNull { it.typeName == type }
            ?.toDexField()?.serialize()
        return AddressBarConfig(
            method = method.toDexMethod().serialize(),
            transition = field("int") ?: return null,
            headers = field("java.util.Map") ?: return null,
            body = field("byte[]") ?: field("[B") ?: return null,
        )
    }
}
