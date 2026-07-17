import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const activity = fs.readFileSync(path.join(root, 'app/src/main/java/com/example/kairuntime/runtime/RuntimeActivity.kt'), 'utf8');
const installer = fs.readFileSync(path.join(root, 'app/src/main/java/com/example/kairuntime/installer/KaiPackageInstaller.kt'), 'utf8');
const server = fs.readFileSync(path.join(root, 'app/src/main/java/com/example/kairuntime/runtime/AppHttpServer.kt'), 'utf8');
const runtime = fs.readFileSync(path.join(root, 'app/src/main/assets/extensions/kai-runtime/page-runtime.js'), 'utf8');

assert.match(installer, /LegacyViewportDetector\.detect/);
assert.match(activity, /legacyViewportWidth\.toFloat\(\) \/ legacyViewportHeight\.toFloat\(\)/);
assert.match(activity, /stageTop \+ fittedHeight \+ gap/);
assert.match(activity, /keypadVisible && !keypadPreferred/);
assert.match(server, /width=\$legacyViewportWidth/);
assert.match(server, /VIEWPORT_META_TAG_REGEX/);
assert.match(runtime, /legacyViewportWidth/);
assert.match(runtime, /legacyViewportHeight/);

function fitStage(parentWidth, parentHeight, topInset, baseBottom, keypadHeight, width, height) {
  const availableWidth = parentWidth - 20;
  const stageHeight = parentHeight - topInset - (baseBottom + 8);
  const gap = 10;
  const gameMaxHeight = stageHeight - keypadHeight - gap;
  const ratio = width / height;
  const fittedWidth = Math.min(availableWidth, Math.floor(gameMaxHeight * ratio));
  const fittedHeight = Math.min(gameMaxHeight, Math.floor(fittedWidth / ratio));
  const combinedHeight = fittedHeight + gap + keypadHeight;
  const stageTop = topInset + Math.max(0, Math.floor((stageHeight - combinedHeight) / 2));
  return { fittedWidth, fittedHeight, stageTop, keypadTop: stageTop + fittedHeight + gap };
}

const landscape = fitStage(864, 1920, 12, 56, 653, 320, 240);
assert.equal(landscape.fittedWidth, 844);
assert.equal(landscape.fittedHeight, 633);
assert.equal(landscape.keypadTop - (landscape.stageTop + landscape.fittedHeight), 10);
assert.ok(landscape.keypadTop + 653 < 1920 - 56);

console.log('Kai Runtime 0.4.4 legacy viewport smoke tests passed');
