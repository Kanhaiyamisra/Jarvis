import { createRequire } from "node:module";
import { pathToFileURL } from "node:url";

const require = createRequire(import.meta.url);

// Resolve bundled dependencies via NODE_PATH (on Android: filesDir/pi-agent/node_modules)
// without modifying Pi core or duplicating node_modules under pi-extensions/.
function loadOptional(id) {
  try {
    return require(id);
  } catch {
    return null;
  }
}

function loadRequired(id) {
  const mod = loadOptional(id);
  if (!mod) {
    throw new Error(
      `Missing dependency "${id}". Ensure NODE_PATH points to extracted pi-agent/node_modules.`
    );
  }
  return mod;
}

const typebox = loadOptional("typebox");
const Type = typebox?.Type ?? null;

let _cachedHtmlDeps = null;
function getHtmlDeps() {
  if (_cachedHtmlDeps) return _cachedHtmlDeps;
  const linkedom = loadRequired("linkedom");
  const readability = loadRequired("@mozilla/readability");
  const TurndownMod = loadRequired("turndown");
  const TurndownService = TurndownMod.default ?? TurndownMod;
  const gfmMod = loadRequired("turndown-plugin-gfm");
  const gfmPlugin = gfmMod.gfm ?? gfmMod.default?.gfm;
  _cachedHtmlDeps = {
    parseHTML: linkedom.parseHTML,
    Readability: readability.Readability,
    TurndownService,
    gfmPlugin,
  };
  return _cachedHtmlDeps;
}

export const BOT_CHALLENGE_MARKERS = Object.freeze([
  "anomaly-modal",
  "bots use duckduckgo",
  "select all squares containing",
  "captcha",
  "cf-challenge",
  "challenge-platform",
  "turnstile",
  "verify you are human",
  "unusual traffic from your computer",
  "automated requests",
  "robot check",
  "ddg-challenge",
  "sorry, we need to verify",
]);

export const DEFAULT_SEARXNG_INSTANCES = Object.freeze([
  "https://searx.be",
  "https://search.sapti.me",
  "https://paulgo.io",
  "https://priv.au",
  "https://searxng.site",
]);

const DEFAULT_USER_AGENT =
  "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36 JarvisAndroid/1.0";

const MAX_REDIRECTS = 5;
const DEFAULT_MAX_CHARS = 8000;
const HARD_MAX_CHARS = 50000;

/**
 * Checks whether web search/fetch is disabled by Jarvis runtime policy.
 */
export function isWebDisabled(env = process.env) {
  if (!env) return false;
  return env.JARVIS_OFFLINE_ONLY === "1" || env.JARVIS_WEB_SEARCH_ENABLED === "0";
}

function disabledReason(env = process.env) {
  if (env?.JARVIS_OFFLINE_ONLY === "1") {
    return "Web access is disabled because Offline-Only mode is enabled.";
  }
  return "Web search & fetch are disabled in Jarvis settings.";
}

/**
 * Detects anti-bot/CAPTCHA interstitial pages so cascades fail over immediately without looping.
 */
export function hasBotChallenge(htmlOrText) {
  if (!htmlOrText || typeof htmlOrText !== "string") return false;
  const lower = htmlOrText.toLowerCase();
  return BOT_CHALLENGE_MARKERS.some((marker) => lower.includes(marker));
}

function parseIpv4ToInt(hostname) {
  // Reject empty or non-numeric labels; also normalize single-int, 2/3-part, octal, and hex forms.
  if (!hostname || hostname.includes(":")) return null;
  const parts = hostname.split(".");
  if (parts.length < 1 || parts.length > 4) return null;

  const values = [];
  for (const part of parts) {
    if (!part) return null;
    if (/^0x[0-9a-f]+$/i.test(part)) {
      values.push(parseInt(part, 16));
    } else if (/^0[0-7]+$/.test(part)) {
      values.push(parseInt(part, 8));
    } else if (/^\d+$/.test(part)) {
      values.push(parseInt(part, 10));
    } else {
      return null;
    }
  }

  for (const v of values) {
    if (!Number.isFinite(v) || v < 0) return null;
  }

  if (values.length === 1) {
    return values[0] <= 0xffffffff ? values[0] >>> 0 : null;
  }
  if (values.length === 2) {
    if (values[0] > 0xff || values[1] > 0xffffff) return null;
    return (((values[0] << 24) >>> 0) + values[1]) >>> 0;
  }
  if (values.length === 3) {
    if (values[0] > 0xff || values[1] > 0xff || values[2] > 0xffff) return null;
    return (
      (((values[0] << 24) >>> 0) + ((values[1] << 16) >>> 0) + values[2]) >>> 0
    );
  }
  if (values.some((v) => v > 0xff)) return null;
  return (
    (((values[0] << 24) >>> 0) +
      ((values[1] << 16) >>> 0) +
      ((values[2] << 8) >>> 0) +
      values[3]) >>>
    0
  );
}

