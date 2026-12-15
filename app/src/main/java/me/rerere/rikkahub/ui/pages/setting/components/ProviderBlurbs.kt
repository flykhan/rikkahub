package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import kotlin.uuid.Uuid

/**
 * 提供商的三方介绍文案（带推广链接），按提供商 id 索引。
 *
 * 这些内容以前作为 `@Composable` 的 `description` / `shortDescription` 属性挂在
 * [me.rerere.ai.provider.ProviderSetting] 上，等于让数据模型依赖 Compose。跨平台之后这行不通：
 * 纯 JVM 模块编出来的 `@Composable () -> Unit` 是 `Function0`，而带 Compose 插件的安卓侧
 * 期待 `Function2<Composer, Int, Unit>`，两边 ABI 对不上；就算都上插件，data class 的 equals
 * 也会因为每次实例化都生成不同的 lambda 对象而失效。
 *
 * 文案本来就不落盘（见 `SettingsNormalization`），所以按 id 放在这里最合适：数据层干净，UI 层
 * 仍是同样的渲染结果，新增提供商时也不需要再碰序列化模型。
 */
internal class ProviderBlurb(
    val description: @Composable () -> Unit = {},
    val shortDescription: @Composable () -> Unit = {},
)

/** 提供商详情页顶部的完整介绍（含推广链接） */
@Composable
internal fun ProviderFullDescription(id: Uuid) {
    providerBlurbs[id]?.description?.invoke()
}

/** 提供商列表 / 推荐 Sheet 里的一行简介 */
@Composable
internal fun ProviderShortDescription(id: Uuid) {
    providerBlurbs[id]?.shortDescription?.invoke()
}

