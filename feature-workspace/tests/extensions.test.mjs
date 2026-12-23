import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import Module from "node:module";
import { existsSync } from "node:fs";

// Ensure bundled dependencies resolve even if the caller did not pass NODE_PATH.
if (!process.env.NODE_PATH && existsSync("/tmp/pi_bundle_work/pkg/node_modules")) {
  process.env.NODE_PATH = "/tmp/pi_bundle_work/pkg/node_modules";
  Module._initPaths();
}

const jarvisWeb = await import(
  "../src/main/assets/pi-extensions/jarvis-web/index.mjs"
);
const jarvisDevice = await import(
  "../src/main/assets/pi-extensions/jarvis-device-tools/index.mjs"
);

const {
  isSsrfBlockedUrl,
  htmlToCompactMarkdown,
  searchCascade,
  fetchReadableMarkdown,
  hasBotChallenge,
} = jarvisWeb;

const { DEVICE_TOOL_SPECS, executeDeviceBridgeCall } = jarvisDevice;

test("SSRF guard blocks local, private, metadata, IPv6 private, and non-HTTP schemes", () => {
  const blocked = [
    "http://127.0.0.1:8080",
    "http://127.0.0.1/admin",
    "http://localhost",
    "http://localhost:3000/api",
    "http://sub.localhost/test",
    "http://10.0.0.5",
    "http://192.168.1.1",
    "http://172.16.0.1",
    "http://172.31.255.254",
    "http://169.254.169.254/latest/meta-data/",
    "http://100.64.0.1",
    "http://0.0.0.0",
    "http://[::1]",
    "http://[::1]:8080/health",
    "http://[fc00::1]/secret",
    "http://[fd12:3456::1]",
    "http://[fe80::1]",
    "http://[::ffff:127.0.0.1]",
    "http://printer.local",
    "http://metadata.internal",
    "http://2130706433/",
    "file:///etc/passwd",
    "ftp://example.com/resource",
    "javascript:alert(1)",
    "not-a-valid-url",
  ];

  for (const url of blocked) {
    assert.equal(isSsrfBlockedUrl(url), true, `Expected blocked: ${url}`);
  }

  const allowed = [
    "https://example.com",
    "https://developer.mozilla.org/en-US/docs/Web/JavaScript",
    "http://93.184.216.34/docs",
  ];

  for (const url of allowed) {
    assert.equal(isSsrfBlockedUrl(url), false, `Expected allowed: ${url}`);
  }
});

test("JARVIS_OFFLINE_ONLY=1 and JARVIS_WEB_SEARCH_ENABLED=0 block network traffic completely", async () => {
  let fetchCalls = 0;
  const spyFetch = async () => {
    fetchCalls++;
    throw new Error("Network must not be called when disabled");
  };

  for (const env of [
    { JARVIS_OFFLINE_ONLY: "1", JARVIS_WEB_SEARCH_ENABLED: "1" },
    { JARVIS_OFFLINE_ONLY: "0", JARVIS_WEB_SEARCH_ENABLED: "0" },
  ]) {
    const searchRes = await searchCascade("kotlin coroutines", {
      env,
      fetchImpl: spyFetch,
    });
    assert.equal(searchRes.disabled, true);
    assert.equal(searchRes.results.length, 0);

    const fetchRes = await fetchReadableMarkdown("https://example.com", {
      env,
      fetchImpl: spyFetch,
    });
    assert.equal(fetchRes.disabled, true);
    assert.equal(fetchRes.markdown, "");
  }

  assert.equal(fetchCalls, 0);
});