function isBlockedIpv4Int(ip) {
  const inCidr = (base, prefixBits) => {
    const mask = prefixBits === 0 ? 0 : (0xffffffff << (32 - prefixBits)) >>> 0;
    return ((ip & mask) >>> 0) === ((base & mask) >>> 0);
  };
  return (
    inCidr(0x00000000, 8) || // 0.0.0.0/8 ("this host")
    inCidr(0x0a000000, 8) || // 10.0.0.0/8 (RFC1918)
    inCidr(0x64400000, 10) || // 100.64.0.0/10 (CGNAT)
    inCidr(0x7f000000, 8) || // 127.0.0.0/8 (loopback)
    inCidr(0xa9fe0000, 16) || // 169.254.0.0/16 (link-local / cloud metadata)
    inCidr(0xac100000, 12) || // 172.16.0.0/12 (RFC1918)
    inCidr(0xc0a80000, 16) || // 192.168.0.0/16 (RFC1918)
    inCidr(0xe0000000, 4) || // 224.0.0.0/4 (multicast)
    inCidr(0xf0000000, 4) // 240.0.0.0/4 (reserved)
  );
}

function expandIpv6(host) {
  let addr = host.toLowerCase();
  // Handle IPv4-mapped suffix like ::ffff:127.0.0.1
  const lastColon = addr.lastIndexOf(":");
  if (lastColon !== -1 && addr.slice(lastColon + 1).includes(".")) {
    const ipv4 = parseIpv4ToInt(addr.slice(lastColon + 1));
    if (ipv4 === null) return null;
    const hi = ((ipv4 >>> 16) & 0xffff).toString(16);
    const lo = (ipv4 & 0xffff).toString(16);
    addr = `${addr.slice(0, lastColon)}:${hi}:${lo}`;
  }

  const dblParts = addr.split("::");
  if (dblParts.length > 2) return null;
  const left = dblParts[0] ? dblParts[0].split(":").filter(Boolean) : [];
  const right =
    dblParts.length === 2 && dblParts[1]
      ? dblParts[1].split(":").filter(Boolean)
      : [];

  let groups;
  if (dblParts.length === 2) {
    const missing = 8 - (left.length + right.length);
    if (missing < 0) return null;
    groups = [...left, ...Array(missing).fill("0"), ...right];
  } else {
    if (left.length !== 8) return null;
    groups = left;
  }

  const parsed = [];
  for (const g of groups) {
    if (!/^[0-9a-f]{1,4}$/.test(g)) return null;
    parsed.push(parseInt(g, 16));
  }
  return parsed;
}

function isBlockedIpv6Groups(g) {
  // :: (unspecified)
  if (g.every((x) => x === 0)) return true;
  // ::1 (loopback)
  if (g.slice(0, 7).every((x) => x === 0) && g[7] === 1) return true;
  // fc00::/7 (unique local)
  if ((g[0] & 0xfe00) === 0xfc00) return true;
  // fe80::/10 (link-local)
  if ((g[0] & 0xffc0) === 0xfe80) return true;
  // ff00::/8 (multicast)
  if ((g[0] & 0xff00) === 0xff00) return true;
  // ::ffff:0:0/96 (IPv4-mapped IPv6)
  if (
    g[0] === 0 &&
    g[1] === 0 &&
    g[2] === 0 &&
    g[3] === 0 &&
    g[4] === 0 &&
    g[5] === 0xffff
  ) {
    const ipv4 = (((g[6] << 16) >>> 0) + g[7]) >>> 0;
    return isBlockedIpv4Int(ipv4);
  }
  return false;
}

/**
 * Strict SSRF URL guard for web_fetch.
 * Blocks non-HTTP(S) schemes, loopback, RFC1918 private nets, link-local/metadata,
 * CGNAT, IPv6 private/link-local/loopback/mapped-private, and .local/.internal hostnames.
 */
