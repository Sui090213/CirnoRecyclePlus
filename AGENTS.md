# AGENTS.md

## 发布约定（2026-11-14 起）

- **ColorOS 系统更新禁用模块不再更新。**
  - `module-coloros17-ota/` 冻结在 `v1.4.1 / 14004`：不再改功能、不再改 `module.prop` 版本，也不要求随主版本重新打包。
  - 发布时如需上传，直接沿用现有 `Cirno-ColorOS17-OTA-Disabler-v1.4.1.zip` 即可，不需要重新打包。
  - 只有用户明确要求时才恢复该模块的更新。
- 主模块 `module/`（Cirno Recycle+ Magisk/KernelSU 模块）继续随版本正常更新。
- `update.json` 仍按正式版发布流程维护；beta 版本不推送（保持指向最近的稳定版）。
- 版本号同步位置：`app/build.gradle.kts` 的 `versionCode` / `versionName`、`app/src/main/AndroidManifest.xml` 的 `com.flyingr.version`、`app/src/main/res/values/strings.xml` 的 `app_version`，以及主模块 `module/module.prop`。
- 发布由 tag `v*` 触发 `.github/workflows/release.yml`；Release 资产由 CI 生成，校验以 `CHECKSUMS.txt` 为准。
- **远程公告走仓库根目录的 `announcement.json`（自动维护，不需要用户手动上传）**：
  - App 侧按 `raw.githubusercontent.com/.../main/announcement.json` → jsDelivr 镜像的顺序拉取，5 秒超时；
  - 404 视为「暂时没有公告」，只有真正连不上才显示红色提醒条；
  - 每次发版时把当期的 `announcement.json`（`id` 用发布日期或版本号，改 `id` 才算新公告）一并提交到仓库根目录，
    用户要求"以后公告文件也自动上传"，所以这一步默认执行，不用再问。
  - 呈现方式由 `level` 决定：`critical` / `urgent` / `emergency` / `alert` / `high` = **紧急公告**（全屏通知，
    点「我知道了」才消失，确认前不写「已读」）；其余（`info` / `warn` …）= 顶部小横条 + 点击展开详情。
- 发布统一由 Lead 通过 GitHub Git Data API 完成：blobs → tree → commit → 更新 `main` → 建 tag；
  本机没有 `.git`，不要尝试 `git` 命令。

## 构建环境（Windows）

- JDK 25 + Android SDK 36。若 Gradle 访问用户目录被拒，把 `GRADLE_USER_HOME`、`TEMP`、`TMP`、`ANDROID_USER_HOME` 指向可写目录（例如 `D:\deepseek\.tmp\...`）。
- Kotlin 编译可用 `-Pkotlin.compiler.execution.strategy=in-process` 规避 daemon 临时文件权限问题。
- 单测：`:app:testDebugUnitTest`；本机 Gradle test worker 异常时，可用 JUnitCore 直接运行编译出的测试类。
