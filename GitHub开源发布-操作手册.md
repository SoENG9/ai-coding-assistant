# GitHub 开源发布操作手册（gh CLI 版）

本仓库已准备就绪。本机已安装 GitHub CLI（`gh v2.106.1`），只差「浏览器授权 + 一条命令建仓推送」——授权涉及你的账号，需要你本人操作一次，之后推送都免密。

- 仓库地址规划：`https://github.com/SoENG9/ai-coding-assistant`
- 可见性：Public（公开）
- 本地分支：`main`，已提交（commit `cc9e215`），工作区干净
- 提交身份：`SoENG9 <iwego@qq.com>`
- 本地仓库位置：`C:/Users/HW/WorkBuddy/2026-12-13-16-41-49/_src_inspect/project`（含 `.git`）

---

## 第 1 步：浏览器授权（只需一次）

在**你自己的终端**里执行（本目录任意位置均可）：

```bash
gh auth login
```

交互选项依次选：

1. `Where do you use GitHub?` → **GitHub.com**
2. `What is your preferred protocol for Git operations?` → **HTTPS**
3. `Authenticate Git with your GitHub credentials?` → **Yes**
4. `How would you like to authenticate GitHub CLI?` → **Login with a web browser**
5. 屏幕会显示一个一次性验证码（形如 `XXXX-XXXX`），按回车会自动打开浏览器；在浏览器里登录 `SoENG9` 并粘贴该码完成授权。

完成后验证：

```bash
gh auth status
```

看到 `Logged in to github.com account SoENG9` 即成功。授权信息会保存在本机，以后不用再做。

---

## 第 2 步：建仓 + 推送（一条命令）

授权完成后，在本目录（`.../project`）终端执行：

```bash
gh repo create SoENG9/ai-coding-assistant --public --source=. --remote=origin --push
```

这一条命令会同时完成：在 GitHub 建公开仓库、把本地 `origin` 指向它、推送 `main` 分支。GitHub 会提示确认创建公开仓库，回车确认即可。

完成后浏览器打开 `https://github.com/SoENG9/ai-coding-assistant`，应能看到全部源码、README、LICENSE、CHANGELOG。

---

## 备选：手动分步（gh 命令出问题时用）

```bash
# 建公开仓库但不推送
gh repo create SoENG9/ai-coding-assistant --public --source=. --remote=origin --push=false
# 手动推
git branch -M main
git push -u origin main
```

或完全走网页建仓（保持空白、不勾 README/gitignore/license），再手动设 remote：

```bash
git remote add origin https://github.com/SoENG9/ai-coding-assistant.git
git push -u origin main
```

---

## 推送后收尾（可选）

- 仓库页 **About** 填一句简介，勾选 **Readme / GPL-3.0 license / Activity**，主页更完整。
- 确认 LICENSE 显示为 GPL-3.0、README 正常渲染。
- 以后本地有改动：`git add -A && git commit -m "说明" && git push`（gh 授权后免密）。

---

## 常见问题

- **`gh: command not found`**：新装的 gh 未进当前终端 PATH，重开一个终端窗口即可；或执行
  `powershell -c "$env:Path += ';C:\Program Files\GitHub CLI'; gh --version"` 验证。
- **`gh auth login` 浏览器没自动打开**：手动打开提示的 URL，粘贴验证码。
- **`Repository not found` / `Authentication failed`**：先 `gh auth status` 确认登录的是 `SoENG9`；如登录错账号，`gh auth logout` 后重新 login。
- **想改成私有**：`gh repo edit SoENG9/ai-coding-assistant --visibility private`，或网页 Settings → Danger Zone。
