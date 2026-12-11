package io.github.soclear.edgex.hook

import android.content.Context
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import io.github.soclear.edgex.hook.util.HookConfig
import io.github.soclear.edgex.hook.util.afterAttach
import io.github.soclear.edgex.hook.util.getHookConfig
import kotlinx.serialization.Serializable
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Member
import java.lang.reflect.Modifier

object Bing {
    /**
     * 阻止 Bing 在中国区把 www.bing.com 改写为 cn.bing.com。
     * 只针对 Edge 本地导航时的域名改写；不处理服务端跳转。
     */
    fun blockCnBingRedirect() = afterAttach {
        try {
            val hookConfig = getHookConfig(
                file = File(filesDir, "EdgeXBingHostHookConfigV2.json")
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

    @Serializable
    private data class EdgeBingHostHookConfig(
        override val versionCode: Long,
        val methodRewriteBingHost: String,
        val navigationCallers: List<String>,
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
        return EdgeBingHostHookConfig(
            versionCode = packageManager.getPackageInfo(packageName, 0).longVersionCode,
            methodRewriteBingHost = rewrite.toDexMethod().serialize(),
            navigationCallers = callers.map { it.toDexMethod().serialize() }.distinct(),
        )
    }
}
