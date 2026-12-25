// EmuBox 匿名反馈中继：Netlify Functions 入口，复用 worker.js 的校验和 GitHub 提交逻辑。
// 需要在 Netlify 站点环境变量中配置 GITHUB_TOKEN（仅 EmuBox Issues 写权限）；不记录请求来源。

import worker from "../../worker.js";

export const config = {
  path: "/v1/feedback",
};

const localLimiter = createRateLimiter(5, 60_000);

export default async function handler(request) {
  const headers = new Headers(request.headers);
  if (!headers.has("CF-Connecting-IP")) {
    const forwarded = (headers.get("x-forwarded-for") || "").split(",")[0].trim();
    const clientIp = headers.get("x-nf-client-connection-ip") || forwarded || "unknown";
    headers.set("CF-Connecting-IP", clientIp);
  }
  const env = {
    GITHUB_TOKEN: process.env.GITHUB_TOKEN || "",
    GITHUB_REPO: process.env.GITHUB_REPO || "mihsian77/Emubox",
    FEEDBACK_RATE_LIMITER: localLimiter,
  };
  return worker.fetch(new Request(request, { headers }), env);
}

/** 单实例内存限流；Netlify 多实例下是尽力而为，不能替代平台侧限流或 GitHub 凭据最小权限。 */
export function createRateLimiter(limit = 5, windowMs = 60_000) {
  const buckets = new Map();
  return {
    async limit({ key }) {
      const now = Date.now();
      const start = now - (now % windowMs);
      if (buckets.size > 2000) {
        for (const [bucketKey, bucket] of buckets) {
          if (bucket.start !== start) buckets.delete(bucketKey);
        }
      }
      const current = buckets.get(key);
      if (!current || current.start !== start) {
        buckets.set(key, { start, count: 1 });
        return { success: true };
      }
      current.count += 1;
      return { success: current.count <= limit };
    },
  };
}