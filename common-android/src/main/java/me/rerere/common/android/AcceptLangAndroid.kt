package me.rerere.common.android

import android.content.Context
import me.rerere.common.http.AcceptLanguageBuilder
import java.util.Locale

/*
 * Accept-Language 的安卓侧入口。
 *
 * 主体逻辑（q 值、去重、展开通用语言码）在纯 JVM 的 :common 里；
 * 只有"从 Android 配置里读用户语言列表"这一步离不开 Context，所以留在这里。
 */
fun AcceptLanguageBuilder.Companion.fromAndroid(
    context: Context,
    options: AcceptLanguageBuilder.Options = AcceptLanguageBuilder.Options(),
): AcceptLanguageBuilder = withLocales(systemLocales(context), options)

private fun systemLocales(context: Context): List<Locale> {
    val cfg = context.resources.configuration
    return if (android.os.Build.VERSION.SDK_INT >= 24) {
        val list = cfg.locales
        (0 until list.size()).map { idx -> list[idx] }
    } else {
        listOf(cfg.locale)
    }
}