test("htmlToCompactMarkdown strips nav/script noise and paginates GFM Markdown", () => {
  const html = `<!doctype html>
  <html>
    <head><title>Jarvis Guide</title></head>
    <body>
      <nav><a href="/home">Home</a><a href="/login">Sign In</a></nav>
      <script>window.secretTracker = true; console.log("noise");</script>
      <style>.ad { display: none; }</style>
      <article>
        <h1>Jarvis Guide</h1>
        <p>Run <code>node --test</code> to verify extensions on device.</p>
        <table>
          <thead><tr><th>Stage</th><th>Provider</th></tr></thead>
          <tbody>
            <tr><td>1</td><td>DuckDuckGo</td></tr>
            <tr><td>2</td><td>SearXNG</td></tr>
          </tbody>
        </table>
        <p>${"Android local AI coding agent works offline cleanly. ".repeat(12)}</p>
      </article>
      <footer>Copyright ACME Noise Footer</footer>
    </body>
  </html>`;

  const full = htmlToCompactMarkdown(html, {
    url: "https://example.com/guide",
    offset: 0,
    maxChars: 8000,
  });

  assert.equal(full.hasMore, false);
  assert.ok(full.markdown.includes("Jarvis Guide"));
  assert.ok(full.markdown.includes("node --test"));
  assert.ok(full.markdown.includes("DuckDuckGo"));
  assert.ok(!full.markdown.includes("secretTracker"));
  assert.ok(!full.markdown.includes("Sign In"));
  assert.ok(!full.markdown.includes("ACME Noise Footer"));

  const page1 = htmlToCompactMarkdown(html, { offset: 0, maxChars: 120 });
  assert.equal(page1.returnedChars, 120);
  assert.equal(page1.hasMore, true);
  assert.equal(page1.nextOffset, 120);

  const page2 = htmlToCompactMarkdown(html, { offset: page1.nextOffset, maxChars: 120 });
  assert.ok(page2.returnedChars > 0);
  assert.equal(
    full.markdown.slice(0, 120 + page2.returnedChars),
    page1.markdown + page2.markdown
  );
});

test("searchCascade detects DDG bot challenge and falls through to SearXNG then Direct APIs", async () => {
  assert.equal(
    hasBotChallenge("<div>Unfortunately, bots use DuckDuckGo too. anomaly-modal</div>"),
    true
  );

  const calls = [];
  const mockFetch = async (url) => {
    calls.push(url);
    if (url.includes("html.duckduckgo.com")) {
      return new Response("<html><body>Please verify you are human captcha anomaly-modal</body></html>", {
        status: 200,
        headers: { "content-type": "text/html" },
      });
    }
    if (url.startsWith("https://my-searx.example/search")) {
      return new Response(
        JSON.stringify({
          results: [
            {
              title: "MDN Fetch API",
              url: "https://developer.mozilla.org/en-US/docs/Web/API/Fetch_API",
              content: "Modern interface for fetching resources.",
            },
          ],
        }),
        { status: 200, headers: { "content-type": "application/json" } }
      );
    }
    return new Response("", { status: 500 });
  };

  const res = await searchCascade("fetch api", {
    env: {
      JARVIS_OFFLINE_ONLY: "0",
      JARVIS_WEB_SEARCH_ENABLED: "1",
      JARVIS_CUSTOM_SEARXNG_URL: "https://my-searx.example",
    },
    fetchImpl: mockFetch,
  });

  assert.equal(res.stage, "searxng");
  assert.equal(res.results.length, 1);
  assert.equal(res.results[0].title, "MDN Fetch API");
  // Confirm DuckDuckGo was tried exactly once (never looped!)
  assert.equal(calls.filter((u) => u.includes("html.duckduckgo.com")).length, 1);

  // Now simulate SearXNG down -> fall through to Direct APIs (MDN + Wikipedia)
  const fallbackFetch = async (url) => {
    if (url.includes("html.duckduckgo.com")) {
      return new Response("robot check", { status: 202 });
    }
    if (url.includes("developer.mozilla.org/api/v1/search")) {
      return new Response(
        JSON.stringify({
          documents: [
            {
              title: "AbortController",
              mdn_url: "/en-US/docs/Web/API/AbortController",
              summary: "Aborts web requests.",
            },
          ],
        }),
        { status: 200, headers: { "content-type": "application/json" } }
      );
    }
    return new Response("unavailable", { status: 503 });
  };

  const apiRes = await searchCascade("AbortController", {
    env: { JARVIS_OFFLINE_ONLY: "0", JARVIS_WEB_SEARCH_ENABLED: "1" },
    searxngInstances: ["https://down.example"],
    fetchImpl: fallbackFetch,
  });
  assert.equal(apiRes.stage, "direct-apis");
  assert.equal(apiRes.results[0].source, "mdn");
});