export function isSsrfBlockedUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== "string") return true;
  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch {
    return true;
  }

  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    return true;
  }

  let hostname = parsed.hostname.toLowerCase();
  if (hostname.endsWith(".")) {
    hostname = hostname.slice(0, -1);
  }
  if (!hostname) return true;

  if (
    hostname === "localhost" ||
    hostname.endsWith(".localhost") ||
    hostname.endsWith(".local") ||
    hostname.endsWith(".internal") ||
    hostname === "metadata" ||
    hostname === "metadata.google.internal" ||
    hostname === "instance-data"
  ) {
    return true;
  }

  // Strip IPv6 brackets if present
  if (hostname.startsWith("[") && hostname.endsWith("]")) {
    const inner = hostname.slice(1, -1);
    const groups = expandIpv6(inner);
    if (!groups) return true;
    return isBlockedIpv6Groups(groups);
  }

  if (hostname.includes(":")) {
    const groups = expandIpv6(hostname);
    if (!groups) return true;
    return isBlockedIpv6Groups(groups);
  }

  const ipv4 = parseIpv4ToInt(hostname);
  if (ipv4 !== null) {
    return isBlockedIpv4Int(ipv4);
  }

  return false;
}

/**
 * Converts raw HTML to clean, compact GFM Markdown with Readability extraction and pagination.
 */
export function htmlToCompactMarkdown(
  html,
  { url = "https://example.com", offset = 0, maxChars = DEFAULT_MAX_CHARS } = {}
) {
  const safeOffset = Math.max(0, Number.isFinite(Number(offset)) ? Math.floor(Number(offset)) : 0);
  const safeMax = Math.max(
    1,
    Math.min(
      HARD_MAX_CHARS,
      Number.isFinite(Number(maxChars)) ? Math.floor(Number(maxChars)) : DEFAULT_MAX_CHARS
    )
  );

  const { parseHTML, Readability, TurndownService, gfmPlugin } = getHtmlDeps();
  const rawHtml = typeof html === "string" ? html : "";
  const { document } = parseHTML(rawHtml);

  // Strip noise before Readability and fallback extraction.
  const noiseSelectors = [
    "script",
    "style",
    "noscript",
    "iframe",
    "object",
    "embed",
    "svg",
    "canvas",
    "template",
    "nav",
    "footer",
    "aside",
    "form",
    "[role='navigation']",
    "[aria-hidden='true']",
  ];
  for (const selector of noiseSelectors) {
    for (const el of document.querySelectorAll(selector)) {
      el.remove();
    }
  }

  let title = (document.title || "").trim();
  let contentHtml = "";

  try {
    const clone = document.cloneNode(true);
    // Ensure baseURI hints work safely if supported
    if (clone && typeof Readability === "function") {
      const reader = new Readability(clone, { charThreshold: 80 });
      const article = reader.parse();
      if (article && article.content && article.textContent?.trim().length >= 40) {
        title = (article.title || title).trim();
        contentHtml = article.content;
      }
    }
  } catch {
    // Fall back cleanly to semantic container HTML below.
  }

  if (!contentHtml) {
    const mainEl =
      document.querySelector("article") ||
      document.querySelector("main") ||
      document.querySelector("[role='main']") ||
      document.body ||
      document.documentElement;
    contentHtml = mainEl?.innerHTML || "";
  }

  const turndown = new TurndownService({
    headingStyle: "atx",
    codeBlockStyle: "fenced",
    bulletListMarker: "-",
    emDelimiter: "_",
  });
  turndown.remove(["script", "style", "noscript", "nav", "footer", "aside", "form", "svg"]);
  if (typeof gfmPlugin === "function") {
    turndown.use(gfmPlugin);
  }

  let markdown = "";
  try {
    markdown = turndown.turndown(contentHtml);
  } catch {
    markdown = (document.body?.textContent || "").trim();
  }

  // Normalize whitespace & drop trailing spaces on lines.
  markdown = markdown
    .replace(/\r\n/g, "\n")
    .replace(/[ \t]+\n/g, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();

  if (title && !markdown.startsWith(`# ${title}`)) {
    const header = `# ${title}\n\n`;
    if (!markdown.toLowerCase().startsWith("# ")) {
      markdown = `${header}${markdown}`.trim();
    }
  }

  const totalChars = markdown.length;
  const sliced = markdown.slice(safeOffset, safeOffset + safeMax);
  const hasMore = safeOffset + safeMax < totalChars;

  return {
    url,
    title,
    markdown: sliced,
    totalChars,
    offset: safeOffset,
    returnedChars: sliced.length,
    hasMore,
    nextOffset: hasMore ? safeOffset + sliced.length : null,
  };
}

async function fetchWithTimeout(fetchImpl, url, options = {}, timeoutMs = 8000) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetchImpl(url, {
      ...options,
      signal: options.signal ?? controller.signal,
    });
  } finally {
    clearTimeout(timer);
  }
}

