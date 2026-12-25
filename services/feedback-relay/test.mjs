import assert from "node:assert/strict";
import worker, { validate } from "./worker.js";

function req(method, path, body, headers = {}) {
  return new Request("https://relay.example.com" + path, {
    method,
    headers: { "Content-Type": "application/json", ...headers },
    body: body === undefined ? undefined : (typeof body === "string" ? body : JSON.stringify(body)),
  });
}

let calls = 0;
let lastSent = null;
let lastUrl = "";
const originalFetch = globalThis.fetch;
globalThis.fetch = async (url, init) => {
  calls++;
  lastUrl = String(url);
  lastSent = JSON.parse(init.body);
  assert.equal(init.headers.Authorization, "Bearer test-token");
  return new Response(JSON.stringify({ html_url: "https://github.com/mihsian77/Emubox/issues/42" }), { status: 201 });
};

const env = { GITHUB_TOKEN: "test-token", GITHUB_REPO: "mihsian77/Emubox" };

// 方法、路径、JSON 与 Content-Type
assert.equal((await worker.fetch(req("GET", "/v1/feedback"), env)).status, 405);
assert.equal((await worker.fetch(req("POST", "/other", {}), env)).status, 404);
assert.equal((await worker.fetch(req("POST", "/v1/feedback", "{bad"), env)).status, 400);
assert.equal((await worker.fetch(new Request("https://relay.example.com/v1/feedback", {
  method: "POST", headers: { "Content-Type": "text/plain" }, body: "x",
}), env)).status, 400);
assert.equal((await worker.fetch(req("POST", "/v1/feedback", []), env)).status, 400);

// 蜜罐与字段校验
assert.equal((await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "标题", body: "正文内容足够长", website: "http://spam",
}), env)).status, 400);
assert.equal(validate({ kind: "node", title: "标题", body: "正文内容足够长" }).error, "invalid_kind");
assert.equal(validate({ kind: "bug", title: "", body: "正文内容足够长" }).error, "title_required");
assert.equal(validate({ kind: "bug", title: "标题", body: "短" }).error, "body_too_short");
assert.equal(validate({ kind: "bug", title: "标题", body: "字".repeat(4001) }).error, "body_too_long");
assert.equal(validate({ kind: "bug", title: "标题", body: "正文内容足够长", request_id: "../bad" }).error, "invalid_request_id");

// 四种类型：标题前缀、标签、类型段落，四种都在本仓生成 Issue
const cases = [
  ["bug", "[Bug] ", ["bug"], "Bug 反馈"],
  ["submit", "[推荐] ", undefined, "新项目推荐"],
  ["data", "[数据纠错] ", ["data"], "数据纠错"],
  ["feature", "[建议] ", ["enhancement"], "功能建议"],
];
for (const [kind, prefix, labels, typeLabel] of cases) {
  calls = 0;
  let res = await worker.fetch(req("POST", "/v1/feedback", {
    kind, title: "下载中断", body: "切换 Wi-Fi 后任务没有继续",
    entry: "Winlator", section: "windows-compat",
  }), env);
  assert.equal(res.status, 200);
  assert.equal(calls, 1);
  assert.equal(lastUrl, "https://api.github.com/repos/mihsian77/Emubox/issues");
  assert.ok(lastSent.title.startsWith(prefix), lastSent.title);
  assert.deepEqual(lastSent.labels, labels);
  assert.ok(lastSent.body.includes("### 类型\n" + typeLabel));
  assert.ok(lastSent.body.includes("### 来源\nEmuBox 应用内匿名提交"));
  assert.ok(lastSent.body.includes("### 相关条目\n- 条目：Winlator\n- 分区：windows-compat"));
  assert.equal(lastSent.body.includes("### 设备信息"), false);
  assert.equal(lastSent.body.includes("### 最近日志"), false);
  const data = await res.json();
  assert.equal(data.ok, true);
  assert.equal("issue_url" in data, false);
}

