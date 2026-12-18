# 清逆（QingNi）

一款运行在 Android 手机上的 **MCP 工具载体**：把完整的 Python / 命令行用户态环境与一整套逆向工具链内置进 APK，通过 Streamable HTTP（JSON-RPC 2.0）对外暴露 MCP 工具，供 AI 客户端或脚本远程调用。

- 应用名：**清逆**
- 包名：`com.qingni.bs`
- 当前版本：`1.9.1-mcp`（versionCode 14）
- 最低 Android：7.0（API 24）

## 特性

- **完整内置用户态环境**：基于 Termux aarch64 rootfs，含 CPython 3.14 + pip、bash、node、php、git、busybox 等 566 个命令行工具，首次启动解压到 App 私有目录，无需联网下载。
- **清风逆向工具链**：JDK 17、jadx、APKEditor、apksigner、android.jar、keytool，以及 rizin / frida / blutter / cloudflared 等原生库。
- **Shizuku 完整镜像**：普通模式之外，可把环境等长重定向复制到 `/data/local/tmp/mcpdroid_rootfs`，供 Shizuku / Root 通道以 shell 身份执行。
- **MCP 服务**：前台 Service，默认监听 `http://127.0.0.1:8899`，支持 initialize / tools/list / tools/call，带 session、token 与 CORS。
- **可调节置信度阈值的屏幕识别**（可选能力）。

## MCP 工具

工具按能力分组，均在 `McpServer.kt` 中注册：

| 分类 | 工具 |
|---|---|
| 基础协议 | `initialize`、`ping` |
| Shell 通道 | `shell_exec`、`shizuku`、`root`、`normal`、`device_info`、`net_info` |
| 屏幕交互 | `shizuku_tap`、`shizuku_swipe`、`shizuku_keyevent`、`screenshot`、`screenrecord` |
| 文件 | `file_list`、`file_read`、`file_write` |
| APK | `apk_info`、`apk_unpack`、`apk_repack`、`apk_sign`、`apk_install`、`build_apk` |
| 日志 | `logcat_read`、`logcat_clear` |
| 网络 | `web_fetch`、`browser_open`、`cloudflared` |
| Python | `python_exec`、`python_pip`、`python_version` |
| 环境 | `env_info`、`shizuku_status`、`mirror_rebuild` |
| Java 工具链 | `toolchain_info`、`java_exec` |
| 反编译/重建 | `jadx_decompile`、`apk_decode`、`apk_rebuild2`、`apk_sign_v2` |
| 系统工具 | `busybox_exec`、`native_tool`、`blutter` |

## 构建

环境要求：JDK 17、Android SDK Platform 35、Gradle 8.9（wrapper 已内置）。

```bash
cd McpDroid
# 本地需有 local.properties 指向 SDK（该文件已加入 .gitignore，不入库）
#   sdk.dir=/path/to/android-sdk
./gradlew assembleRelease
```

产物为未签名 APK（`app/build/outputs/apk/release/app-release-unsigned.apk`），按需用自有 keystore 通过 `apksigner` 签名。

### 内置资产（重要）

出于 GitHub / Gitee **单文件 100MB 上限**，以下两个大资产**不在本仓库中**，需单独获取后放到 `McpDroid/app/src/main/assets/`：

| 文件 | 说明 |
|---|---|
| `termux_rootfs.tar.xz` | Termux aarch64 用户态 rootfs（约 126MB） |
| `ext_tools.tar.xz` | 清风逆向工具链（JDK17 / jadx / APKEditor / 原生库，约 142MB） |

放置后再执行构建即可。相关逻辑见 `Rootfs.kt`（解压与增量修补）与 `Toolchain.kt`（工具链状态检测）。

### 安装包

编译好的 APK（277MB）同样超过单文件上限，不作为仓库文件，而是通过 GitHub Releases 分发。可在仓库的 Releases 页面下载 `清逆-v1.9.1-完整无损版.apk`。

## 代码结构

```
McpDroid/app/src/main/java/com/qingni/bs/
├── McpServer.kt      # MCP JSON-RPC 服务与工具分发
├── McpService.kt     # 前台 Service
├── Rootfs.kt         # rootfs 与工具链解压、Shizuku 镜像
├── Toolchain.kt      # 清风工具链状态
├── Shell.kt          # 普通/Shizuku/Root 三通道执行
├── PythonTools.kt    # Python 执行与 pip
├── ApkTools.kt/BuildTools.kt/ApkSigner.java  # APK 相关能力
├── MainActivity.kt / McpFragment.kt / SettingsFragment.kt / ToolsFragment.kt / Ui.kt  # 界面
└── App.kt / Features.kt / Permissions.kt / Browser.kt  # 支撑
```

## 许可

见 [LICENSE](LICENSE)。内置资产（Termux rootfs、清风工具链）各自遵循其上游许可。
