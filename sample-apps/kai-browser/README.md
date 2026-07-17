# Kai Browser

Kai Browser uses the privileged KaiOS `mozbrowser` frame when that API is available.

Kai Runtime's GeckoView does not expose `mozbrowser` to packaged web apps, so the browser defaults to direct top-level navigation there. Direct mode avoids iframe restrictions, third-party cookie partitioning, and `X-Frame-Options`/CSP failures. Android Back returns to the browser start page, while Kai Runtime's native toolbar provides reload and close controls.

Embedded mode remains available from the browser menu for compatible sites and development testing.
