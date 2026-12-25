// EmuBox 匿名反馈中继：校验客户端提交，使用仅 Issues 写权限的 token 创建仓库 Issue。
// 不记录请求来源，不把 GitHub 原始错误透传给客户端。

const MAX_BODY_BYTES = 64 * 1024;
const MAX_TITLE = 120;
const MAX_BODY = 4000;
const MAX_ISSUE_BODY = 6000;
const MAX_CONTACT = 120;
const MAX_ENTRY = 200;
const MAX_SECTION = 80;
const MAX_LOGS = 3000;

const KINDS = {
  bug: { label: "Bug 反馈", prefix: "[Bug] ", tag: "bug" },
  submit: { label: "新项目推荐", prefix: "[推荐] ", tag: "" },
  data: { label: "数据纠错", prefix: "[数据纠错] ", tag: "data" },
  feature: { label: "功能建议", prefix: "[建议] ", tag: "enhancement" },
};

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/v1/feedback") return json({ ok: false, error: "not_found" }, 404);
    if (request.method !== "POST") return json({ ok: false, error: "method_not_allowed" }, 405, { Allow: "POST" });
    if (await rateLimited(request, env)) return json({ ok: false, error: "rate_limited" }, 429);
    const contentType = (request.headers.get("content-type") || "").toLowerCase();
    if (!contentType.startsWith("application/json")) return json({ ok: false, error: "json_required" }, 400);

    const raw = await readLimitedText(request, MAX_BODY_BYTES);
    if (raw === null) return json({ ok: false, error: "payload_too_large" }, 413);
    let data;
    try {
      data = JSON.parse(raw);
    } catch {
      return json({ ok: false, error: "invalid_json" }, 400);
    }
    if (!data || typeof data !== "object" || Array.isArray(data)) return json({ ok: false, error: "invalid_payload" }, 400);

    const checked = validate(data);
    if (!checked.ok) return json({ ok: false, error: checked.error }, 400);

    const token = env.GITHUB_TOKEN;
    if (!token) return json({ ok: false, error: "relay_not_configured" }, 503);
    const repo = (env.GITHUB_REPO || "mihsian77/Emubox").trim();
    if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repo)) return json({ ok: false, error: "relay_not_configured" }, 503);

    const kind = KINDS[checked.kind];
    const prefix = kind.prefix;
    const issueTitle = checked.title.startsWith(prefix) ? checked.title : prefix + checked.title;
    const payload = {
      title: issueTitle.slice(0, 200),
      body: checked.body,
    };
    if (kind.tag) payload.labels = [kind.tag];

    // 可选 KV 去重：客户端超时后换中继重试时会带同一个 request_id，避免重复建 Issue
    const kv = env.FEEDBACK_KV;
    const cacheKey = checked.request_id ? `feedback:${checked.request_id}` : "";
    if (kv && cacheKey) {
      try {
        const existing = await kv.get(cacheKey);
        if (existing) return json({ ok: true }, 200);
      } catch {}
    }

    let upstream;
    try {
      upstream = await fetch(`https://api.github.com/repos/${repo}/issues`, {
        method: "POST",
        headers: {
          Accept: "application/vnd.github+json",
          Authorization: `Bearer ${token}`,
          "Content-Type": "application/json",
          "User-Agent": "EmuBox-Feedback-Relay",
          "X-GitHub-Api-Version": "2022-11-28",
        },
        body: JSON.stringify(payload),
      });
    } catch {
      return json({ ok: false, error: "upstream_unreachable" }, 503);
    }

    if (upstream.status === 403 || upstream.status === 429) {
      return json({ ok: false, error: "upstream_rate_limited" }, 429);
    }
    if (!upstream.ok) {
      // 只保留状态码，避免把上游响应细节或仓库信息透给客户端
      return json({ ok: false, error: "upstream_error" }, 502);
    }
    if (kv && cacheKey) {
      try { await kv.put(cacheKey, "ok", { expirationTtl: 86400 }); } catch {}
    }
    return json({ ok: true }, 200);
  },
};

