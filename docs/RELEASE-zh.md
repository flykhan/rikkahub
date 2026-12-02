# 发布规范（RikkaHub+）

## 一句话

**只有主线打 `v<上游版本>-fly.<序号>` 的标签才会发 Release，而且必须在功能合并完之后打。**

## 为什么有这套规矩

之前每个功能分支各自打标签（`browser.1`、`browser.2`），Obtainium 会把它们和主线的 `fly.N` 混在一起排序，出现「已安装 fly.20、最新是 browser.2」这种乱七八糟的情况。

## 规则

1. **发版入口唯一**：`release.yml` 里加了过滤，只有标签名包含 `-fly.` 才会触发构建和发布。
2. **先合并再打标签**：
   ```bash
   git checkout feat/env-vars        # 主线
   git merge feat/browser --no-edit  # 合并要发布的功能
   git tag v3.3.4-fly.24
   git push origin feat/env-vars v3.3.4-fly.24
   ```
3. **一个序号只发一次**：失败重试不要再打新号，直接重跑那个 tag 的 workflow（或用 `--force` 重推修复后的提交）。
4. **功能分支只跑 CI**：`ci-compile.yml` 负责编译和单测，功能分支靠它，不发版。
5. **失败的标签要删干净**：`gh release delete <tag> --yes --cleanup-tag` 或 `gh api -X DELETE repos/flykhan/rikkahub/git/refs/tags/<tag>`。

## 版本号含义

`v3.3.4-fly.24`

| 部分 | 含义 | 来源 |
|---|---|---|
| `3.3.4` | 上游 RikkaHub 版本 | `app/build.gradle.kts` 的 `versionName`，跟上游同步时更新 |
| `fly.24` | 自用分支第 24 次发布 | 手动递增 |

APK 资产名：`RikkaHubPlus-3.3.4-fly.24-arm64-v8a.apk`（另有 universal、x86_64）。

## Obtainium 配置

- 仓库 `https://github.com/flykhan/rikkahub`
- 让它只匹配 `RikkaHubPlus-` 开头的资产
- 不需要开「包含预发布」，正式版本都是 stable release

## 清理记录（2026-12-03）

删除了 `browser.1`、`browser.2`、以及 fly.1–21 之间的所有中间标签和 Release，只保留 `fly.22`、`fly.23`。以后按上面的规则来。