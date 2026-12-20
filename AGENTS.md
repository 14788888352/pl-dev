# Hchat 仓库协作约定

## 默认完成更新并构建发布

- 本仓库更新完成并通过相关回归后，默认提交、推送、正式签名构建并发布新版，无需再次询问是否出包。
- 用户当次明确要求仅源码、暂不构建或暂不发布时，以该次要求为准；普通发布提交不添加 `[skip ci]`。
- 正式构建使用 GitHub Actions 的 `.github/workflows/android-single.yml`，保留 R8、资源压缩和 `arm64-v8a` / `armeabi-v7a`。本地 Gradle 仍须用户明确要求本地编译或本地构建。
- 每个新版同时发布正式签名 APK 和同一提交的 `Hchat-release-mapping-<完整SHA>.txt.gz`；原始映射、签名密钥、APK 和构建缓存不提交源码。
- 所有功能集中到 `main`，每次只推送 `main`，由正式流水线自动递增版本并发布一个 `Hchat-release-signed.apk`。不同微信版本在包内按能力选择，历史分支只供查阅，不同步、不触发第二次发布。
- 跟踪对应提交的构建结果，核验 APK 版本、签名、SHA-256、映射压缩完整性及 Release/tag/提交一致；失败查看日志并修复继续，不能以仅推送源码结束发布任务。
- Telegram 等外部消息仅在用户明确要求时发送；手动发布的 `notify_telegram` 默认 false。
- 提交、发布说明使用中文，只提交本次相关修改，保留用户已有改动。

项目细则见 `skills/hchat-project/SKILL.md`，构建说明见 `docs/FEATURE_FRAMEWORK.md`。
