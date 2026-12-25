import assert from "node:assert/strict";
import handler from "./netlify/functions/api.mjs";

process.env.GITHUB_REPO = "example/repo";

const calls = [];
const originalFetch = globalThis.fetch;
globalThis.fetch = async (url) => {
  calls.push(String(url));
  if (String(url).endsWith("/feedback.sig")) return new Response("sig-body", { status: 200 });
  if (String(url).endsWith("/feedback.json")) {
    return new Response('{"relay_urls":["https://relay.example"]}', { status: 200 });
  }
  throw new Error("unexpected fetch " + url);
};

const origin = "https://emubox-feedback.netlify.app";

let res = await handler(new Request(`${origin}/v1/config/feedback.json`));
assert.equal(res.status, 200);
assert.equal(await res.text(), '{"relay_urls":["https://relay.example"]}');
assert.equal(calls.at(-1), "https://raw.githubusercontent.com/example/repo/main/feedback.json");

res = await handler(new Request(`${origin}/v1/config/feedback.sig`));
assert.equal(res.status, 200);
assert.equal(await res.text(), "sig-body");

res = await handler(new Request(`${origin}/v1/other`));
assert.equal(res.status, 404);
res = await handler(new Request(`${origin}/v1/config/feedback.json`, { method: "POST" }));
assert.equal(res.status, 405);

globalThis.fetch = async () => new Response("missing", { status: 404 });
res = await handler(new Request(`${origin}/v1/config/feedback.json`));
assert.equal(res.status, 502);

globalThis.fetch = originalFetch;
console.log("feedback config proxy tests passed");