const MODEL = "explainit-beta";
const WORKERS_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const MAX_BODY_BYTES = 16_384;
const MAX_PROMPT_BYTES = 6_000;
const MAX_RESPONSE_BYTES = 12_000;
const encoder = new TextEncoder();

interface Env {
  AI: Ai;
  QUOTAS: DurableObjectNamespace;
  BETA_TOKEN_HASHES?: string;
  ALLOWED_ORIGIN?: string;
  ENVIRONMENT?: string;
}

interface Message {
  role: "system" | "user" | "assistant";
  content: string;
}

interface ChatRequest {
  model: string;
  messages: Message[];
  stream: false;
  temperature: number;
  max_tokens: number;
  response_format: { type: "json_object" };
}

type Counter = { day: number; daily: number; minute: number; perMinute: number };
type GlobalCounter = { day: number; daily: number };

function json(value: unknown, status = 200, extra?: HeadersInit): Response {
  const headers = new Headers(extra);
  headers.set("Content-Type", "application/json; charset=utf-8");
  headers.set("Cache-Control", "no-store");
  headers.set("X-Content-Type-Options", "nosniff");
  return new Response(JSON.stringify(value), { status, headers });
}

function error(status: number, code: string, message: string, headers?: HeadersInit): Response {
  return json({ error: { code, message } }, status, headers);
}

export class QuotaGate {
  constructor(private readonly state: DurableObjectState) {}

  async fetch(request: Request): Promise<Response> {
    const body: unknown = await request.json();
    if (!isObject(body) || typeof body.hash !== "string" || !/^[0-9a-f]{64}$/.test(body.hash)) {
      return error(400, "invalid_request", "Invalid quota request.");
    }
    const hash = body.hash;
    const now = Date.now();
    const day = Math.floor(now / 86_400_000);
    const minute = Math.floor(now / 60_000);
    return this.state.storage.transaction(async (storage) => {
      const current = await storage.get<Counter>(`token:${hash}`);
      const total = await storage.get<GlobalCounter>("global");
      const token: Counter = {
        day,
        daily: current?.day === day ? current.daily : 0,
        minute,
        perMinute: current?.minute === minute ? current.perMinute : 0
      };
      const global: GlobalCounter = { day, daily: total?.day === day ? total.daily : 0 };
      if (token.perMinute >= 10) {
        return error(429, "rate_limit", "Per-token minute limit reached.",
          { "Retry-After": String(Math.ceil(((minute + 1) * 60_000 - now) / 1000)) });
      }
      if (token.daily >= 100 || global.daily >= 500) {
        return error(429, "quota_exhausted", "Daily request quota reached.",
          { "Retry-After": String(Math.ceil(((day + 1) * 86_400_000 - now) / 1000)) });
      }
      token.daily++;
      token.perMinute++;
      global.daily++;
      await storage.put({ [`token:${hash}`]: token, global });
      return json({ allowed: true });
    });
  }
}

function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

async function authenticate(header: string | null, secret: string | undefined): Promise<string | null> {
  let hashes: unknown;
  try {
    hashes = JSON.parse(secret ?? "");
  } catch {
    throw new Error("Invalid token configuration");
  }
  if (!Array.isArray(hashes) || hashes.length > 256
      || hashes.some((hash) => typeof hash !== "string" || !/^[0-9a-f]{64}$/.test(hash))) {
    throw new Error("Invalid token configuration");
  }
  const match = /^Bearer ([A-Za-z0-9_-]{43,128})$/i.exec(header ?? "");
  if (!match) return null;
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(match[1])));
  const hash = Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
  const actual = encoder.encode(hash);
  let valid = false;
  for (const candidate of hashes as string[]) {
    valid = crypto.subtle.timingSafeEqual(actual, encoder.encode(candidate)) || valid;
  }
  return valid ? hash : null;
}

async function readBody(request: Request): Promise<unknown> {
  const declared = request.headers.get("Content-Length");
  if (declared !== null && (!/^\d+$/.test(declared) || Number(declared) > MAX_BODY_BYTES)) {
    throw new RangeError();
  }
  if (!request.body) throw new SyntaxError();
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > MAX_BODY_BYTES) {
      await reader.cancel();
      throw new RangeError();
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return JSON.parse(new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes)) as unknown;
}

function parseChat(value: unknown): ChatRequest | null {
  if (!isObject(value) || Object.keys(value).some((key) =>
    !["model", "messages", "stream", "temperature", "max_tokens", "response_format"].includes(key))) return null;
  if (value.model !== MODEL || value.stream !== false || value.temperature !== 0
      || !Number.isInteger(value.max_tokens) || (value.max_tokens as number) < 1
      || (value.max_tokens as number) > 768 || !isObject(value.response_format)
      || value.response_format.type !== "json_object" || Object.keys(value.response_format).length !== 1
      || !Array.isArray(value.messages) || value.messages.length < 1 || value.messages.length > 16) return null;
  const messages: Message[] = [];
  let bytes = 0;
  for (const entry of value.messages) {
    if (!isObject(entry) || Object.keys(entry).some((key) => key !== "role" && key !== "content")
        || (entry.role !== "system" && entry.role !== "user" && entry.role !== "assistant")
        || typeof entry.content !== "string" || entry.content.trim().length === 0) return null;
    bytes += encoder.encode(entry.content).byteLength + 128;
    messages.push({ role: entry.role, content: entry.content });
  }
  if (bytes > MAX_PROMPT_BYTES) return null;
  return { model: MODEL, messages, stream: false, temperature: 0,
    max_tokens: value.max_tokens as number, response_format: { type: "json_object" } };
}