function decodeDdgUrl(rawHref) {
  if (!rawHref) return "";
  try {
    if (rawHref.startsWith("//")) rawHref = `https:${rawHref}`;
    const u = new URL(rawHref, "https://html.duckduckgo.com");
    const uddg = u.searchParams.get("uddg");
    if (uddg) return uddg;
    if (u.protocol === "http:" || u.protocol === "https:") return u.toString();
  } catch {
    return "";
  }
  return "";
}

function dedupeResults(items, maxResults) {
  const seen = new Set();
  const out = [];
  for (const item of items) {
    const url = (item.url || "").trim();
    if (!url || seen.has(url)) continue;
    seen.add(url);
    out.push({
      title: (item.title || url).trim(),
      url,
      snippet: (item.snippet || "").replace(/\s+/g, " ").trim().slice(0, 320),
      source: item.source || "web",
    });
    if (out.length >= maxResults) break;
  }
  return out;
}

/**
 * Stage 1: DuckDuckGo HTML endpoint parsed via linkedom with explicit bot-challenge detection.
 */
export async function searchDuckDuckGo(
  query,
  maxResults = 6,
  fetchImpl = globalThis.fetch,
  timeoutMs = 8000
) {
  const url = `https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`;
  const res = await fetchWithTimeout(
    fetchImpl,
    url,
    {
      headers: {
        "User-Agent": DEFAULT_USER_AGENT,
        Accept: "text/html,application/xhtml+xml",
        "Accept-Language": "en-US,en;q=0.9",
      },
    },
    timeoutMs
  );

  if (res.status === 202 || res.status === 403 || res.status === 429) {
    return { results: [], botChallenge: true, status: res.status };
  }
  if (!res.ok) {
    throw new Error(`DuckDuckGo HTTP ${res.status}`);
  }

  const html = await res.text();
  if (hasBotChallenge(html)) {
    return { results: [], botChallenge: true, status: res.status };
  }

  const { parseHTML } = getHtmlDeps();
  const { document } = parseHTML(html);
  const rawResults = [];
  for (const block of document.querySelectorAll(".result")) {
    const link = block.querySelector(".result__a") || block.querySelector("a.result__url");
    if (!link) continue;
    const href = decodeDdgUrl(link.getAttribute("href") || "");
    if (!href) continue;
    const title = (link.textContent || "").trim();
    const snippetEl = block.querySelector(".result__snippet");
    const snippet = (snippetEl?.textContent || "").trim();
    rawResults.push({ title, url: href, snippet, source: "duckduckgo" });
    if (rawResults.length >= maxResults) break;
  }

  return {
    results: dedupeResults(rawResults, maxResults),
    botChallenge: false,
    status: res.status,
  };
}

/**
 * Stage 2: Rotating public SearXNG JSON instances (+ optional user JARVIS_CUSTOM_SEARXNG_URL first).
 */
export async function searchSearxng(
  query,
  maxResults = 6,
  {
    fetchImpl = globalThis.fetch,
    env = process.env,
    instances = DEFAULT_SEARXNG_INSTANCES,
    timeoutMs = 7000,
  } = {}
) {
  const candidates = [];
  const custom = (env?.JARVIS_CUSTOM_SEARXNG_URL || "").trim().replace(/\/+$/, "");
  if (custom) {
    try {
      const parsed = new URL(custom);
      if (parsed.protocol === "http:" || parsed.protocol === "https:") {
        candidates.push(custom);
      }
    } catch {
      // Ignore malformed custom URL
    }
  }
  for (const base of instances) {
    const clean = String(base).trim().replace(/\/+$/, "");
    if (clean && !candidates.includes(clean)) candidates.push(clean);
  }

  const errors = [];
  for (const base of candidates) {
    const endpoint = `${base}/search?q=${encodeURIComponent(query)}&format=json&language=en`;
    try {
      const res = await fetchWithTimeout(
        fetchImpl,
        endpoint,
        {
          headers: {
            "User-Agent": DEFAULT_USER_AGENT,
            Accept: "application/json",
          },
        },
        timeoutMs
      );
      if (!res.ok) {
        errors.push(`${base}: HTTP ${res.status}`);
        continue;
      }
      const data = await res.json();
      const rows = Array.isArray(data?.results) ? data.results : [];
      const mapped = rows
        .filter((r) => r && r.url && (r.title || r.content))
        .map((r) => ({
          title: String(r.title || r.url),
          url: String(r.url),
          snippet: String(r.content || ""),
          source: `searxng:${new URL(base).hostname}`,
        }));
      const deduped = dedupeResults(mapped, maxResults);
      if (deduped.length > 0) {
        return { results: deduped, instance: base, errors };
      }
    } catch (err) {
      errors.push(`${base}: ${err?.message || String(err)}`);
    }
  }

  return { results: [], instance: null, errors };
}

