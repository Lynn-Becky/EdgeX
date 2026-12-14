package io.github.soclear.edgex.hook

import android.app.AndroidAppHelper
import android.content.Context
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import io.github.soclear.edgex.hook.util.HookConfig
import io.github.soclear.edgex.hook.util.afterAttach
import io.github.soclear.edgex.hook.util.getHookConfig
import kotlinx.serialization.Serializable
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Modifier

object Bing {
    /**
     * 阻止 Bing 在中国区把 www.bing.com 改写为 cn.bing.com。
     * 对应 Edge 内 ih70.a(GURL): country=CN 且 host=www.bing.com 时替换为 cn。
     */
    fun blockCnBingRedirect() {
        // Some hosts initialize modules after Application.attach has already returned.
        val app = runCatching { AndroidAppHelper.currentApplication() }.getOrNull()
        if (app?.baseContext != null && runCatching { Bing158.supports(app) }.getOrDefault(false)) {
            Bing158.start(app)
            return
        }
        afterAttach {
            if (runCatching { Bing158.supports(this) }.getOrDefault(false)) {
                Bing158.start(this)
            } else {
                installLegacy()
            }
        }
    }

    private fun Context.installLegacy() {
        try {
            val hookConfig = getHookConfig(
                file = File(filesDir, "EdgeXBingHostHookConfig.json")
            ) { getBingHostHookConfigFromDexKit() } ?: run {
                XposedBridge.log("EdgeX: bing host rewrite method not found")
                return
            }

            val rewriteMethod = DexMethod(hookConfig.methodRewriteBingHost)
                .getMethodInstance(classLoader)

            XposedBridge.hookMethod(rewriteMethod, object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    // 原样返回输入 GURL，跳过 www.bing.com -> cn.bing.com
                    return param.args[0]
                }
            })
            XposedBridge.log("EdgeX: block cn.bing.com redirect enabled")
        } catch (t: Throwable) {
            XposedBridge.log(t)
        }
    }

    @Serializable
    private data class EdgeBingHostHookConfig(
        override val versionCode: Long,
        // ih70.a(GURL): CN 时把 www.bing.com 改成 cn.bing.com
        val methodRewriteBingHost: String,
    ) : HookConfig

    private fun Context.getBingHostHookConfigFromDexKit(): EdgeBingHostHookConfig? {
        System.loadLibrary("dexkit")
        DexKitBridge.create(classLoader, true).use { bridge ->
            val excludePackageList = listOf(
                "android",
                "androidx",
                "coil",
                "coil3",
                "com",
                "dagger",
                "eightbitlab",
                "io",
                "kotlin",
                "kotlinx",
                "okhttp3",
                "okio",
                "org",
                "retrofit2",
                "ru",
            )

            // public static GURL a(GURL): usingStrings("CN", "www.bing.com", "cn")
            val methodRewriteBingHost = bridge.findMethod {
                excludePackages(excludePackageList)
                matcher {
                    modifiers = Modifier.PUBLIC or Modifier.STATIC
                    paramCount = 1
                    paramTypes("org.chromium.url.GURL")
                    returnType = "org.chromium.url.GURL"
                    usingStrings("CN", "www.bing.com", "cn")
                }
            }.singleOrNull() ?: return null

            return EdgeBingHostHookConfig(
                versionCode = packageManager.getPackageInfo(packageName, 0).longVersionCode,
                methodRewriteBingHost = methodRewriteBingHost.toDexMethod().serialize(),
            )
        }
    }
}
