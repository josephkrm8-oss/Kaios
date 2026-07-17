(function () {
  "use strict";

  const port = browser.runtime.connectNative("kaiRuntime");
  let connected = true;
  let trustKnown = false;
  let trustedAppOrigin = false;
  let runtimeInjected = false;
  const queuedNetworkRequests = [];
  const queuedApiRequests = [];

  function isInstalledAppUrl(value) {
    try {
      const parsed = new URL(value);
      return parsed.protocol === "http:" && parsed.hostname === "127.0.0.1";
    } catch (_) {
      return false;
    }
  }

  const isTopLevelDocument = window.top === window;
  const isInstalledHttpDocument = isInstalledAppUrl(location.href);
  const isInheritedAboutDocument = location.href === "about:blank" || location.href === "about:srcdoc";
  const isEmbeddedByInstalledDocument = !isTopLevelDocument && isInstalledAppUrl(document.referrer);

  function safePost(message) {
    if (!connected) return;
    try {
      port.postMessage(message);
    } catch (_) {
      connected = false;
    }
  }

  function dispatchToPage(type, detail) {
    const safeDetail = typeof cloneInto === "function"
      ? cloneInto(detail, document.defaultView)
      : detail;
    document.dispatchEvent(new CustomEvent(type, { detail: safeDetail }));
  }

  function keyMetadata(key) {
    const codes = {
      ArrowUp: [38, "ArrowUp"], ArrowDown: [40, "ArrowDown"],
      ArrowLeft: [37, "ArrowLeft"], ArrowRight: [39, "ArrowRight"],
      Enter: [13, "Enter"], Backspace: [8, "Backspace"],
      SoftLeft: [0, "SoftLeft"], SoftRight: [0, "SoftRight"], EndCall: [0, "EndCall"],
      "*": [106, "NumpadMultiply"], "#": [0, "NumpadDivide"]
    };
    if (/^[0-9]$/.test(key)) return [48 + Number(key), `Digit${key}`];
    return codes[key] || [0, String(key || "")];
  }

  function frameShouldReceiveKey() {
    const isTopFrame = window.top === window;
    if (!isTopFrame) return document.hasFocus();
    const active = document.activeElement;
    return !active || !["IFRAME", "FRAME", "OBJECT", "EMBED"].includes(active.tagName);
  }

  function dispatchKeyboard(message) {
    if (!frameShouldReceiveKey()) return;
    const phase = message.phase === "up" ? "keyup" : "keydown";
    const target = document.activeElement || document.body || document.documentElement;
    if (!target) return;
    const [keyCode, code] = keyMetadata(message.key);
    const event = new KeyboardEvent(phase, {
      key: message.key,
      code,
      bubbles: true,
      cancelable: true,
      repeat: Boolean(message.repeat),
      composed: true
    });
    for (const [name, value] of Object.entries({ keyCode, which: keyCode, charCode: 0 })) {
      try { Object.defineProperty(event, name, { configurable: true, get: () => value }); } catch (_) {}
    }
    target.dispatchEvent(event);
    if (phase === "keydown" && !message.repeat && /^[0-9*#]$/.test(message.key)) {
      const press = new KeyboardEvent("keypress", {
        key: message.key, code, bubbles: true, cancelable: true, composed: true
      });
      for (const [name, value] of Object.entries({ keyCode, which: keyCode, charCode: message.key.charCodeAt(0) })) {
        try { Object.defineProperty(press, name, { configurable: true, get: () => value }); } catch (_) {}
      }
      target.dispatchEvent(press);
    }
    dispatchToPage("kai-key", { ...message, dispatchedByContent: true });
  }

  function rejectQueuedRequests(error) {
    queuedNetworkRequests.splice(0).forEach(detail => dispatchToPage("kai-network-response", {
      id: detail.id,
      success: false,
      error
    }));
    queuedApiRequests.splice(0).forEach(detail => dispatchToPage("kai-api-response", {
      callbackId: detail.callbackId,
      success: false,
      data: null,
      error
    }));
  }

  port.onDisconnect.addListener(() => {
    connected = false;
    trustKnown = true;
    trustedAppOrigin = false;
    rejectQueuedRequests("Kai Runtime bridge disconnected");
    dispatchToPage("kai-bridge-disconnected", {});
  });

  port.onMessage.addListener(message => {
    if (message.type === "bridge-status") {
      trustKnown = true;
      trustedAppOrigin = Boolean(message.trusted);
      queuedNetworkRequests.splice(0).forEach(forwardNetworkRequest);
      queuedApiRequests.splice(0).forEach(forwardApiRequest);
      if (isInheritedAboutDocument && !runtimeInjected && trustedAppOrigin) {
        injectRuntime(message.config || {});
      }
    } else if (message.type === "key") {
      dispatchKeyboard(message);
    } else if (message.type === "response") {
      dispatchToPage("kai-api-response", message);
    } else if (message.type === "system-message") {
      dispatchToPage("kai-system-message", message);
    } else if (message.type === "audio-focus") {
      dispatchToPage("kai-audio-focus", { state: message.state });
    }
  });

  function forwardApiRequest(detail) {
    if (!trustedAppOrigin) {
      dispatchToPage("kai-api-response", {
        callbackId: detail.callbackId,
        success: false,
        data: null,
        error: "Native KaiOS APIs are restricted to the installed app origin"
      });
      return;
    }
    safePost({
      type: "api",
      callbackId: detail.callbackId,
      api: detail.api,
      args: detail.args || {}
    });
  }

  document.addEventListener("kai-api-request", event => {
    const detail = event.detail;
    if (!detail || typeof detail.callbackId !== "string" || typeof detail.api !== "string") return;
    if (trustKnown) forwardApiRequest(detail);
    else queuedApiRequests.push(detail);
  });

  document.addEventListener("kai-runtime-log", event => {
    if (event.detail) safePost(event.detail);
  });

  document.addEventListener("kai-media-state", event => {
    const detail = event.detail || {};
    safePost({
      type: "media-state",
      active: Boolean(detail.active),
      audible: Boolean(detail.audible)
    });
  });

  async function forwardNetworkRequest(detail) {
    if (!trustedAppOrigin) {
      dispatchToPage("kai-network-response", {
        id: detail.id,
        success: false,
        error: "Privileged network access is restricted to the installed app origin"
      });
      return;
    }
    try {
      const response = await browser.runtime.sendMessage({ type: "kai-network-request", ...detail });
      dispatchToPage("kai-network-response", { id: detail.id, success: true, response });
    } catch (error) {
      dispatchToPage("kai-network-response", {
        id: detail.id,
        success: false,
        error: error && error.message ? error.message : String(error)
      });
    }
  }

  document.addEventListener("kai-network-request", event => {
    const detail = event.detail;
    if (!detail || typeof detail.id !== "string" || typeof detail.url !== "string") return;
    if (trustKnown) forwardNetworkRequest(detail);
    else queuedNetworkRequests.push(detail);
  });

  function injectRuntime(config) {
    if (runtimeInjected) return;
    if (!document.documentElement) {
      requestAnimationFrame(() => injectRuntime(config));
      return;
    }
    runtimeInjected = true;
    const script = document.createElement("script");
    script.src = browser.runtime.getURL("page-runtime.js");
    try { script.dataset.kaiRuntimeConfig = JSON.stringify(config || {}); } catch (_) {}
    script.onload = () => script.remove();
    script.onerror = () => script.remove();
    document.documentElement.appendChild(script);
  }

  function effectiveOrigin() {
    let origin = location.origin;
    if (origin && origin !== "null") return origin;
    if (isInheritedAboutDocument) {
      try {
        origin = window.parent.location.origin;
        if (origin && origin !== "null") return origin;
      } catch (_) {}
    }
    return "null";
  }

  safePost({
    type: "frame-context",
    origin: effectiveOrigin(),
    href: location.href,
    topLevel: isTopLevelDocument
  });

  // Local HTML is injected by AppHttpServer before application scripts. Only a
  // direct remote child of that local document receives the generic compatibility
  // layer (for hosted KaiOS apps such as Duo). Top-level external navigation and
  // nested OAuth/login frames stay untouched. Inherited about:blank/srcdoc frames
  // wait for native validation and are injected only when their origin is trusted.
  if (!isInstalledHttpDocument && !isInheritedAboutDocument && isEmbeddedByInstalledDocument) {
    injectRuntime({});
  }
})();