function stripTags(str) {
  return String(str || "")
    .replace(/<[^>]+>/g, " ")
    .replace(/&quot;/g, '"')
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&#39;/g, "'")
    .replace(/\s+/g, " ")
    .trim();
}

function extractXmlTag(block, tag) {
  const match = block.match(new RegExp(`<${tag}[^>]*>([\\s\\S]*?)</${tag}>`, "i"));
  return match ? stripTags(match[1]) : "";
}

/**
 * Stage 3: Zero-CAPTCHA direct public APIs (Wikipedia, GitHub, StackExchange, arXiv, MDN, npm, PyPI).
 */
export async function searchDirectApis(
  query,
  maxResults = 6,
  fetchImpl = globalThis.fetch,
  timeoutMs = 7000
) {
  const q = encodeURIComponent(query);
  const perSource = Math.max(2, Math.min(4, maxResults));
  const headers = { "User-Agent": DEFAULT_USER_AGENT, Accept: "application/json" };

  const tasks = [
    // Wikipedia REST / Action API
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${q}&format=json&utf8=1&srlimit=${perSource}`,
        { headers },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      return (data?.query?.search || []).map((item) => ({
        title: item.title,
        url: `https://en.wikipedia.org/wiki/${encodeURIComponent(String(item.title).replace(/ /g, "_"))}`,
        snippet: stripTags(item.snippet),
        source: "wikipedia",
      }));
    },
    // GitHub REST repositories search
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://api.github.com/search/repositories?q=${q}&per_page=${perSource}`,
        { headers: { ...headers, Accept: "application/vnd.github+json" } },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      return (data?.items || []).map((repo) => ({
        title: repo.full_name,
        url: repo.html_url,
        snippet: `${repo.description || "GitHub repository"} (★${repo.stargazers_count ?? 0})`,
        source: "github",
      }));
    },
    // StackExchange search API
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://api.stackexchange.com/2.3/search/excerpts?order=desc&sort=relevance&site=stackoverflow&q=${q}&pagesize=${perSource}`,
        { headers },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      return (data?.items || []).map((item) => ({
        title: stripTags(item.title),
        url: item.question_id
          ? `https://stackoverflow.com/questions/${item.question_id}`
          : "https://stackoverflow.com/",
        snippet: stripTags(item.excerpt || item.body || ""),
        source: "stackoverflow",
      }));
    },
    // arXiv Atom API
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://export.arxiv.org/api/query?search_query=all:${q}&max_results=${perSource}`,
        { headers: { "User-Agent": DEFAULT_USER_AGENT, Accept: "application/atom+xml,text/xml" } },
        timeoutMs
      );
      if (!res.ok) return [];
      const xml = await res.text();
      const entries = xml.split(/<entry>/i).slice(1);
      return entries.map((entry) => ({
        title: extractXmlTag(entry, "title"),
        url: extractXmlTag(entry, "id"),
        snippet: extractXmlTag(entry, "summary").slice(0, 280),
        source: "arxiv",
      }));
    },
    // MDN Search API
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://developer.mozilla.org/api/v1/search?q=${q}&size=${perSource}`,
        { headers },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      return (data?.documents || []).map((doc) => ({
        title: doc.title,
        url: `https://developer.mozilla.org${doc.mdn_url || ""}`,
        snippet: stripTags(doc.summary || ""),
        source: "mdn",
      }));
    },
    // npm registry search
    async () => {
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://registry.npmjs.org/-/v1/search?text=${q}&size=${perSource}`,
        { headers },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      return (data?.objects || []).map((obj) => ({
        title: `${obj.package?.name}@${obj.package?.version || ""}`,
        url: obj.package?.links?.npm || `https://www.npmjs.com/package/${encodeURIComponent(obj.package?.name || "")}`,
        snippet: obj.package?.description || "npm package",
        source: "npm",
      }));
    },
    // PyPI JSON lookup (slugified candidate package name)
    async () => {
      const slug = query
        .toLowerCase()
        .replace(/\b(pypi|python|package|pip|install)\b/g, " ")
        .trim()
        .split(/\s+/)[0]
        ?.replace(/[^a-z0-9._-]/g, "");
      if (!slug || slug.length < 2) return [];
      const res = await fetchWithTimeout(
        fetchImpl,
        `https://pypi.org/pypi/${encodeURIComponent(slug)}/json`,
        { headers },
        timeoutMs
      );
      if (!res.ok) return [];
      const data = await res.json();
      const info = data?.info;
      if (!info?.name) return [];
      return [
        {
          title: `${info.name} ${info.version || ""} (PyPI)`,
          url: info.package_url || `https://pypi.org/project/${encodeURIComponent(info.name)}/`,
          snippet: info.summary || "Python package on PyPI",
          source: "pypi",
        },
      ];
    },
  ];

  const settled = await Promise.allSettled(tasks.map((fn) => fn()));
  const combined = [];
  for (const s of settled) {
    if (s.status === "fulfilled" && Array.isArray(s.value)) {
      combined.push(...s.value);
    }
  }
  return dedupeResults(combined, maxResults);
}

