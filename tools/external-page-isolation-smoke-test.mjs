import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const contentSource = fs.readFileSync(path.join(root, 'app/src/main/assets/extensions/kai-runtime/content.js'), 'utf8');
const backgroundSource = fs.readFileSync(path.join(root, 'app/src/main/assets/extensions/kai-runtime/background.js'), 'utf8');
const activitySource = fs.readFileSync(path.join(root, 'app/src/main/java/com/example/kairuntime/runtime/RuntimeActivity.kt'), 'utf8');

assert.doesNotMatch(activitySource, /userAgentOverride\s*\(/);
assert.match(backgroundSource, /onBeforeSendHeaders/);
assert.match(backgroundSource, /installedAppTabs\.has\(details\.tabId\)/);
assert.match(backgroundSource, /KAIOS_USER_AGENT/);

function runBackground() {
  let beforeRequest;
  let beforeSendHeaders;
  let removed;
  const context = {
    URL, Headers, AbortController, Uint8Array, setTimeout, clearTimeout,
    fetch: async () => { throw new Error('Unexpected network request'); },
    btoa: value => Buffer.from(value, 'binary').toString('base64'),
    atob: value => Buffer.from(value, 'base64').toString('binary'),
    browser: {
      webRequest: {
        onBeforeRequest: { addListener(callback) { beforeRequest = callback; } },
        onBeforeSendHeaders: { addListener(callback) { beforeSendHeaders = callback; } },
      },
      tabs: { onRemoved: { addListener(callback) { removed = callback; } } },
      runtime: { onMessage: { addListener() {} } },
      dns: { resolve: async () => ({ addresses: ['93.184.216.34'] }) },
    },
  };
  vm.runInNewContext(backgroundSource, context);
  return { beforeRequest, beforeSendHeaders, removed };
}

const background = runBackground();
background.beforeRequest({ type: 'main_frame', tabId: 7, url: 'http://127.0.0.1:3000/index.html' });
const appHeaders = background.beforeSendHeaders({ tabId: 7, requestHeaders: [{ name: 'Accept', value: '*/*' }] });
assert.match(appHeaders.requestHeaders.find(header => header.name.toLowerCase() === 'user-agent').value, /KaiOS 3\.0/);
background.beforeRequest({ type: 'main_frame', tabId: 7, url: 'https://x.com/i/oauth2/authorize' });
assert.equal(Object.keys(background.beforeSendHeaders({ tabId: 7, requestHeaders: [{ name: 'Accept', value: '*/*' }] })).length, 0);
background.removed(7);

function runContent({ href, referrer = '', topLevel = true, trusted = false }) {
  const injected = [];
  const sent = [];
  const messageListeners = [];
  const documentListeners = new Map();
  const rootElement = { appendChild(node) { injected.push(node.src); if (node.onload) node.onload(); } };
  const port = {
    postMessage(message) { sent.push(message); },
    onDisconnect: { addListener() {} },
    onMessage: { addListener(callback) { messageListeners.push(callback); } },
  };
  const location = new URL(href);
  const top = {};
  const window = topLevel ? top : {};
  window.top = top;
  window.parent = top;
  const document = {
    referrer,
    documentElement: rootElement,
    defaultView: window,
    activeElement: null,
    body: rootElement,
    hasFocus: () => true,
    addEventListener(type, callback) { documentListeners.set(type, callback); },
    dispatchEvent() { return true; },
    createElement(tag) {
      assert.equal(tag, 'script');
      return { dataset: {}, remove() {} };
    },
  };
  const context = {
    URL, location, window, document,
    browser: {
      runtime: {
        connectNative: () => port,
        getURL: value => `moz-extension://runtime/${value}`,
        sendMessage: async () => ({}),
      },
    },
    CustomEvent: class { constructor(type, init) { this.type = type; this.detail = init && init.detail; } },
    KeyboardEvent: class {},
    requestAnimationFrame: callback => callback(),
    cloneInto: undefined,
  };
  vm.runInNewContext(contentSource, context);
  for (const callback of messageListeners) callback({ type: 'bridge-status', trusted, config: { viewport_profile: 'legacy' } });
  return { injected, sent };
}

// Installed HTML is injected by AppHttpServer, not the content script.
assert.equal(runContent({ href: 'http://127.0.0.1:3000/index.html', trusted: true }).injected.length, 0);
// Top-level external OAuth must remain untouched even with a localhost referrer.
assert.equal(runContent({ href: 'https://x.com/i/oauth2/authorize', referrer: 'http://127.0.0.1:3000/', topLevel: true }).injected.length, 0);
// Direct hosted app frame keeps generic compatibility.
assert.equal(runContent({ href: 'https://duo.google.com/kaios/initial', referrer: 'http://127.0.0.1:3000/index.html', topLevel: false }).injected.length, 1);
// Nested identity iframe is not injected because its parent/referrer is external.
assert.equal(runContent({ href: 'https://accounts.google.com/gsi/button', referrer: 'https://duo.google.com/kaios/initial', topLevel: false }).injected.length, 0);
// Inherited frames only get runtime after native trust validation.
assert.equal(runContent({ href: 'about:srcdoc', referrer: 'https://x.com/', topLevel: false, trusted: false }).injected.length, 0);
assert.equal(runContent({ href: 'about:blank', referrer: 'http://127.0.0.1:3000/', topLevel: false, trusted: true }).injected.length, 1);

console.log('Kai Runtime 0.4.4 external-page isolation smoke tests passed');
