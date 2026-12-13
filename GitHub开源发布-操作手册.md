# GitHub 开源发布操作手册

本仓库已准备就绪，只差「在 GitHub 建空仓库 + 推送」两步——这两步涉及你的账号，需要你本人操作。

- 仓库地址规划：`https://github.com/SoENG9/ai-coding-assistant`
- 可见性：Public（公开）
- 本地分支：`main`，已提交（commit `c6b083f`），工作区干净
- 提交身份：`SoENG9 <iwego@qq.com>`

---

## 第 1 步：在 GitHub 网页建一个空仓库

1. 浏览器打开 https://github.com/new ，登录你的账号 `SoENG9`。
2. Repository name 填：`ai-coding-assistant`
3. Description（可选）填：一款运行在 Android 手机上的本地 / 云端双引擎 AI 编程助手
4. **不要**勾选 "Add a README"、"Add a .gitignore"、"Choose a license"——保持仓库完全空白（本地已有这些文件）。
5. 可见性选 **Public**。
6. 点 **Create repository**。

---

## 第 2 步：推送（二选一）

建好后 GitHub 会显示一段命令。在本目录（`.../project`）打开终端，按下面执行。

### 方式 A：HTTPS + 个人访问令牌（PAT）——推荐，无需装 gh

GitHub 已不支持用账号密码推送，需要用 PAT 当作密码：

1. 先生成 PAT：GitHub 右上角头像 → Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate new token。
   - Note 随便填（如 `android-repo-push`）
   - Expiration 选 90 days 或更长
   - 权限勾选 **`repo`**（完整仓库权限）这一项即可
   - 生成后**复制保存好**这串 token（只显示一次）

2. 在本目录终端执行（逐行）：

```bash
git remote add origin https://github.com/SoENG9/ai-coding-assistant.git
git branch -M main
git push -u origin main
```

   弹出的用户名认证：
   - Username 填 `SoENG9`
   - Password 处粘贴刚才的 **PAT**（不是 GitHub 登录密码）
   - Windows 可能弹出凭据管理器，勾选"记住"即可，之后不用再输。

3. 推送完成后刷新仓库页面，应能看到全部源码、README、LICENSE。

### 方式 B：已在别处配置了 SSH key

如果你本机已配置 GitHub SSH 密钥，改用：

```bash
git remote add origin git@github.com:SoENG9/ai-coding-assistant.git
git branch -M main
git push -u origin main
```

---

## 推送后建议做的收尾（在 GitHub 网页）

- 仓库页面右侧 **About** 里填一句简介，并勾选 **Readme / GPL-3.0 license / Activity**，让主页更完整。
- 确认 LICENSE 显示为 GPL-3.0、README 正常渲染。
- 若后续本地有改动：`git add -A && git commit -m "说明" && git push`。

---

## 常见问题

- **push 报 `remote: Repository not found`**：检查仓库名/owner 是否拼写正确，或 PAT 是否有 `repo` 权限。
- **push 报 `Authentication failed`**：密码处要用 PAT，不是账号密码；token 过期需重新生成。
- **想改成私有**：仓库 Settings → General → 最下方 Danger Zone → Change visibility。
- **本地仓库位置**：`C:/Users/HW/WorkBuddy/2026-12-13-16-41-49/_src_inspect/project`（含 `.git`，可直接在此执行上面的命令）。
