// EmuBox 中性只读入口：代理仓库根目录的反馈中继配置与 Ed25519 签名。
// 响应里不返回 GitHub 仓库地址；客户端验签失败时回退安装包内置配置。

const FILES = {
  "/v1/config/feedback.json": { path: "feedback.json", type: "application/json; charset=utf-8" },
  "/v1/config/feedback.sig": { path: "feedback.sig", type: "text/plain; charset=utf-8" },
};

export const config = {
  path: [
    "/v1/config/feedback.json",
    "/v1/config/feedback.sig",
  ],
};

export default async function handler(request) {
  if (request.method !== "GET") return json({ ok: false, error: "method_not_allowed" }, 405, { Allow: "GET" });
  const url = new URL(request.url);
  if (FILES[url.pathname]) return proxyFile(url.pathname);
  return json({ ok: false, error: "not_found" }, 404);
}

async function proxyFile(pathname) {
  const file = FILES[pathname];
  const repo = (process.env.GITHUB_REPO || "mihsian77/Emubox").trim();
  const branch = (process.env.GITHUB_BRANCH || "main").trim();
  if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repo) || !/^[A-Za-z0-9_.-]+$/.test(branch)) {
    return json({ ok: false, error: "service_not_configured" }, 503);
  }
  let upstream;
  try {
    upstream = await fetch(`https://raw.githubusercontent.com/${repo}/${branch}/${file.path}`, {
      headers: { "User-Agent": "EmuBox-Feedback-Proxy" },
    });
  } catch {
    return json({ ok: false, error: "upstream_unreachable" }, 503);
  }
  if (!upstream.ok) return json({ ok: false, error: "upstream_error" }, 502);
  return new Response(await upstream.text(), {
    status: 200,
    headers: {
      "Content-Type": file.type,
      "Cache-Control": "public, max-age=300",
    },
  });
}

function json(value, status = 200, headers = {}) {
  return new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...headers },
  });
}