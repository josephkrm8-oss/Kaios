(function () {
  "use strict";

  const MAX_REQUEST_BYTES = 16 * 1024 * 1024;
  const MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
  const MAX_REDIRECTS = 5;
  const REQUEST_TIMEOUT_MS = 45_000;
  const KAIOS_USER_AGENT = "Mozilla/5.0 (Mobile; KaiOS 3.0; rv:152.0) Gecko/152.0 Firefox/152.0";
  const installedAppTabs = new Set();
  const blockedAdHosts = [
    "1rx.io", "3lift.com", "adsrvr.org", "adform.net", "alexabyte.site",
    "anthemoutbackwrought.com", "betisleaves.cfd", "blinksbobblepadding.com",
    "clladss.com", "connatix.com", "criteo.com", "criteo.net", "ctnsnet.com",
    "direct-specific.com", "doubleclick.net", "easysitelabs.my", "googleadservices.com",
    "googlesyndication.com", "imasdk.googleapis.com", "ingage.tech",
    "magazineschnappstrusting.com", "pemsrv.com", "pubmatic.com", "quantserve.com",
    "realsrv.com", "rirki.com", "rubiconproject.com", "smartadserver.com",
    "untwistdawtet.com", "xadsmart.com", "yellowblue.io"
  ];

  function isInstalledApp(url) {
    try {
      const parsed = new URL(url);
      return parsed.protocol === "http:" && parsed.hostname === "127.0.0.1";
    } catch (_) {
      return false;
    }
  }

  function normalizeHost(host) {
    return String(host || "").trim().toLowerCase().replace(/^\[|\]$/g, "").replace(/\.$/, "");
  }

  function isForbiddenIpv4(host) {
    const parts = host.split(".");
    if (parts.length !== 4 || parts.some(part => !/^\d+$/.test(part))) return false;
    const values = parts.map(Number);
    if (values.some(value => value < 0 || value > 255)) return true;
    const [a, b] = values;
    return a === 0 || a === 10 || a === 127 ||
      (a === 100 && b >= 64 && b <= 127) ||
      (a === 169 && b === 254) ||
      (a === 172 && b >= 16 && b <= 31) ||
      (a === 192 && b === 0) ||
      (a === 192 && b === 88 && values[2] === 99) ||
      (a === 192 && b === 168) ||
      (a === 198 && (b === 18 || b === 19)) ||
      (a === 198 && b === 51 && values[2] === 100) ||
      (a === 203 && b === 0 && values[2] === 113) ||
      a >= 224;
  }

  function isForbiddenIpv6(host) {
    if (!host.includes(":")) return false;
    const compact = host.toLowerCase();
    if (compact === "::" || compact === "::1") return true;
    if (compact.startsWith("fc") || compact.startsWith("fd") || compact.startsWith("ff")) return true;
    if (/^fe[89ab]/.test(compact)) return true;
    if (compact.startsWith("2001:db8:")) return true;
    if (compact.startsWith("::ffff:") || compact.includes(":ffff:")) return true;
    return false;
  }

  function isForbiddenHost(hostname) {
    const host = normalizeHost(hostname);
    if (!host) return true;
    if (["localhost", "localhost.localdomain", "ip6-localhost", "ip6-loopback"].includes(host)) return true;
    if (host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")) return true;
    return isForbiddenIpv4(host) || isForbiddenIpv6(host);
  }

  function parsePublicHttpUrl(url, base) {
    try {
      const parsed = new URL(url, base);
      if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return null;
      if (parsed.username || parsed.password || isForbiddenHost(parsed.hostname)) return null;
      return parsed;
    } catch (_) {
      return null;
    }
  }

  async function assertPublicResolution(parsed) {
    if (!browser.dns || typeof browser.dns.resolve !== "function") return;
    const host = normalizeHost(parsed.hostname);
    if (host.includes(":") || /^\d+(?:\.\d+){3}$/.test(host)) return;
    const record = await browser.dns.resolve(host, ["bypass_cache"]);
    const addresses = record && Array.isArray(record.addresses) ? record.addresses : [];
    if (addresses.length === 0 || addresses.some(isForbiddenHost)) {
      throw new Error("Network proxy rejected a private or unresolved destination");
    }
  }

  function isBlockedAdUrl(url) {
    try {
      const host = new URL(url).hostname.toLowerCase();
      return blockedAdHosts.some(blocked => host === blocked || host.endsWith(`.${blocked}`));
    } catch (_) {
      return false;
    }
  }

  browser.webRequest.onBeforeRequest.addListener(details => {
    if (details.type === "main_frame") {
      if (isInstalledApp(details.url)) installedAppTabs.add(details.tabId);
      else installedAppTabs.delete(details.tabId);
      return {};
    }
    if (installedAppTabs.has(details.tabId) && isBlockedAdUrl(details.url)) return { cancel: true };
    return {};
  }, { urls: ["<all_urls>"] }, ["blocking"]);

  browser.webRequest.onBeforeSendHeaders.addListener(details => {
    if (!installedAppTabs.has(details.tabId)) return {};
    const requestHeaders = Array.isArray(details.requestHeaders) ? details.requestHeaders : [];
    let replaced = false;
    for (const header of requestHeaders) {
      if (String(header.name || "").toLowerCase() !== "user-agent") continue;
      header.value = KAIOS_USER_AGENT;
      replaced = true;
      break;
    }
    if (!replaced) requestHeaders.push({ name: "User-Agent", value: KAIOS_USER_AGENT });
    return { requestHeaders };
  }, { urls: ["<all_urls>"] }, ["blocking", "requestHeaders"]);

  if (browser.tabs && browser.tabs.onRemoved) {
    browser.tabs.onRemoved.addListener(tabId => installedAppTabs.delete(tabId));
  }

  function bytesToBase64(bytes) {
    let binary = "";
    const chunkSize = 0x8000;
    for (let offset = 0; offset < bytes.length; offset += chunkSize) {
      binary += String.fromCharCode(...bytes.subarray(offset, offset + chunkSize));
    }
    return btoa(binary);
  }

  function decodeRequestBody(value) {
    if (!value) return undefined;
    const binary = atob(value);
    if (binary.length > MAX_REQUEST_BYTES) throw new Error("Network request exceeds 16 MB");
    return Uint8Array.from(binary, character => character.charCodeAt(0));
  }

  function sanitizeRequestHeaders(source) {
    const result = new Headers();
    const forbidden = new Set(["connection", "content-length", "host", "proxy-authorization", "proxy-connection", "transfer-encoding", "upgrade"]);
    Object.entries(source || {}).forEach(([name, value]) => {
      if (!forbidden.has(String(name).toLowerCase())) result.set(name, String(value));
    });
    return result;
  }

  async function fetchPublic(url, options) {
    let current = parsePublicHttpUrl(url);
    if (!current) throw new Error("Network proxy rejected this target");

    for (let redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
      await assertPublicResolution(current);
      const response = await fetch(current.href, { ...options, redirect: "manual" });
      if (response.status < 300 || response.status >= 400) return response;
      const location = response.headers.get("location");
      if (!location) throw new Error("Network redirect did not expose a destination");
      try { if (response.body) await response.body.cancel(); } catch (_) {}
      if (redirects === MAX_REDIRECTS) throw new Error("Network request exceeded redirect limit");
      const next = parsePublicHttpUrl(location, current.href);
      if (!next) throw new Error("Network redirect targeted a blocked address");
      current = next;
      // Match browser fetch behavior for common redirects after a non-GET request.
      if ([301, 302, 303].includes(response.status) && options.method !== "GET" && options.method !== "HEAD") {
        options = { ...options, method: "GET", body: undefined };
      }
    }
    throw new Error("Network request failed");
  }

  browser.runtime.onMessage.addListener(async (message, sender) => {
    if (!message || message.type !== "kai-network-request") return undefined;
    if (!isInstalledApp(sender.url) || !parsePublicHttpUrl(message.url)) {
      throw new Error("Network proxy rejected this origin or target");
    }

    const controller = new AbortController();
    const timeoutId = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    try {
      const method = String(message.method || "GET").toUpperCase();
      const body = decodeRequestBody(message.bodyBase64);
      const response = await fetchPublic(message.url, {
        method,
        headers: sanitizeRequestHeaders(message.headers),
        body: method === "GET" || method === "HEAD" ? undefined : body,
        credentials: message.credentials === "include" ? "include" : "omit",
        cache: message.cache || "default",
        signal: controller.signal
      });
      const declaredLength = Number(response.headers.get("content-length") || 0);
      if (declaredLength > MAX_RESPONSE_BYTES) throw new Error("Network response exceeds 32 MB");
      const responseBytes = new Uint8Array(await response.arrayBuffer());
      if (responseBytes.length > MAX_RESPONSE_BYTES) throw new Error("Network response exceeds 32 MB");

      const responseHeaders = {};
      response.headers.forEach((value, name) => { responseHeaders[name] = value; });
      return {
        status: response.status,
        statusText: response.statusText,
        url: response.url,
        headers: responseHeaders,
        bodyBase64: bytesToBase64(responseBytes)
      };
    } finally {
      clearTimeout(timeoutId);
    }
  });
})();