function validate(data) {
  const kindKey = typeof data.kind === "string" ? data.kind.trim() : "";
  if (!Object.prototype.hasOwnProperty.call(KINDS, kindKey)) return { ok: false, error: "invalid_kind" };
  if (typeof data.website === "string" && data.website.trim() !== "") return { ok: false, error: "rejected" };

  const requestId = cleanLine(data.request_id, 80);
  if (requestId && !/^[A-Za-z0-9._-]+$/.test(requestId)) return { ok: false, error: "invalid_request_id" };

  const title = cleanLine(data.title, MAX_TITLE);
  if (!title) return { ok: false, error: "title_required" };

  const body = typeof data.body === "string" ? data.body.trim() : "";
  if (body.length < 5) return { ok: false, error: "body_too_short" };
  if (body.length > MAX_BODY) return { ok: false, error: "body_too_long" };

  const entry = cleanLine(data.entry, MAX_ENTRY);
  const section = cleanLine(data.section, MAX_SECTION);
  const contact = cleanLine(data.contact, MAX_CONTACT);
  const attachDevice = data.attach_device === true;
  const attachLogs = data.attach_logs === true;

  const appVersion = cleanLine(data.app_version, 40);
  const appVersionCode = nonNegativeInt(data.app_version_code);
  const androidApi = nonNegativeInt(data.android_api);
  const androidRelease = cleanLine(data.android_release, 20);
  const abis = cleanLine(data.abis, 80);
  const deviceModel = cleanLine(data.device_model, 80);
  const soc = cleanLine(data.soc, 80);
  let logs = attachLogs && typeof data.logs === "string" ? cleanMultiline(data.logs) : "";
  if (logs.length > MAX_LOGS) {
    logs = logs.slice(0, MAX_LOGS) + "\n…（日志过长已截断）";
  }

  const kind = KINDS[kindKey];
  const lines = [
    "### 来源",
    "EmuBox 应用内匿名提交",
    "",
    "### 类型",
    kind.label,
    "",
    "### 详情",
    body,
  ];
  if (entry || section) {
    lines.push("", "### 相关条目");
    if (entry) lines.push(`- 条目：${entry}`);
    if (section) lines.push(`- 分区：${section}`);
  }
  if (contact) lines.push("", "### 联系方式（可选）", contact);
  if (attachDevice) {
    const deviceLines = [];
    if (deviceModel) deviceLines.push(`- 机型：${deviceModel}`);
    if (soc) deviceLines.push(`- SoC/平台：${soc}`);
    if (androidRelease || androidApi) {
      const release = androidRelease ? `Android ${androidRelease}` : "Android";
      deviceLines.push(androidApi ? `- ${release} (API ${androidApi})` : `- ${release}`);
    }
    if (appVersion || appVersionCode) {
      const build = appVersionCode ? ` (build ${appVersionCode})` : "";
      deviceLines.push(`- App：EmuBox v${appVersion || "unknown"}${build}`);
    }
    if (abis) deviceLines.push(`- ABI：${abis}`);
    if (deviceLines.length) lines.push("", "### 设备信息（自动附带）", ...deviceLines);
  }
  if (logs) {
    const fence = pickFence(logs);
    const baseLength = lines.join("\n").length;
    const room = MAX_ISSUE_BODY - baseLength - fence.length * 2 - 80;
    if (room > 0) {
      const clipped = logs.length > room ? logs.slice(0, room) + "\n…（日志过长已截断）" : logs;
      lines.push("", "### 最近日志（自动附带）", fence, clipped, fence);
    }
  }

  const issueBody = lines.join("\n");
  if (issueBody.length > MAX_ISSUE_BODY) return { ok: false, error: "body_too_long" };
  return { ok: true, kind: kindKey, title, body: issueBody, request_id: requestId };
}

function nonNegativeInt(value) {
  return Number.isSafeInteger(value) && value >= 0 ? value : 0;
}

function cleanLine(value, max) {
  if (typeof value !== "string") return "";
  return value.replace(/[\r\n\t]+/g, " ").trim().slice(0, max);
}

function cleanMultiline(value) {
  return value.replace(/\u0000/g, "").replace(/\r\n?/g, "\n").trim();
}

function pickFence(text) {
  let longest = 3;
  for (const run of text.match(/~+/g) || []) longest = Math.max(longest, run.length);
  return "~".repeat(longest + 1);
}

async function rateLimited(request, env) {
  const limiter = env.FEEDBACK_RATE_LIMITER;
  if (!limiter || typeof limiter.limit !== "function") return false;
  try {
    const ip = request.headers.get("CF-Connecting-IP") || "unknown";
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(ip));
    const hex = Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
    const result = await limiter.limit({ key: `feedback:${hex}` });
    return Boolean(result && result.success === false);
  } catch {
    // 限流绑定不可用时放行请求，由上游 GitHub 与部署侧规则兜底，避免误伤正常反馈
    return false;
  }
}

async function readLimitedText(request, limit) {
  const declared = Number(request.headers.get("content-length") || "0");
  if (Number.isFinite(declared) && declared > limit) return null;
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > limit) {
      try { await reader.cancel(); } catch {}
      return null;
    }
    chunks.push(value);
  }
  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(merged);
}

function json(obj, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...extraHeaders,
    },
  });
}

export { validate, KINDS };