/**
 * 3-stage zero-API-key web search cascade:
 * 1) DuckDuckGo HTML (with bot-challenge detection, never loops)
 * 2) Rotating public SearXNG JSON (+ custom JARVIS_CUSTOM_SEARXNG_URL first)
 * 3) Direct zero-CAPTCHA APIs (Wikipedia, GitHub, StackExchange, arXiv, MDN, npm, PyPI)
 */
export async function searchCascade(
  query,
  {
    maxResults = 6,
    fetchImpl = globalThis.fetch,
    env = process.env,
    searxngInstances = DEFAULT_SEARXNG_INSTANCES,
    timeoutMs = 8000,
  } = {}
) {
  if (isWebDisabled(env)) {
    return {
      disabled: true,
      reason: disabledReason(env),
      stage: "disabled",
      results: [],
      diagnostics: ["Blocked by Jarvis Offline/Web-Search policy."],
    };
  }

  const trimmed = String(query || "").trim();
  if (!trimmed) {
    return {
      disabled: false,
      stage: "invalid",
      results: [],
      diagnostics: ["Query must not be empty."],
    };
  }

  const safeLimit = Math.max(1, Math.min(20, Math.floor(Number(maxResults) || 6)));
  const diagnostics = [];

  // Stage 1: DuckDuckGo HTML
  try {
    const ddg = await searchDuckDuckGo(trimmed, safeLimit, fetchImpl, timeoutMs);
    if (ddg.botChallenge) {
      diagnostics.push("Stage 1 (DuckDuckGo): bot challenge detected; failing over.");
    } else if (ddg.results.length > 0) {
      return {
        disabled: false,
        stage: "duckduckgo",
        results: ddg.results,
        diagnostics,
      };
    } else {
      diagnostics.push("Stage 1 (DuckDuckGo): no results.");
    }
  } catch (err) {
    diagnostics.push(`Stage 1 (DuckDuckGo): ${err?.message || String(err)}`);
  }

  // Stage 2: SearXNG JSON
  try {
    const sx = await searchSearxng(trimmed, safeLimit, {
      fetchImpl,
      env,
      instances: searxngInstances,
      timeoutMs,
    });
    if (sx.results.length > 0) {
      return {
        disabled: false,
        stage: "searxng",
        instance: sx.instance,
        results: sx.results,
        diagnostics,
      };
    }
    diagnostics.push(
      `Stage 2 (SearXNG): no results (${sx.errors.slice(0, 3).join("; ")})`
    );
  } catch (err) {
    diagnostics.push(`Stage 2 (SearXNG): ${err?.message || String(err)}`);
  }

  // Stage 3: Direct APIs
  try {
    const apiResults = await searchDirectApis(trimmed, safeLimit, fetchImpl, timeoutMs);
    if (apiResults.length > 0) {
      return {
        disabled: false,
        stage: "direct-apis",
        results: apiResults,
        diagnostics,
      };
    }
    diagnostics.push("Stage 3 (Direct APIs): no results.");
  } catch (err) {
    diagnostics.push(`Stage 3 (Direct APIs): ${err?.message || String(err)}`);
  }

  return {
    disabled: false,
    stage: "exhausted",
    results: [],
    diagnostics,
  };
}

