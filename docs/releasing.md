# 个人 Fork 的构建与更新

本文件仅描述 `z2846852/dual-sub-replay` 的**当前**流程。旧的上游 PR/预览/自动保留版本工作流属于历史记录，已从生效的 GitHub Actions 中删除；`tools/automatic_release.py` 等历史工具不参与个人版发布。

## 唯一日常分支和正式发布

1. 直接提交到 `main`；默认没有功能分支、PR、审查等待或合并审批。
2. [.github/workflows/personal-fast-apk.yml](../.github/workflows/personal-fast-apk.yml) 在每次 `main` push 时自动触发，也可以手动运行。
3. 此工作流构建 `com.z2846852.dualsubreplay` 的固定签名 Release APK，使用 `3.0.<Actions run number>` 版本规则；会核对 APK 包名、版本、签名。
4. 以 `v3.0.<Actions run number>` 创建 GitHub Release，包含 `DualSub-Replay.apk`、SHA256、`update-info.json` 和匹配的直达差分补丁。应用内检查更新使用该仓库最新 Release。
5. 构建失败不等于发布成功。以 [Actions](https://github.com/z2846852/dual-sub-replay/actions/workflows/personal-fast-apk.yml) 的实际最终结论及 [Release](https://github.com/z2846852/dual-sub-replay/releases/latest) 的资源为准。

## 出包后的独立验证

个人版仍先签名、发布可安装 APK；验证不阻塞下载、安装、本地启动或分发。不要把 APK 可下载当成测试通过。
[Android verification](../.github/workflows/android.yml) 在 Personal Fast APK 完成后，检出该次打包的源码 SHA，下载对应 Release（不是 latest）并核对实际 APK 大小、版本、清单摘要和 tag 提交。然后验证 Kit 固定快照、Python 工具、JVM 用例、Lint 和合成数据的 API 36 模拟器交互。没有发布成功的运行标记为未验证，不会拿上一版顶替。

自动模拟器冒烟覆盖：同一总览的两个独立排除项、点词/表达进入练习、保留查询和筛选返回。手动勾选 emulator 可执行完整设备套件；手动源码验证并不证明 APK 身份。真机录音音质与手感不由模拟器代替。历史上游 PR 发布或 Pages 部署不是当前 fork 的流程，缺席的专用测试不算通过。

## 数据与安全

保留应用数据迁移、私有 GitHub PAT 的 Keystore 保护和有效 APK 校验。公开的固定 APK 签名材料并不能证明发布者身份，避免安装不受信任来源的同签名安装包。原作者 MIT 许可证及第三方声明继续保留。
