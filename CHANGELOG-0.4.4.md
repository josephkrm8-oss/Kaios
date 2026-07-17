# Kai Runtime 0.4.4

## External page and OAuth compatibility

- Stopped injecting the full KaiOS page runtime into arbitrary top-level external pages.
- Preserved compatibility injection for a direct hosted-app iframe embedded by an installed localhost package.
- Restricted `about:blank` and `about:srcdoc` runtime injection to native-validated trusted app origins.
- Removed the GeckoSession-wide KaiOS User-Agent override.
- Added request-scoped KaiOS User-Agent rewriting only while the tab is running an installed package.
- Kept JavaScript-visible KaiOS User-Agent values inside intentionally injected package/hosted-app documents.
- Made DeviceStorage and Contacts IndexedDB initialization lazy and retryable after an open error.

## Regression coverage

- Added static and behavioral isolation checks for top-level external pages, direct hosted child frames, inherited frames, and scoped request headers.
- Retained the 0.4.3 viewport, keypad, package importer, network-proxy, XHR, DeviceStorage, and HLS tests.