test("fetchReadableMarkdown blocks SSRF redirect targets", async () => {
  const hits = [];
  const redirectFetch = async (url) => {
    hits.push(url);
    return new Response("", {
      status: 302,
      headers: { location: "http://127.0.0.1:9999/internal" },
    });
  };

  const res = await fetchReadableMarkdown("https://example.com/go", {
    env: { JARVIS_OFFLINE_ONLY: "0", JARVIS_WEB_SEARCH_ENABLED: "1" },
    fetchImpl: redirectFetch,
  });

  assert.equal(res.blocked, true);
  assert.deepEqual(hits, ["https://example.com/go"]);
});

test("jarvis-web registers web_search and web_fetch tools with Pi API", () => {
  const registered = [];
  jarvisWeb.default({
    registerTool(def) {
      registered.push(def);
    },
  });
  assert.deepEqual(
    registered.map((t) => t.name),
    ["web_search", "web_fetch"]
  );
});

test("jarvis-device-tools registers all 14 tools, forwards Bearer calls, and handles 401 cleanly", async () => {
  const registered = [];
  jarvisDevice.default({
    registerTool(def) {
      registered.push(def);
    },
  });
  const expectedNames = [
    "get_device_status",
    "get_weather",
    "open_app",
    "open_url",
    "youtube_play_or_search",
    "make_call",
    "send_sms_draft",
    "set_alarm",
    "set_timer",
    "create_calendar_event",
    "toggle_flashlight",
    "control_volume_or_media",
    "prepare_message",
    "open_connectivity_panel",
  ];
  assert.deepEqual(
    registered.map((t) => t.name),
    expectedNames
  );
  assert.equal(DEVICE_TOOL_SPECS.length, 14);

  const expectedToken = "jarvis-test-secret-token";
  let lastRequest = null;

  const server = http.createServer((req, res) => {
    let body = "";
    req.on("data", (chunk) => (body += chunk));
    req.on("end", () => {
      lastRequest = {
        method: req.method,
        url: req.url,
        auth: req.headers.authorization,
        body: body ? JSON.parse(body) : null,
      };
      if (req.headers.authorization !== `Bearer ${expectedToken}`) {
        res.writeHead(401, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: false, error: "Unauthorized" }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify({
          ok: true,
          summary: "Battery is 84%, charging",
          tierUsed: "TIER_1_STANDARD",
          data: { batteryPercent: "84", isCharging: "true" },
        })
      );
    });
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  const bridgeUrl = `http://127.0.0.1:${address.port}`;

  try {
    const okRes = await executeDeviceBridgeCall(
      "get_device_status",
      { verbose: true },
      {
        env: {
          JARVIS_DEVICE_BRIDGE_URL: bridgeUrl,
          JARVIS_DEVICE_BRIDGE_TOKEN: expectedToken,
        },
      }
    );
    assert.equal(okRes.ok, true);
    assert.equal(okRes.status, 200);
    assert.equal(okRes.summary, "Battery is 84%, charging");
    assert.equal(lastRequest.method, "POST");
    assert.equal(lastRequest.url, "/execute");
    assert.equal(lastRequest.auth, `Bearer ${expectedToken}`);
    assert.deepEqual(lastRequest.body, {
      toolName: "get_device_status",
      args: { verbose: true },
    });

    const unauthRes = await executeDeviceBridgeCall(
      "toggle_flashlight",
      { enabled: true },
      {
        env: {
          JARVIS_DEVICE_BRIDGE_URL: bridgeUrl,
          JARVIS_DEVICE_BRIDGE_TOKEN: "wrong-token",
        },
      }
    );
    assert.equal(unauthRes.ok, false);
    assert.equal(unauthRes.status, 401);
    assert.match(unauthRes.summary, /401/);

    const missingRes = await executeDeviceBridgeCall("get_weather", {}, { env: {} });
    assert.equal(missingRes.ok, false);
    assert.equal(missingRes.status, 0);
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});
