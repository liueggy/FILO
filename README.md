<div align="center">

<img src="./android/icon/icon-master-1024.png" width="96" height="96" alt="FILO App Icon" />

# FILO

**一款兼具 Material 3 Expressive 美学、极速体验与隐私优先的现代 Android 文件管理器**

*An expressive, fast, and privacy-first Android file manager built with Kotlin & Jetpack Compose.*

[![Latest Release](https://img.shields.io/github/v/release/liueggy/FILO?style=for-the-badge&color=1B8A6B&label=Release)](https://github.com/liueggy/FILO/releases)
[![Build APK](https://img.shields.io/github/actions/workflow/status/liueggy/FILO/release-apk.yml?branch=main&style=for-the-badge&label=Build)](https://github.com/liueggy/FILO/actions/workflows/release-apk.yml)
[![i18n Check](https://img.shields.io/github/actions/workflow/status/liueggy/FILO/i18n-check.yml?branch=main&style=for-the-badge&label=i18n)](https://github.com/liueggy/FILO/actions/workflows/i18n-check.yml)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/liueggy/FILO/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin%202.0-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)

<p align="center">
  <a href="#-界面预览">界面预览</a> •
  <a href="#-核心特性">核心特性</a> •
  <a href="#-近期重点更新">近期更新</a> •
  <a href="#-技术架构">技术架构</a> •
  <a href="#-下载与构建">下载与构建</a>
</p>

</div>

---

## 📱 界面预览

<p align="center">
  <img src="./screenshots/home.png" width="30%" alt="FILO 首页" />
  <img src="./screenshots/browse.png" width="30%" alt="FILO 浏览页" />
  <img src="./screenshots/settings.png" width="30%" alt="FILO 设置页" />
</p>

---

## ✨ 核心特性

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🎨 Material 3 Expressive 视觉美学</h3>
      <ul>
        <li><b>深度个性化</b>：纯粹 <b>AMOLED</b> 纯黑模式、<b>Material You</b> 动态取色、Cookie 形状图标、自定义字体与圆角、触觉反馈</li>
        <li><b>灵活布局</b>：2/3 列网格与列表自由切换，按文件夹分组浏览图片、视频、音频与文档</li>
        <li><b>中文排版精修</b>：全面 <b>100% 简体中文汉化</b>（1,054 条词条 + 3 组复数，CI 自动校验），优化多行行高与等宽数字（<code>tnum</code>）对齐</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔍 生产级文件搜索引擎</h3>
      <ul>
        <li><b>多维智能筛选</b>：支持按时间、体积、文件类型组合过滤，内置 <code>regex:</code> 正则表达式匹配与安全语法校验</li>
        <li><b>内容检索与摘要</b>：支持纯文本/代码与 <b>PDF 内容搜索</b>，提供 300ms 防抖、可取消扫描、截断/远程目录提示与关键词高亮</li>
        <li><b>历史与预设</b>：内置 MRU 最近搜索历史（15 条）与可命名筛选预设（12 条）一键复用</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>📄 全能内置查看器与 PDF 工具箱</h3>
      <ul>
        <li><b>PDF 工具箱</b>：支持加密 PDF 打开、<b>删除指定页</b>、<b>斜向文字水印</b>（兼容中文/非 ASCII 位图回退）、<b>多图合并 PDF</b>、页面重排与签名标注</li>
        <li><b>多格式预览</b>：内置图片查看与编辑、Media3 视频播放器、全屏/迷你音乐播放器、电子表格与富文档查看器、漫画/电子书阅读器与文本编辑器</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🌐 局域网、云端与自动化工具</h3>
      <ul>
        <li><b>Wi-Fi 文件服务</b>：响应式双语 Web UI，支持<b>拖拽上传</b>、进度条、多选<b>流式 ZIP 打包下载</b>（防路径穿越）、图片/视频/音频/文本在线预览</li>
        <li><b>文件夹同步与备份</b>：支持单向/镜像模式、冲突策略（保留最新 / 覆盖 / 重命名 / 跳过）、50 条同步历史记录，以及仅 Wi-Fi / 充电后台定时同步</li>
        <li><b>全协议挂载</b>：内置 LocalSend 点对点快传，统一支持 <b>Google Drive、Dropbox、MEGA、SMB、SFTP、FTP、WebDAV、Nextcloud</b></li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>🧹 存储清理与空间分析</h3>
      <ul>
        <li><b>空间分析器</b>：顶部堆叠比例条 + 交互图例，支持按大小 / 名称 / 文件数排序，带动画比例条与重试状态</li>
        <li><b>智能清理</b>：存储健康度状态徽章、平滑动画占用条、重复/大文件识别与可折叠清理建议</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🔒 隐私安全与高级能力</h3>
      <ul>
        <li><b>生物识别保险箱 & 回收站</b>：指纹/密码保护私密空间，回收站支持保留时长设置与一键恢复</li>
        <li><b>压缩包与效率工具</b>：支持 <b>ZIP / RAR / TAR</b> 浏览与解压、AES-256 加密压缩（保留真实文件名）、<b>双栏文件管理</b>、<b>Shizuku / Root</b> 系统目录访问</li>
      </ul>
    </td>
  </tr>
</table>

---

## 🚀 近期重点更新

- **生产级搜索重构**（`com.filo.filemanager.search`）：新增 `FileSearchEngine`、`SearchHistoryStore`、PDF 内容检索、300ms 防抖、搜索状态横幅、关键词高亮及 JVM 单元测试。
- **高级工具全面升级**：Wi-Fi 文件服务支持 `/download-zip` 流式打包与在线预览，工具箱面板集成运行状态圆点、复制 PIN 与系统分享；文件夹同步接入历史记录、冲突策略与 WorkManager 定时约束；加密 ZIP 修复为保留真实文件名。
- **空间分析与清理焕新**：新增堆叠比例条与排序标签、动画占用条、存储健康度徽章与可折叠快捷清理建议卡片。
- **全量简体中文汉化 & UI/UX 精修**：补齐并校验全部 1,054 条中英文资源，清除 25 处原生 `Toast.makeText` 统一为内联动画状态条，抬升过小字号并覆盖 54 处 `tnum` 等宽数字。
- **CI/CD 提速与护栏**：新增 `i18n-check.yml` 自动资源校验工作流；优化 `release-apk.yml`（合并单次 Gradle 调用、`gradle/actions/setup-gradle@v4` 缓存、`--parallel --build-cache`、自动取消过期构建）。

---

## 🛠️ 技术架构

| 层次 | 技术栈 |
|---|---|
| **UI 与动效** | Kotlin `2.0.21` · Jetpack Compose · Material 3 Expressive · `graphics-shapes` · Coil |
| **多媒体与投屏** | AndroidX Media3 (`exoplayer`, `ui`, `session`, `cast`) |
| **文档与压缩** | PDFBox Android · Zip4j · Unrar5j · 自定义 OLE2/Office 解析器 |
| **云端与局域网** | OkHttp · NanoHTTPD (LocalSend & Wi-Fi 服务) · Google Drive API · Dropbox SDK · MEGA SDK · SMBJ · SSHJ · Commons Net · Sardine WebDAV |
| **系统与后台** | WorkManager · BiometricPrompt · Shizuku · `libsu` |
| **CI/CD 与测试** | GitHub Actions · JUnit 4 · Python 多语言一致性检查 |

---

## 📦 下载与构建

### 直接下载
前往 [GitHub Releases](https://github.com/liueggy/FILO/releases) 获取最新构建的 APK 安装包与 `SHA-256` 校验文件。

### 从源码构建
环境要求：**Android SDK 36**、**JDK 17+**。

```bash
cd android
./gradlew :app:assembleRelease
```

运行单元测试：

```bash
cd android
./gradlew :app:testDebugUnitTest
```

### GitHub Actions 工作流
- **自动校验多语言资源**（`push` / `PR` 到 `main`）：[`.github/workflows/i18n-check.yml`](./.github/workflows/i18n-check.yml)
- **构建与发布 APK**（推送 `v*` 标签或手动 `workflow_dispatch`，支持 `release` / `debug` 及跳过单测开关）：[`.github/workflows/release-apk.yml`](./.github/workflows/release-apk.yml)

---

## 📄 开源协议

本项目基于 [MIT License](./LICENSE) 开源。