private val providerBlurbs: Map<Uuid, ProviderBlurb> = mapOf(
    // AiHubMix
    Uuid.parse("1b1395ed-b702-4aeb-8bc1-b681c4456953") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append("提供 OpenAI、Claude、Google Gemini 等主流模型的高并发和稳定服务")
                    appendLine()
                    append("官网：")
                    withLink(LinkAnnotation.Url("https://aihubmix.com?aff=pG7r")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("https://aihubmix.com")
                        }
                    }
                    appendLine()
                    append("充值: ")
                    withLink(LinkAnnotation.Url("https://console.aihubmix.com/topup")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("https://console.aihubmix.com/topup")
                        }
                    }
                }
            )
        },
        shortDescription = {
            Text(
                text = "支持gpt, claude, gemini等200+模型"
            )
        },
    ),
    // APIMart
    Uuid.parse("2a05506f-3a59-450a-a493-33a82bc85a81") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append(
                        "APIMart 是专注 AI 图片/视频生成的低价 API 平台，GPT-Image-2 低至 $0.006/张，1 美元可出图 160+ 张。图片、视频一套异步 API 通吃，提交任务拿 ID、回调取结果，跑批万张不超时、换模型不改代码。按量付费、无月费。"
                    )
                    appendLine()
                    withLink(LinkAnnotation.Url("https://go.apimart.ai/gh-rikkahub")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("通过此注册链接注册即可开用")
                        }
                    }
                }
            )
        },
        shortDescription = {
            Text("AI 图片/视频生成，GPT-Image-2 低至 $0.006/张")
        },
    ),
    // 硅基流动
    Uuid.parse("56a94d29-c88b-41c5-8e09-38a7612d6cf8") to ProviderBlurb(
        description = {
            MarkdownBlock(
                content = """
                    ${stringResource(R.string.silicon_flow_description)}
                    ${stringResource(R.string.silicon_flow_website)}
                """.trimIndent()
            )
        },
    ),
    // 302.AI
    Uuid.parse("da93779f-3956-48cc-82ef-67bb482eaaf7") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append("企业级AI服务, 官网：")
                    withLink(LinkAnnotation.Url("https://302.ai/")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("https://302.ai/")
                        }
                    }
                }
            )
        }
    ),
    // 随想AI网关
    Uuid.parse("aecf04fd-cb5c-4582-aed2-e8bf393923fd") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append(
                        "可靠高效的 API 中继服务，提供 Claude、Codex、Gemini 等中继服务。注重隐私·无数据倒卖·无模型掺水，充值额度 1:1，按量付费。多线路冗余、跨区域容灾、自动故障切换，长链路 SSE 不中断。\n"
                    )
                    append("官网：")
                    withLink(LinkAnnotation.Url("https://sui-xiang.com")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("https://sui-xiang.com")
                        }
                    }
                }
            )
        },
        shortDescription = {
            Text(
                text = "Claude、Codex、Gemini 等中继服务，1:1 充值"
            )
        },
    ),
    // MaruCode（简介沿用推荐列表里的版本，它本来只出现在推荐 Sheet）
    Uuid.parse("afbc54ad-807e-4455-9594-7d7a546356ad") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append(
                        "MaruCode 是一家偶尔做做慈善的小破站 API，自营号池，主要提供 Codex、Claude Code、GPT Image 等主流模型，支持 Websocket 协议，明码标价(Codex 0.25x, CC 1.5x)，透明汇率(1:1)。"
                    )
                    appendLine()
                    withLink(LinkAnnotation.Url("https://api.muteki.site/register?aff=Rikkahub&promo=Rikkahub")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("新用户注册送 2 刀")
                        }
                    }
                    appendLine()
                    withLink(LinkAnnotation.Url("https://images-2.muteki.site")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("生图工作台🖼️")
                        }
                    }
                }
            )
        },
        shortDescription = {
            ShortDescription("自营号池，Codex 0.25x、CC 1.5x，汇率 1:1")
        },
    ),
    // STA1N API
    Uuid.parse("3de58b04-7ac6-4f25-8880-2e2638aeb1d6") to ProviderBlurb(
        description = {
            Text(
                text = buildAnnotatedString {
                    append("主要为 RP 玩家服务的站点")
                    appendLine()
                    append("官网：")
                    withLink(LinkAnnotation.Url("https://sta1n.ai")) {
                        withStyle(SpanStyle(MaterialTheme.colorScheme.primary)) {
                            append("https://sta1n.ai")
                        }
                    }
                }
            )
        },
        shortDescription = {
            Text("主要为 RP 玩家服务的站点")
        },
    ),
    // 钠API（只出现在推荐列表）
    Uuid.parse("228e2443-f3bb-4222-970c-2c800aff514d") to ProviderBlurb(
        description = {
            FullDescription(
                text = "钠API（naapi.cc）是 OpenAI 兼容的 LLM 网关，以优惠价格提供 OpenAI、Anthropic、Google 等 300+ 模型访问",
                DescriptionLink(
                    prefix = "官网：",
                    text = "https://naapi.cc",
                    url = "https://naapi.cc/register?aff=rikkahub"
                ),
                DescriptionLink(
                    prefix = "充值：",
                    text = "https://naapi.cc/console/topup",
                    url = "https://naapi.cc/console/topup"
                ),
            )
        },
        shortDescription = {
            ShortDescription("OpenAI 兼容网关，优惠价提供 300+ 模型")
        },
    ),
)

private data class DescriptionLink(
    val prefix: String = "",
    val text: String,
    val url: String,
)

@Composable
private fun FullDescription(text: String, vararg links: DescriptionLink) {
    val linkColor = MaterialTheme.colorScheme.primary
    Text(
        text = buildAnnotatedString {
            append(text)
            links.forEach { link ->
                appendLine()
                append(link.prefix)
                withLink(LinkAnnotation.Url(link.url)) {
                    withStyle(SpanStyle(linkColor)) {
                        append(link.text)
                    }
                }
            }
        }
    )
}

@Composable
private fun ShortDescription(text: String) {
    Text(
        text = text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}