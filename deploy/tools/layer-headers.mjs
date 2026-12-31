// Reads the headers of one layer, for check-block.sh: node layer-headers.mjs <layer.tar>
//
// `tar -t` does not show an extended attribute, and a file capability is one: it gives rights as setuid does. So this
// walks the headers and never looks at the content of a file, which may hold the same words. It also refuses what two
// readers of a tar file can understand in two ways, because the application's runtime is not GNU tar.
//
// Exit code 0: nothing found. 3: found, one line "attribute: ..." for each. Any other: the layer cannot be read.
import { readFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';

const BLOCK = 512;
// The keys that only say again what a plain header says. Every other key is refused, SCHILY.xattr.* and
// LIBARCHIVE.xattr.* among them.
const PLAIN_KEYS = new Set(['path', 'linkpath', 'size', 'mtime', 'atime', 'ctime', 'uid', 'gid', 'uname', 'gname']);

const text = (block, from, length) => block.subarray(from, from + length).toString('latin1').replace(/\0.*$/s, '');

function number(block, from, length) {
  if (block[from] & 0x80) {
    let value = BigInt(block[from] & 0x7f);
    for (let i = from + 1; i < from + length; i++) value = value * 256n + BigInt(block[i]);
    return Number(value);
  }
  const digits = text(block, from, length).trim();
  if (!/^[0-7]*$/.test(digits)) throw new Error(`a number that cannot be read: '${digits}'`);
  return digits === '' ? 0 : parseInt(digits, 8);
}

function checkSum(block, at) {
  let sum = 0;
  for (let i = 0; i < BLOCK; i++) sum += i >= 148 && i < 156 ? 32 : block[i];
  if (sum !== number(block, 148, 8)) throw new Error(`a damaged header at byte ${at}`);
}

// "<length> <key>=<value>\n", where the length counts the whole record.
function records(data) {
  const found = [];
  for (let at = 0; at < data.length;) {
    const space = data.indexOf(0x20, at);
    const digits = space < 0 ? '' : data.toString('latin1', at, space);
    const end = at + Number(digits);
    const equals = data.indexOf(0x3d, space);
    if (!/^[1-9][0-9]*$/.test(digits) || end > data.length || data[end - 1] !== 0x0a || equals < 0 || equals >= end) {
      throw new Error('an extended header that cannot be read');
    }
    found.push([data.toString('utf8', space + 1, equals), data.toString('utf8', equals + 1, end - 1)]);
    at = end;
  }
  return found;
}

function attributes(layer) {
  const found = new Set();
  let nextSize = null;
  let at = 0;
  for (;;) {
    if (at + 2 * BLOCK > layer.length) throw new Error('the layer has no end');
    const header = layer.subarray(at, at + BLOCK);
    if (header.every((byte) => byte === 0)) break;
    checkSum(header, at);
    const type = String.fromCharCode(header[156] || 0x30);
    let size = number(header, 124, 12);
    if (!'xLK'.includes(type) && nextSize !== null) { size = nextSize; nextSize = null; }
    if (!Number.isSafeInteger(size)) throw new Error(`a size that cannot be read at byte ${at}`);
    if ('123456'.includes(type) ? size !== 0 : !'0xgLK'.includes(type)) {
      throw new Error(`an entry of type '${type}' and size ${size} at byte ${at}`);
    }
    const data = at + BLOCK;
    const end = data + Math.ceil(size / BLOCK) * BLOCK;
    if (end > layer.length) throw new Error(`the layer is cut in the entry at byte ${at}`);
    if (type === 'g') found.add('a header for all entries');
    if (type === 'x' || type === 'g') {
      for (const [key, value] of records(layer.subarray(data, data + size))) {
        if (!PLAIN_KEYS.has(key)) found.add(key);
        if (key === 'size') nextSize = /^[0-9]+$/.test(value) ? Number(value) : NaN;
      }
    }
    at = end;
  }
  // GNU tar stops here without a word. Another reader may go on.
  if (layer.subarray(at).some((byte) => byte !== 0)) throw new Error('the layer has data after its end');
  return [...found];
}

try {
  let layer = readFileSync(process.argv[2]);
  if (layer[0] === 0x1f && layer[1] === 0x8b) layer = gunzipSync(layer);
  const found = attributes(layer);
  for (const key of found) console.log(`attribute: ${JSON.stringify(key)}`);
  process.exitCode = found.length === 0 ? 0 : 3;
} catch (error) {
  console.error(error.message);
  process.exitCode = 2;
}
