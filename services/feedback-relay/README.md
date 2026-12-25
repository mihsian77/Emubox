# EmuBox 匿名反馈中继

应用内反馈入口优先向本服务提交，由服务端使用仅 `Issues: Read and write` 权限的 GitHub token 在 `mihsian77/Emubox` 创建 Issue。客户端不保存也不接触 token；复制反馈内容、系统分享和 GitHub 预填页作为兜底保留。

## 部署 Netlify Function

入口在 `netlify/functions/feedback.mjs`，复用 `worker.js` 的校验、蜜罐、限流和 GitHub 提交逻辑；`netlify/functions/api.mjs` 提供只读配置代理 `/v1/config/feedback.json` 与 `/v1/config/feedback.sig`。`netlify.toml` 已指定 `public` 和 `netlify/functions`。

1. 用 GitHub 登录 Netlify，在 `services/feedback-relay` 目录创建站点（例如 `emubox-feedback`）；或使用 `netlify deploy`。
2. 在 GitHub 创建只对 `mihsian77/Emubox` 有 `Issues: Read and write` 权限的 fine-grained token，设为 Netlify 站点的 Production 环境变量 `GITHUB_TOKEN`；`GITHUB_REPO=mihsian77/Emubox`。不要写进仓库或 APK。
3. 部署：

   ```bash
   cd services/feedback-relay
   netlify deploy --prod --no-build --dir public --functions netlify/functions --site <站点名或站点 ID>
   ```

4. 新站点可能默认开启访客登录保护，匿名请求返回 401；在站点访问控制里关闭，或调用 API 把 `sso_login` 设为 `false`。确认：

   ```bash
   curl -i https://<站点域名>/v1/feedback       # 405 JSON
   curl -i https://<站点域名>/v1/config/feedback.json  # 200
   ```

5. 把 `https://<站点域名>` 填入仓库根目录 `feedback.json` 的 `relay_urls`，推送后由 `.github/workflows/feedback-config.yml` 用仓库 secret `FEEDBACK_DATA_SIGNING_KEY` 生成 `feedback.sig` 并同步到 App assets。客户端从中性服务成对拉取配置与签名，验签通过后采用；失败回退安装包内置配置。

客户端默认从 `https://emubox-feedback.netlify.app/v1/config/feedback.json`（及 `feedback.sig`）拉配置；Netlify 站点需叫 `emubox-feedback`，如果换域名要同步改 `app/src/main/java/com/emubox/app/FeedbackRelay.kt` 的 `SERVICE_BASE` 并重新发版。`feedback.json` 的 `relay_urls` 在站点部署前保持空数组，此时 App 内匿名提交按钮不可用，复制、系统分享和 GitHub 兜底仍可用。

Netlify 函数内置按 IP 的单实例内存限流（5 次 / 60 秒），多实例下只是尽力而为；高滥用风险时在 Netlify 侧补充限流规则。服务端不记录请求来源 IP，只保留状态码，不把 GitHub 原始错误返回给客户端。

## 部署 Cloudflare Worker

`wrangler.toml` 默认 `GITHUB_REPO = "mihsian77/Emubox"`。创建仅本仓 Issues 写权限的 token 后：

```bash
wrangler secret put GITHUB_TOKEN
wrangler deploy
```

可选创建 KV 并绑定 `FEEDBACK_KV`，按 `request_id` 去重 24 小时；可选绑定 `FEEDBACK_RATE_LIMITER`，按哈希后的客户端 IP 限流。Worker 地址也可以填入 `feedback.json` 的 `relay_urls`，客户端按顺序重试多个地址。

## 接口契约

`POST /v1/feedback`，JSON，请求体上限 64 KB：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `kind` | 是 | `bug` / `submit` / `data` / `feature` |
| `title` | 是 | 单行，≤120 字；服务端按类型加 `[Bug] ` / `[推荐] ` / `[数据纠错] ` / `[建议] ` 前缀 |
| `body` | 是 | 用户详情原文，5–4000 字；服务端统一组装 Markdown |
| `entry` / `section` | 否 | 相关条目 / 分区，进入「相关条目」段 |
| `contact` | 否 | 联系方式，≤120 字 |
| `attach_device` | 否 | 为 `true` 时才渲染设备信息 |
| `device_model` / `soc` / `android_release` / `android_api` / `abis` / `app_version` / `app_version_code` | 否 | 设备与客户端信息，仅 `attach_device` 为 true 时使用 |
| `attach_logs` | 否 | 为 `true` 且 `logs` 非空时才渲染最近日志 |
| `logs` | 否 | 最多 3000 字，超出截断；服务端用动态长度代码围栏包住 |
| `request_id` | 否 | 字母数字和 `._-`，≤80；重试复用，配置 KV 时去重 |
| `website` | 否 | 蜜罐，正常始终为空，非空直接拒绝 |

类型标签：`bug` → `bug`，`data` → `data`，`feature` → `enhancement`，`submit` 不加标签。

响应：成功 `200 {"ok":true}`（不返回 Issue 地址）；校验失败 `400 {"ok":false,"error":"..."}`；限流 `429`；未配置 token `503 relay_not_configured`。

Issue 正文依次包含：来源、类型、详情，以及按需出现的相关条目、联系方式、设备信息、最近日志；正文总长不超过 6000 字。

## 本地测试

```bash
node test.mjs
node test-netlify.mjs
node test-api.mjs
```

测试不访问真实 GitHub，覆盖方法/路径、Content-Type、蜜罐、四种类型与标签/前缀、字段校验、设备与日志开关、日志截断、`request_id` 去重、限流、错误脱敏和配置代理。