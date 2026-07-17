import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = fs.readFileSync(
  path.join(root, 'app/src/main/assets/extensions/kai-runtime/background.js'),
  'utf8',
);
const start = source.indexOf('  function normalizeHost');
const end = source.indexOf('  function isBlockedAdUrl', start);
assert.notEqual(start, -1, 'normalizeHost helper missing');
assert.notEqual(end, -1, 'isBlockedAdUrl boundary missing');
const helpers = source.slice(start, end);

const exported = Function(`${helpers}\nreturn { normalizeHost, isForbiddenIpv4, isForbiddenIpv6, isForbiddenHost, parsePublicHttpUrl };`)();

for (const host of [
  '127.0.0.1', '10.0.0.1', '172.16.1.1', '192.168.1.1', '169.254.169.254',
  '100.64.0.1', '198.51.100.4', '203.0.113.7', '192.0.2.1', '192.88.99.1',
  'localhost', 'service.local', 'router.internal', 'fd00::1', 'fe80::1', '::1',
  '::ffff:127.0.0.1',
]) {
  assert.equal(exported.isForbiddenHost(host), true, `${host} should be blocked`);
}

for (const host of ['example.com', '8.8.8.8', '1.1.1.1', '2606:4700:4700::1111']) {
  assert.equal(exported.isForbiddenHost(host), false, `${host} should be allowed`);
}

assert.equal(exported.parsePublicHttpUrl('file:///etc/passwd'), null);
assert.equal(exported.parsePublicHttpUrl('http://user:pass@example.com'), null);
assert.equal(exported.parsePublicHttpUrl('http://2130706433'), null); // URL normalizes to loopback.
assert.equal(exported.parsePublicHttpUrl('https://example.com/path').hostname, 'example.com');

console.log('Kai Runtime network proxy smoke tests passed');