/**
 * Fetches a public HTTP(S) URL with SSRF guard on initial & redirect targets,
 * returning Readability-cleaned GFM Markdown sliced by offset + maxChars.
 */
export async function fetchReadableMarkdown(
  rawUrl,
  {
    maxChars = DEFAULT_MAX_CHARS,
    offset = 0,
    fetchImpl = globalThis.fetch,
    env = process.env,
    timeoutMs = 12000,
  } = {}
) {
  if (isWebDisabled(env)) {
    return {
      disabled: true,
      blocked: false,
      reason: disabledReason(env),
      url: String(rawUrl || ""),
      title: "",
      markdown: "",
      totalChars: 0,
      offset: 0,
      returnedChars: 0,
      hasMore: false,
      nextOffset: null,
    };
  }

  let currentUrl = String(rawUrl || "").trim();
  if (isSsrfBlockedUrl(currentUrl)) {
    return {
      disabled: false,
      blocked: true,
      reason: `Blocked unsafe or non-public URL by SSRF guard: ${currentUrl}`,
      url: currentUrl,
      title: "",
      markdown: "",
      totalChars: 0,
      offset: 0,
      returnedChars: 0,
      hasMore: false,
      nextOffset: null,
    };
  }

  let res = null;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    res = await fetchWithTimeout(
      fetchImpl,
      currentUrl,
      {
        redirect: "manual",
        headers: {
          "User-Agent": DEFAULT_USER_AGENT,
          Accept: "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.8",
          "Accept-Language": "en-US,en;q=0.9",
        },
      },
      timeoutMs
    );

    if (res.status >= 300 && res.status < 400) {
      const location = res.headers?.get?.("location");
      if (!location) break;
      const nextUrl = new URL(location, currentUrl).toString();
      if (isSsrfBlockedUrl(nextUrl)) {
        return {
          disabled: false,
          blocked: true,
          reason: `Blocked redirect target by SSRF guard: ${nextUrl}`,
          url: nextUrl,
          title: "",
          markdown: "",
          totalChars: 0,
          offset: 0,
          returnedChars: 0,
          hasMore: false,
          nextOffset: null,
        };
      }
      currentUrl = nextUrl;
      if (hop === MAX_REDIRECTS) {
        throw new Error(`Too many redirects while fetching ${rawUrl}`);
      }
      continue;
    }
    break;
  }

  if (!res || !res.ok) {
    throw new Error(`HTTP ${res?.status ?? 0} while fetching ${currentUrl}`);
  }

  const contentType = (res.headers?.get?.("content-type") || "").toLowerCase();
  const body = await res.text();

  if (contentType.includes("html") || /^\s*<!doctype html|<html/i.test(body)) {
    const parsed = htmlToCompactMarkdown(body, { url: currentUrl, offset, maxChars });
    return { disabled: false, blocked: false, ...parsed };
  }

  const safeOffset = Math.max(0, Number.isFinite(Number(offset)) ? Math.floor(Number(offset)) : 0);
  const safeMax = Math.max(
    1,
    Math.min(
      HARD_MAX_CHARS,
      Number.isFinite(Number(maxChars)) ? Math.floor(Number(maxChars)) : DEFAULT_MAX_CHARS
    )
  );

  let text = body;
  if (contentType.includes("json")) {
    try {
      text = "```json\n" + JSON.stringify(JSON.parse(body), null, 2) + "\n```";
    } catch {
      text = body;
    }
  }
  const totalChars = text.length;
  const sliced = text.slice(safeOffset, safeOffset + safeMax);
  const hasMore = safeOffset + safeMax < totalChars;

  return {
    disabled: false,
    blocked: false,
    url: currentUrl,
    title: "",
    markdown: sliced,
    totalChars,
    offset: safeOffset,
    returnedChars: sliced.length,
    hasMore,
    nextOffset: hasMore ? safeOffset + sliced.length : null,
  };
}

function makeWebSearchSchema() {
  if (Type) {
    return Type.Object({
      query: Type.String({ description: "Search query terms" }),
      maxResults: Type.Optional(
        Type.Number({
          description: "Maximum number of results to return (default 6, max 20)",
          minimum: 1,
          maximum: 20,
        })
      ),
    });
  }
  return {
    type: "object",
    properties: {
      query: { type: "string", description: "Search query terms" },
      maxResults: {
        type: "number",
        description: "Maximum number of results to return (default 6, max 20)",
        minimum: 1,
        maximum: 20,
      },
    },
    required: ["query"],
  };
}

