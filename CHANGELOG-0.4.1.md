# Kai Runtime 0.4.1

## Legacy game and keypad layout

- Fits legacy applications to an exact 3:4 surface derived from their 240 × 320 KaiOS viewport.
- Prevents width-first scaling from clipping the bottom of canvas/WebGL games.
- Recalculates the fitted game size whenever the toolbar, log panel, or virtual keypad changes.
- Centers the complete game inside the available region instead of leaving a clipped view at the top-left.
- Detects common KaiOS keyboard listeners during installation and records `input_profile: keypad`.
- Scans older already-installed legacy packages for key listeners when they do not declare an input profile.

## Version

- Android app, WebExtension, injected runtime, smoke test, and documentation updated to 0.4.1.