function allowedOrigin(env: Env): string | null {
  if (!env.ALLOWED_ORIGIN) return null;
  try {
    const origin = new URL(env.ALLOWED_ORIGIN);
    const local = env.ENVIRONMENT === "development" && origin.protocol === "http:"
      && (origin.hostname === "localhost" || origin.hostname === "127.0.0.1");
    if ((origin.protocol === "https:" || local) && origin.origin === env.ALLOWED_ORIGIN
        && !origin.username && !origin.password) return origin.origin;
  } catch {
    return null;
  }
  return null;
}

async function handle(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);
  if (url.pathname === "/health" && request.method === "GET") return json({ status: "ok" });
  if (url.pathname !== "/v1/chat/completions") return error(404, "not_found", "Not found.");
  if (request.method !== "POST") return error(405, "method_not_allowed", "POST required.", { Allow: "POST" });
  let hash: string | null;
  try {
    hash = await authenticate(request.headers.get("Authorization"), env.BETA_TOKEN_HASHES);
  } catch {
    return error(503, "service_unavailable", "Service authentication is not configured.");
  }
  if (!hash) return error(401, "invalid_api_key", "Invalid beta access token.",
    { "WWW-Authenticate": "Bearer" });
  if (!/^application\/json(?:\s*;|$)/i.test(request.headers.get("Content-Type") ?? "")) {
    return error(415, "invalid_request", "Content-Type must be application/json.");
  }
  let body: unknown;
  try {
    body = await readBody(request);
  } catch (reason) {
    return reason instanceof RangeError
      ? error(413, "request_too_large", "Request exceeds the size limit.")
      : error(400, "invalid_request", "Invalid JSON request.");
  }
  const input = parseChat(body);
  if (!input) return error(400, "invalid_request", "Invalid or unsupported chat request.");
  try {
    const quota = await env.QUOTAS.get(env.QUOTAS.idFromName("global"))
      .fetch("https://quota.internal/consume", { method: "POST", body: JSON.stringify({ hash }) });
    if (quota.status === 429) return new Response(quota.body, quota);
    if (!quota.ok) return error(503, "service_unavailable", "Quota service unavailable.");
  } catch {
    return error(503, "service_unavailable", "Quota service unavailable.");
  }
  try {
    const result: unknown = await env.AI.run(WORKERS_MODEL, {
      messages: input.messages,
      max_tokens: input.max_tokens,
      temperature: input.temperature,
      response_format: input.response_format
    });
    if (!isObject(result)) throw new Error("Invalid AI result");
    const response = result.response;
    const content = typeof response === "string" ? response : JSON.stringify(response);
    if (typeof content !== "string" || encoder.encode(content).byteLength > MAX_RESPONSE_BYTES
        || !isObject(JSON.parse(content))) throw new Error("Invalid AI result");
    const usage = result.usage;
    const exhausted = isObject(usage) && typeof usage.completion_tokens === "number"
      && usage.completion_tokens >= input.max_tokens;
    return json({
      id: `chatcmpl-${crypto.randomUUID()}`, object: "chat.completion",
      created: Math.floor(Date.now() / 1000), model: MODEL,
      choices: [{ index: 0, message: { role: "assistant", content }, finish_reason: exhausted ? "length" : "stop" }]
    });
  } catch {
    return error(502, "inference_unavailable", "Cloud inference is unavailable.");
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (env.ENVIRONMENT !== "development" && new URL(request.url).protocol !== "https:") {
      return error(400, "https_required", "HTTPS is required.");
    }
    const origin = request.headers.get("Origin");
    const allowed = allowedOrigin(env);
    if (origin && origin !== allowed) return error(403, "origin_not_allowed", "Origin not allowed.");
    let response: Response;
    if (request.method === "OPTIONS") {
      const headers = request.headers.get("Access-Control-Request-Headers")?.toLowerCase().split(",")
        .map((value) => value.trim()).filter(Boolean) ?? [];
      if (!origin || new URL(request.url).pathname !== "/v1/chat/completions"
          || request.headers.get("Access-Control-Request-Method") !== "POST"
          || headers.some((value) => value !== "authorization" && value !== "content-type")) {
        return error(403, "origin_not_allowed", "Preflight not allowed.");
      }
      response = new Response(null, { status: 204, headers: {
        "Access-Control-Allow-Methods": "POST",
        "Access-Control-Allow-Headers": "Authorization, Content-Type",
        "Access-Control-Max-Age": "600"
      } });
    } else {
      response = await handle(request, env);
    }
    if (origin && origin === allowed) response.headers.set("Access-Control-Allow-Origin", origin);
    response.headers.append("Vary", "Origin");
    return response;
  }
} satisfies ExportedHandler<Env>;
