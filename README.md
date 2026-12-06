# AI 团队手机端 APK（远程 WebView 壳）

已内置四位 AI 成员 Q 版合照作为桌面图标，支持全屏无地址栏、顶部下拉强制拉取电脑最新界面、上传手机图片/文件、双按返回防误退、长按桌面图标随时改服务器地址。

## 3 步免费云端打包（电脑无需装 Android Studio）

1. 在 GitHub 新建一个 **Private（私有）** 仓库（例如 `ai-team-apk`）。
2. 将本压缩包解压后的**全部文件**推送到该仓库（确保 `.github/workflows/build-apk.yml` 在仓库根目录）：
   ```bash
   git init
   git add .
   git commit -m "init AI team mobile apk"
   git branch -M main
   git remote add origin https://github.com/你的用户名/ai-team-apk.git
   git push -u origin main
   ```
3. 打开 GitHub 仓库顶部的 **Actions** 标签页，等待约 2 分钟出现绿色对勾后，点进去在底部的 **Artifacts** 下载 `AI-Team-Workstation-APK`，解压出 `app-debug.apk` 发到手机安装即可。

## 日常使用提示
- **自动同步更新**：电脑端更新 `workstation` 界面后，手机重启 App 或在屏幕最顶部区域向下拉刷新即可同步，无需重打 APK。
- **修改服务器地址**：在手机桌面**长按 App 图标** → 点击「服务器地址」即可随时修改，或连不上时直接点错误页的「修改服务器地址」。
- **修改 App 名字**：改 `app/src/main/res/values/strings.xml` 里的 `app_name`，再 `git push` 即可自动重打。