function makeWebFetchSchema() {
  if (Type) {
    return Type.Object({
      url: Type.String({ description: "Public HTTP or HTTPS URL to fetch" }),
      maxChars: Type.Optional(
        Type.Number({
          description: "Maximum Markdown characters to return (default 8000)",
          minimum: 1,
          maximum: HARD_MAX_CHARS,
        })
      ),
      offset: Type.Optional(
        Type.Number({
          description: "Character offset for pagination (default 0)",
          minimum: 0,
        })
      ),
    });
  }
  return {
    type: "object",
    properties: {
      url: { type: "string", description: "Public HTTP or HTTPS URL to fetch" },
      maxChars: {
        type: "number",
        description: "Maximum Markdown characters to return (default 8000)",
        minimum: 1,
        maximum: HARD_MAX_CHARS,
      },
      offset: {
        type: "number",
        description: "Character offset for pagination (default 0)",
        minimum: 0,
      },
    },
    required: ["url"],
  };
}

function formatSearchResultsText(res) {
  if (res.disabled) {
    return `[Web Search Disabled] ${res.reason}`;
  }
  if (!res.results.length) {
    return `No results found (stage=${res.stage}). ${res.diagnostics.join(" | ")}`.trim();
  }
  const lines = [`Search results via ${res.stage}${res.instance ? ` (${res.instance})` : ""}:`];
  res.results.forEach((item, idx) => {
    lines.push(`${idx + 1}. **${item.title}** [${item.source}]`);
    lines.push(`   URL: ${item.url}`);
    if (item.snippet) lines.push(`   ${item.snippet}`);
  });
  return lines.join("\n");
}

function formatFetchResultText(res) {
  if (res.disabled) return `[Web Fetch Disabled] ${res.reason}`;
  if (res.blocked) return `[Web Fetch Blocked] ${res.reason}`;
  const meta = `Source: ${res.url} | chars ${res.offset}-${res.offset + res.returnedChars} of ${res.totalChars}${
    res.hasMore ? ` (more available; nextOffset=${res.nextOffset})` : ""
  }`;
  return `${meta}\n\n${res.markdown}`;
}

export default function jarvisWebExtension(pi) {
  pi.registerTool({
    name: "web_search",
    label: "Web Search",
    description:
      "Search the web with a zero-API-key 3-stage cascade (DuckDuckGo HTML -> SearXNG JSON -> Wikipedia/GitHub/StackExchange/arXiv/MDN/npm/PyPI). Respects Jarvis offline & privacy toggles.",
    promptSnippet: "Search the public web and developer docs without API keys",
    promptGuidelines: [
      "Use web_search when you need current docs, APIs, packages, or facts not present in the local project.",
      "Do not retry web_search if it reports Web Search Disabled or Offline-Only mode is active.",
    ],
    parameters: makeWebSearchSchema(),
    async execute(_toolCallId, params) {
      const result = await searchCascade(params?.query ?? "", {
        maxResults: params?.maxResults ?? 6,
      });
      return {
        content: [{ type: "text", text: formatSearchResultsText(result) }],
        details: result,
      };
    },
  });

  pi.registerTool({
    name: "web_fetch",
    label: "Web Fetch",
    description:
      "Fetch a public HTTP/HTTPS web page and extract compact GitHub-Flavored Markdown with pagination (offset, maxChars). Blocks localhost, private IP ranges, and non-HTTP schemes.",
    promptSnippet: "Fetch a public URL as compact readable Markdown with pagination",
    promptGuidelines: [
      "Use web_fetch to read a specific public documentation or article URL; paginate with offset when hasMore is true.",
    ],
    parameters: makeWebFetchSchema(),
    async execute(_toolCallId, params) {
      const result = await fetchReadableMarkdown(params?.url ?? "", {
        maxChars: params?.maxChars ?? DEFAULT_MAX_CHARS,
        offset: params?.offset ?? 0,
      });
      return {
        content: [{ type: "text", text: formatFetchResultText(result) }],
        details: result,
      };
    },
  });
}

// Keep importable path clean for direct CLI smoke checks
export const EXTENSION_URL = pathToFileURL(import.meta.url).href;