// 已带前缀不重复加
calls = 0;
let res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "feature", title: "[建议] 已有前缀", body: "正文内容足够长",
}), env);
assert.equal(res.status, 200);
assert.equal(lastSent.title, "[建议] 已有前缀");

// 设备信息、日志只在对应开关打开时附带；日志过长会截断；Markdown 围栏不会被日志破坏
calls = 0;
res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "崩溃", body: "启动后崩溃",
  attach_device: true, attach_logs: true,
  device_model: "OnePlus 13", soc: "SM8750 (sun)", android_release: "16", android_api: 36,
  app_version: "1.4.2-pre", app_version_code: 10402001, abis: "arm64-v8a",
  logs: "line1\n```\n~~~~\n" + "x".repeat(5000),
}), env);
assert.equal(res.status, 200);
assert.ok(lastSent.body.includes("### 设备信息（自动附带）"));
assert.ok(lastSent.body.includes("- 机型：OnePlus 13"));
assert.ok(lastSent.body.includes("- Android：Android 16 (API 36)") || lastSent.body.includes("- Android 16 (API 36)"));
assert.ok(lastSent.body.includes("- App：EmuBox v1.4.2-pre (build 10402001)"));
assert.ok(lastSent.body.includes("### 最近日志（自动附带）"));
assert.ok(lastSent.body.length <= 6000);
assert.ok(lastSent.body.includes("日志过长已截断"));
assert.ok(lastSent.body.includes("~~~~~")); // 围栏比日志中最长的波浪线更长

res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "关闭开关", body: "正文内容足够长",
  attach_device: false, attach_logs: false, device_model: "泄漏设备", logs: "不该出现的日志",
}), env);
assert.equal(res.status, 200);
assert.equal(lastSent.body.includes("泄漏设备"), false);
assert.equal(lastSent.body.includes("不该出现的日志"), false);

// 可选 KV 按 request_id 去重
const kvStore = new Map();
const kvEnv = { ...env, FEEDBACK_KV: {
  get: async (key) => kvStore.get(key) ?? null,
  put: async (key, value) => { kvStore.set(key, value); },
} };
calls = 0;
const dedupePayload = {
  kind: "bug", title: "重复提交", body: "超时重试不能建两条 Issue",
  request_id: "req-12345",
};
res = await worker.fetch(req("POST", "/v1/feedback", dedupePayload), kvEnv);
assert.equal(res.status, 200);
assert.equal(calls, 1);
res = await worker.fetch(req("POST", "/v1/feedback", dedupePayload), kvEnv);
assert.equal(res.status, 200);
assert.equal(calls, 1);

// 可选 Workers Rate Limiting 绑定：超限直接 429，不调用 GitHub
let limitedKey = "";
const limitedEnv = { ...env, FEEDBACK_RATE_LIMITER: {
  limit: async ({ key }) => { limitedKey = key; return { success: false }; },
} };
calls = 0;
res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "限流测试", body: "正文内容足够长",
}, { "CF-Connecting-IP": "203.0.113.5" }), limitedEnv);
assert.equal(res.status, 429);
assert.equal((await res.json()).error, "rate_limited");
assert.match(limitedKey, /^feedback:[0-9a-f]{64}$/);
assert.equal(calls, 0);

// 未配置 token 不调用 GitHub
calls = 0;
res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "标题", body: "正文内容足够长",
}), {});
assert.equal(res.status, 503);
assert.equal(calls, 0);

// 上游限流不透传细节
globalThis.fetch = async () => new Response("secret detail", { status: 429 });
res = await worker.fetch(req("POST", "/v1/feedback", {
  kind: "bug", title: "标题", body: "正文内容足够长",
}), env);
assert.equal(res.status, 429);
assert.equal((await res.json()).error, "upstream_rate_limited");

globalThis.fetch = originalFetch;
console.log("feedback relay tests passed");