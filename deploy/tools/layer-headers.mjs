// Reads the headers of one layer, for check-block.sh: node layer-headers.mjs <layer.tar>
//
// The rules of check-block.sh read the list of GNU tar, and the application's runtime reads the layer with Go. Where the
// two read a header in different ways, a layer can show one thing here and do another there. So this names the one form
// that a layer may have, and refuses everything else. It is the form that BuildKit writes (measured on 2026-12-31).
// It walks the headers only: the content of a file may hold the same words.
//
// Exit code 0: the form is right. 3: it is not, with one line "<rule>: <reason>". Any other: this program failed.
import { readFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';

const BLOCK = 512;

const FILE = '0', FOLDER = '5', EXTENDED = 'x';
// 1 and 2 are the links. 3, 4 and 6 are devices and pipes: they have one form too, and check-block.sh refuses them.
const TYPES = new Set([FILE, '1', '2', '3', '4', FOLDER, '6', EXTENDED]);

const NUMBERS = { mode: [100, 8], uid: [108, 8], gid: [116, 8], size: [124, 12], mtime: [136, 12], checksum: [148, 8],
  'device major': [329, 8], 'device minor': [337, 8] };
const TEXTS = { name: [0, 100], 'link name': [157, 100], 'user name': [265, 32], 'group name': [297, 32], prefix: [345, 155] };

// What an extended header may say again, and how its value looks. There is no `size`: a file above 8 GiB needs it, and no
// tool has one. An extended attribute, such as a file capability, is a key too.
const ANY = /^[^\0]+$/s, WHOLE = /^[0-9]+$/, TIME = /^-?[0-9]+(\.[0-9]+)?$/;
const KEYS = new Map([['path', ANY], ['linkpath', ANY], ['uname', ANY], ['gname', ANY], ['uid', WHOLE], ['gid', WHOLE],
  ['mtime', TIME], ['atime', TIME], ['ctime', TIME]]);

class Refusal extends Error {
  constructor(rule, reason) { super(`${rule}: ${reason}`); }
}
const refuse = (rule, reason) => { throw new Refusal(rule, reason); };

const isZero = (bytes) => bytes.every((byte) => byte === 0);

function headerAt(layer, at) {
  const block = layer.subarray(at, at + BLOCK);
  const raw = (from, length) => block.toString('latin1', from, from + length);

  if (raw(257, 8) !== 'ustar\x0000') refuse('form', `the header at byte ${at} is not plain ustar`);
  if (!isZero(block.subarray(500))) refuse('form', `the header at byte ${at} has data in its last 12 bytes`);

  const header = { at, type: raw(156, 1) };
  if (!TYPES.has(header.type)) refuse('form', `the header at byte ${at} has the type ${JSON.stringify(header.type)}`);
  for (const [field, [from, length]] of Object.entries(NUMBERS)) {
    const value = raw(from, length);
    // Go leaves the device numbers of an extended header empty, and GNU tar those of every entry that is no device.
    const empty = field.startsWith('device') && /^\0+$/.test(value);
    if (!empty && !/^[0-7]+[\0 ]+$/.test(value)) refuse('form', `the ${field} at byte ${at} is not a plain octal number`);
    header[field] = empty ? 0 : parseInt(value, 8);
  }
  if (header.mode > 0o7777) refuse('form', `the mode at byte ${at} holds more than permissions`);
  for (const [field, [from, length]] of Object.entries(TEXTS)) {
    const value = raw(from, length);
    if (!/^[^\0]*\0*$/.test(value)) refuse('form', `the ${field} at byte ${at} goes on after its end`);
    header[field] = value.replace(/\0+$/, '');
  }

  let sum = 0;
  for (let i = 0; i < BLOCK; i++) sum += i >= 148 && i < 156 ? 32 : block[i];
  if (sum !== header.checksum) refuse('damaged', `the header at byte ${at} does not match its checksum`);
  if (header.type !== FILE && header.type !== EXTENDED && header.size !== 0) {
    refuse('form', `the entry at byte ${at} is not a file and has a size`);
  }
  return header;
}

// "<length> <key>=<value>\n", where the length counts the whole record.
function extendedHeader(data) {
  const values = new Map();
  for (let at = 0; at < data.length;) {
    const space = data.indexOf(0x20, at);
    const digits = space < 0 ? '' : data.toString('latin1', at, space);
    const end = at + Number(digits);
    const equals = data.indexOf(0x3d, space);
    if (!/^[1-9][0-9]*$/.test(digits) || end > data.length || data[end - 1] !== 0x0a || equals < 0 || equals >= end) {
      refuse('form', 'an extended header has a record that cannot be read');
    }
    const key = data.toString('latin1', space + 1, equals), value = data.toString('latin1', equals + 1, end - 1);
    if (/^(SCHILY|LIBARCHIVE)\.xattr\./.test(key)) refuse('attribute', JSON.stringify(key));
    if (!KEYS.has(key)) refuse('form', `an extended header has the key ${JSON.stringify(key)}`);
    if (values.has(key)) refuse('form', `an extended header has the key ${JSON.stringify(key)} twice`);
    if (!KEYS.get(key).test(value)) refuse('form', `an extended header has a wrong value for ${JSON.stringify(key)}`);
    values.set(key, value);
    at = end;
  }
  return values;
}

function check(layer) {
  let extended = null;
  let at = 0;
  for (;;) {
    if (at + 2 * BLOCK > layer.length) refuse('damaged', 'the layer has no end');
    if (isZero(layer.subarray(at, at + BLOCK))) break;
    const header = headerAt(layer, at);
    const data = at + BLOCK;
    const next = data + Math.ceil(header.size / BLOCK) * BLOCK;
    if (next > layer.length) refuse('damaged', `the layer is cut in the entry at byte ${at}`);
    if (header.type === EXTENDED) {
      if (extended) refuse('form', `the extended header at byte ${at} follows another one`);
      extended = extendedHeader(layer.subarray(data, data + header.size));
    } else {
      // GNU tar takes such a file for a folder. A prefix and an empty name make such a name too.
      const name = extended?.get('path') ?? (header.prefix === '' ? header.name : `${header.prefix}/${header.name}`);
      if (header.type === FILE && name.endsWith('/')) refuse('form', `the file at byte ${at} has the name of a folder`);
      extended = null;
    }
    at = next;
  }
  if (extended) refuse('form', 'the last extended header has no entry');
  // GNU tar stops at the end mark without a word. Another reader may go on.
  if (!isZero(layer.subarray(at))) refuse('damaged', 'the layer has data after its end');
}

try {
  let layer = readFileSync(process.argv[2]);
  // Docker's containerd store saves a layer as it was pushed, compressed.
  if (layer[0] === 0x1f && layer[1] === 0x8b) layer = gunzipSync(layer);
  check(layer);
} catch (error) {
  if (error instanceof Refusal) {
    console.log(error.message);
    process.exitCode = 3;
  } else {
    console.error(error.message);
    process.exitCode = 2;
  }
}
