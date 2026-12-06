import { Sha256, hash, hashFile, hex, unhex } from './sha256.js';
export { hash, hashFile, hex, unhex };

export const FRAME_BYTES = 64 * 1024;
export const CHUNK_BYTES = 60 * 1024;
export const PAGE_BYTES = 6 * 1024 * 1024;
export const kinds = Object.freeze({ tracks: 1, albums: 2, artists: 3, playlists: 4, playlist_members: 5, album_tracks: 6, artist_tracks: 7 });
export const capabilityBits = Object.freeze({ upload_audio: 1, read_library: 2, write_playlists: 4, write_display_metadata: 8, upload_theme: 16 });
export const displayKinds = Object.freeze({ albums: 1, artists: 2 });
const issues = ['BUSY', 'CLOSED', 'EXPIRED', 'UNAUTHENTICATED', 'NOT_APPROVED', 'PERMISSION_DENIED', 'WRONG_TARGET', 'INVALID_INPUT', 'INCOMPATIBLE_SCHEMA', 'PAIRING_FAILED', 'PAIRING_LOCKED', 'RATE_LIMITED', 'CONFLICT', 'NOT_FOUND', 'INVALID_OFFSET', 'QUOTA_EXCEEDED', 'STORAGE_FULL', 'STORAGE_UNAVAILABLE', 'INTEGRITY_FAILED', 'UNSUPPORTED_TYPE', 'NOT_AUDIO', 'INTERRUPTED', 'RECOVERY_REQUIRED', 'IDENTITY_UNAVAILABLE', 'TRANSPORT_FAILED'];
const utf8 = new TextEncoder();
const decoder = new TextDecoder('utf-8', { fatal: true });

export class WireError extends Error {
  constructor(code = 'INVALID_INPUT', rejected = false) { super(code); this.name = 'CompanionError'; this.code = code; this.rejected = rejected; }
}

/** HTTP refusal bodies contain only a fixed issue, never arbitrary server text. */
export async function readHttpFailure(response) {
  let reader;
  try { reader = response.body.getReader({ mode: 'byob' }); }
  catch { await response.body?.cancel().catch(() => {}); throw new WireError('INCOMPATIBLE_BROWSER'); }
  let bytes = new Uint8Array(65), offset = 0;
  try {
    while (offset < bytes.length) {
      const result = await reader.read(bytes.subarray(offset));
      const count = result.value?.byteLength ?? 0;
      if (result.value) bytes = new Uint8Array(result.value.buffer);
      offset += count;
      if (result.done) break;
      requireValue(count > 0, 'INVALID_RESPONSE');
    }
    requireValue(offset > 0 && offset < 65, 'INVALID_RESPONSE');
    const code = decoder.decode(bytes.subarray(0, offset));
    requireValue(issues.includes(code), 'INVALID_RESPONSE');
    return new WireError(code, true);
  } finally { await reader.cancel().catch(() => {}); }
}
export function requireValue(value, code) { if (!value) throw new WireError(code); }
export function uuid(value) { requireValue(typeof value === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value)); return value; }
export function identifier(value) { requireValue(typeof value === 'string' && /^[A-Za-z0-9:_-]{1,128}$/.test(value)); return value; }
export function cursor(value) { requireValue(typeof value === 'string' && /^[A-Za-z0-9=_-]{1,512}$/.test(value)); return value; }
export function sameRevision(a, b) { return a?.catalogRevision === b?.catalogRevision && a?.rulesRevision === b?.rulesRevision; }
function uuidBytes(value) { uuid(value); return Uint8Array.from(value.replaceAll('-', '').match(/../g), part => parseInt(part, 16)); }
function bytesUuid(value) { const text = [...value].map(byte => byte.toString(16).padStart(2, '0')).join(''); return `${text.slice(0, 8)}-${text.slice(8, 12)}-${text.slice(12, 16)}-${text.slice(16, 20)}-${text.slice(20)}`; }
export function base64url(value) { return btoa(String.fromCharCode(...value)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, ''); }
export function unbase64url(value, length) {
  requireValue(typeof value === 'string' && /^[A-Za-z0-9_-]+$/.test(value) && value.length <= 2048);
  const bytes = Uint8Array.from(atob(value.replaceAll('-', '+').replaceAll('_', '/')), char => char.charCodeAt(0));
  requireValue((length == null || bytes.length === length) && base64url(bytes) === value);
  return bytes;
}

export class Writer {
  constructor() { this.bytes = new Uint8Array(FRAME_BYTES - 28); this.view = new DataView(this.bytes.buffer); this.offset = 0; }
  reserve(count) { requireValue(Number.isInteger(count) && count >= 0 && this.offset + count <= this.bytes.length); const at = this.offset; this.offset += count; return at; }
  int(value) { requireValue(Number.isInteger(value) && value >= -2147483648 && value <= 2147483647); this.view.setInt32(this.reserve(4), value, false); return this; }
  long(value) {
    requireValue(typeof value !== 'number' || Number.isSafeInteger(value));
    const number = BigInt(value); requireValue(number >= -(1n << 63n) && number < 1n << 63n);
    this.view.setBigInt64(this.reserve(8), number, false); return this;
  }
  bool(value) { this.bytes[this.reserve(1)] = value ? 1 : 0; return this; }
  raw(value) { requireValue(value instanceof Uint8Array); this.bytes.set(value, this.reserve(value.length)); return this; }
  uuid(value) { return this.raw(uuidBytes(value)); }
  optional(value, write) { this.bool(value != null); if (value != null) write.call(this, value); return this; }
  text(value, characters = 4096, bytes = 16 * 1024) {
    requireValue(typeof value === 'string' && value.length <= characters && !value.includes('\0') && !/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(value));
    const encoded = utf8.encode(value); requireValue(encoded.length <= bytes); return this.int(encoded.length).raw(encoded);
  }
  id(value) { identifier(value); return this.text(value, 128, 128); }
  cursor(value) { cursor(value); return this.text(value, 512, 512); }
  revision(value) { return this.long(value.catalogRevision).long(value.rulesRevision); }
  scope(value) { return this.raw(unhex(value.target)).uuid(value.sessionId).raw(value.bearer); }
  ids(values) { requireValue(Array.isArray(values) && values.length >= 1 && values.length <= 100); this.int(values.length); values.forEach(value => this.id(value)); return this; }
  declaration(value) { return this.int(value.kind).text(value.name, 510, 1024).text(value.mediaType, 128, 128).long(value.size).raw(value.sha256).long(value.revision ?? 0n); }
  playlist(edit) {
    const type = { create: 1, rename: 2, delete: 3, add: 4, remove: 5, move: 6 }[edit.type]; requireValue(type); this.int(type);
    if (type <= 2) { requireValue(edit.name.trim() && [...edit.name].length <= 80); this.text(edit.name); }
    else if (type === 3) this.bool(edit.confirmed);
    else if (type === 4) this.ids(edit.trackIds);
    else if (type === 5) this.id(edit.memberId).bool(edit.confirmed);
    else this.id(edit.memberId).long(edit.destinationOrdinal);
    return this;
  }
  display(patch) { this.int({ rename: 1, add: 2, remove: 3 }[patch.type]); if (patch.type === 'rename') this.text(patch.name); else this.ids(patch.trackIds); return this; }
  finish() { return this.bytes.slice(0, this.offset); }
}

export function frame(type, requestId, body) {
  const writer = new Writer(); body?.(writer);
  const payload = writer.finish();
  const result = new Uint8Array(28 + payload.length); const view = new DataView(result.buffer);
  view.setUint32(0, 0x4d585452, false); view.setUint16(4, 3, false); result[6] = type;
  result.set(uuidBytes(requestId), 8); view.setInt32(24, payload.length, false); result.set(payload, 28);
  return result;
}

export function requestFrame(type, requestId, scope, values = {}) {
  return frame(type, requestId, writer => {
    if (type === 1) writer.raw(unhex(values.target)).uuid(values.sessionId).text(values.code, 8, 8).int(values.capabilities);
    else if (type === 2) writer.raw(unhex(values.target)).uuid(values.sessionId);
    else {
      writer.scope(scope);
      if (type === 3) writer.int(values.kind).optional(values.viewId, writer.uuid).optional(values.revision, writer.long).optional(values.libraryRevision, writer.revision).optional(values.cursor, writer.cursor).optional(values.parentId, writer.id).text(values.query ?? '').int(100);
      else if (type === 4) writer.id(values.playlistId).long(values.revision).optional(values.libraryRevision, writer.revision).playlist(values.edit);
      else if (type === 5) writer.int(values.kind).id(values.entityId).long(values.revision).revision(values.libraryRevision).display(values.patch);
      else if (type === 6) writer.uuid(values.previewId).long(values.revision).bool(true);
      else if (type === 7) writer.declaration(values);
      else if (type === 8) writer.uuid(values.ticket).long(values.offset).int(values.bytes.length).raw(values.bytes);
      else if (type === 9 || type === 10) writer.uuid(values.ticket);
      else if (type === 11) writer.int(values.kind).id(values.entityId);
      else if (type === 12) writer.uuid(values.operationId).int(values.kind).raw(values.payloadHash);
      else if (type === 13) writer.int(values.kind).uuid(values.viewId);
      else throw new WireError('INVALID_INPUT');
    }
  });
}

export function operationHash(kind, requestId, scope, peer, values) {
  const writer = new Writer().int(2).int(kind).raw(unhex(scope.target)).raw(unhex(peer)).uuid(requestId);
  if (kind === 1 || kind === 2) writer.declaration(values);
  else if (kind === 3) writer.id(values.playlistId).long(values.revision).optional(values.libraryRevision, writer.revision).playlist(values.edit);
  else if (kind === 4) writer.uuid(values.previewId).long(values.revision).bool(true);
  else throw new WireError();
  return hash(writer.finish());
}

const themeColors = ['background', 'surface', 'surfaceRaised', 'surfacePressed', 'textPrimary', 'textSecondary', 'accent', 'error', 'focus', 'disabledText'];
export const themeIconRoles = Object.freeze(['play', 'pause', 'previous', 'next', 'menu', 'back', 'lyrics', 'favorite', 'queue']);
const THEME_PACKAGE_BYTES = 16 * 1024 * 1024;
const THEME_UNPACKED_BYTES = 32 * 1024 * 1024;
const PNG_SIGNATURE = [137, 80, 78, 71, 13, 10, 26, 10];
const PNG_CHUNKS = new Set(['IHDR', 'PLTE', 'tRNS', 'IDAT', 'IEND', 'pHYs', 'sRGB', 'gAMA', 'cHRM', 'bKGD', 'sBIT']);
const iconRecords = new WeakMap();
const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
  let crc = value;
  for (let bit = 0; bit < 8; bit++) crc = crc >>> 1 ^ (crc & 1 ? 0xedb88320 : 0);
  return crc >>> 0;
});

class Crc32 {
  constructor() { this.value = 0xffffffff; }
  update(bytes) { for (const value of bytes) this.value = crcTable[(this.value ^ value) & 255] ^ this.value >>> 8; return this; }
  digest() { return (this.value ^ 0xffffffff) >>> 0; }
}

/** Buffered reads keep thousands of small PNG chunks within one bounded file window. */
class ThemeFileBytes {
  constructor(file, signal) {
    this.file = file; this.signal = signal; this.position = 0; this.loaded = 0;
    this.buffer = new Uint8Array(); this.at = 0; this.sha = new Sha256(); this.crc = new Crc32();
  }
  async read(count) {
    this.signal?.throwIfAborted();
    requireValue(Number.isInteger(count) && count >= 0 && count <= CHUNK_BYTES && count <= this.file.size - this.position, 'INVALID_ICON');
    const result = new Uint8Array(count);
    let copied = 0;
    while (copied < count) {
      if (this.at === this.buffer.length) {
        const wanted = Math.min(CHUNK_BYTES, this.file.size - this.loaded);
        this.buffer = new Uint8Array(await this.file.slice(this.loaded, this.loaded + wanted).arrayBuffer());
        this.signal?.throwIfAborted(); requireValue(this.buffer.length === wanted && wanted > 0, 'INTEGRITY_FAILED');
        this.sha.update(this.buffer); this.crc.update(this.buffer); this.loaded += wanted; this.at = 0;
      }
      const size = Math.min(count - copied, this.buffer.length - this.at);
      result.set(this.buffer.subarray(this.at, this.at + size), copied);
      this.at += size; copied += size; this.position += size;
    }
    return result;
  }
}

async function pngIconInfo(file, signal) {
  const input = new ThemeFileBytes(file, signal), signature = await input.read(8);
  requireValue(signature.every((value, index) => value === PNG_SIGNATURE[index]), 'UNSUPPORTED_TYPE');
  const seen = new Set(); let chunks = 0, width = 0, height = 0, dataBytes = 0, ended = false;
  while (input.position < file.size) {
    signal?.throwIfAborted(); requireValue(++chunks <= 4096 && file.size - input.position >= 12, 'INVALID_ICON');
    const start = input.position, header = await input.read(8), view = new DataView(header.buffer);
    const length = view.getUint32(0, false), typeBytes = header.subarray(4), type = String.fromCharCode(...typeBytes);
    requireValue(PNG_CHUNKS.has(type), 'UNSUPPORTED_TYPE');
    requireValue(length <= file.size - input.position - 4 && (type === 'IDAT' || !seen.has(type)), 'INVALID_ICON');
    requireValue(type === 'IHDR' ? start === 8 && length === 13 : width > 0 && height > 0, 'INVALID_ICON');
    if (type === 'IEND') requireValue(length === 0 && dataBytes > 0 && input.position + 4 === file.size, 'INVALID_ICON');
    seen.add(type);
    const crc = new Crc32().update(typeBytes); let remaining = length, ihdr = null;
    while (remaining > 0) {
      const part = await input.read(Math.min(CHUNK_BYTES, remaining)); crc.update(part); remaining -= part.length;
      if (type === 'IHDR') ihdr = part;
    }
    const actual = new DataView((await input.read(4)).buffer).getUint32(0, false);
    requireValue(crc.digest() === actual, 'INTEGRITY_FAILED');
    if (type === 'IHDR') {
      const fields = new DataView(ihdr.buffer);
      width = fields.getUint32(0, false); height = fields.getUint32(4, false);
      requireValue(width >= 1 && height >= 1 && width <= 256 && height <= 256, 'INVALID_ICON');
      const depths = { 0: [1, 2, 4, 8, 16], 2: [8, 16], 3: [1, 2, 4, 8], 4: [8, 16], 6: [8, 16] };
      requireValue(depths[ihdr[9]]?.includes(ihdr[8]) && ihdr[10] === 0 && ihdr[11] === 0 && ihdr[12] <= 1, 'INVALID_ICON');
    }
    if (type === 'IDAT') dataBytes += length;
    if (type === 'IEND') {
      requireValue(length === 0 && dataBytes > 0 && input.position === file.size, 'INVALID_ICON'); ended = true;
    }
  }
  requireValue(ended && input.loaded === file.size, 'INVALID_ICON');
  return { width, height, sha256: hex(input.sha.digest()), crc32: input.crc.digest() };
}

async function validateIconPixels(file, info, signal) {
  requireValue(typeof globalThis.createImageBitmap === 'function', 'INCOMPATIBLE_BROWSER');
  let bitmap = null, canvas = null;
  try {
    signal?.throwIfAborted(); bitmap = await globalThis.createImageBitmap(file); signal?.throwIfAborted();
    requireValue(bitmap.width === info.width && bitmap.height === info.height, 'INVALID_ICON');
    canvas = typeof globalThis.OffscreenCanvas === 'function' ? new OffscreenCanvas(info.width, info.height) : globalThis.document?.createElement('canvas');
    requireValue(canvas, 'INCOMPATIBLE_BROWSER'); canvas.width = info.width; canvas.height = info.height;
    const context = canvas.getContext('2d', { alpha: true, willReadFrequently: true }); requireValue(context, 'INCOMPATIBLE_BROWSER');
    context.drawImage(bitmap, 0, 0);
    const pixels = context.getImageData(0, 0, info.width, info.height).data;
    requireValue(pixels.length === info.width * info.height * 4, 'INVALID_ICON');
    let opaque = false, transparent = false;
    for (let index = 3; index < pixels.length; index += 4) {
      if ((index & 1023) === 3) signal?.throwIfAborted();
      if (pixels[index] === 255) opaque = true;
      if (pixels[index] === 0) transparent = true;
    }
    requireValue(opaque && transparent, 'INVALID_ICON');
  } catch (error) {
    signal?.throwIfAborted(); if (error instanceof WireError) throw error; throw new WireError('INVALID_ICON');
  } finally { bitmap?.close(); if (canvas) { canvas.width = 0; canvas.height = 0; } }
}

/** The original File remains the draft identity; only verified metadata is published. */
export async function validateThemeIcon(file, license, signal) {
  requireValue(typeof File === 'function' && file instanceof File && file.size >= 33 && file.size <= THEME_PACKAGE_BYTES, 'INVALID_ICON');
  const notice = themeNotice(license), info = await pngIconInfo(file, signal), previous = iconRecords.get(file);
  if (!previous || previous.sha256 !== info.sha256 || previous.width !== info.width || previous.height !== info.height) await validateIconPixels(file, info, signal);
  signal?.throwIfAborted(); iconRecords.set(file, info);
  return Object.freeze({ file, sha256: info.sha256, width: info.width, height: info.height, license: Object.freeze(notice) });
}

function themeNotice(license) {
  requireValue(license && typeof license === 'object', 'INVALID_INPUT');
  return { name: themeText(license.name, 512), text: themeText(license.text, 16 * 1024, true) };
}

function themeIconEntries(icons = {}) {
  requireValue(icons && typeof icons === 'object' && !Array.isArray(icons) && Object.keys(icons).every(role => themeIconRoles.includes(role)), 'INVALID_ICON');
  return themeIconRoles.filter(role => Object.hasOwn(icons, role)).map(role => {
    const value = icons[role], record = value && iconRecords.get(value.file);
    requireValue(record && value.sha256 === record.sha256 && value.width === record.width && value.height === record.height &&
      value.file.size >= 33 && value.file.size <= THEME_PACKAGE_BYTES, 'INVALID_ICON');
    return { role, value, record, path: `icons/${role}.png`, id: `icon.${role}`, license: themeNotice(value.license) };
  });
}
function themeText(value, maximum, multiline = false) {
  requireValue(typeof value === 'string' && value.trim().length > 0 && value.length <= maximum, 'INVALID_INPUT');
  requireValue(!/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/u.test(value), 'INVALID_INPUT');
  requireValue(![...value].some(character => {
    const code = character.codePointAt(0);
    return (code < 32 || code >= 127 && code <= 159) && !(multiline && (code === 10 || code === 9));
  }), 'INVALID_INPUT');
  return value;
}
function luminance(color) {
  const channels = [1, 3, 5].map(index => parseInt(color.slice(index, index + 2), 16) / 255)
    .map(value => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4);
  return channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722;
}
function contrast(first, second) {
  const a = luminance(first), b = luminance(second);
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

/** Colors and selected licensed icon files become one static schema-1 manifest. */
export function themeManifest(draft, operationId) {
  uuid(operationId);
  requireValue(draft && draft.colors && Object.keys(draft.colors).length === themeColors.length, 'INVALID_INPUT');
  const colors = Object.fromEntries(themeColors.map(key => {
    const value = draft.colors[key];
    requireValue(typeof value === 'string' && /^#[0-9a-fA-F]{6}$/.test(value), 'INVALID_INPUT');
    return [key, value.toLowerCase()];
  }));
  for (const surface of ['background', 'surface', 'surfaceRaised', 'surfacePressed']) {
    requireValue(['textPrimary', 'textSecondary', 'error', 'disabledText'].every(key => contrast(colors[key], colors[surface]) >= 4.5) &&
      ['accent', 'focus'].every(key => contrast(colors[key], colors[surface]) >= 3), 'UNREADABLE_PALETTE');
  }
  const mode = draft.background ?? 'default', blurLevel = draft.blurLevel ?? 0, darkMaskPercent = draft.darkMaskPercent ?? 50;
  requireValue(['default', 'black', 'coverBlur', 'fluid'].includes(mode) && Number.isInteger(blurLevel) && blurLevel >= 0 && blurLevel <= 20 &&
    Number.isInteger(darkMaskPercent) && darkMaskPercent >= 0 && darkMaskPercent <= 100, 'INVALID_INPUT');
  const manifest = {
    schemaVersion: 1, id: `web.${operationId}`, displayName: themeText(draft.name, 512), author: themeText(draft.author, 512),
    license: themeNotice(draft.license),
    colors, background: { mode, blurLevel, darkMaskPercent }, resources: [],
  };
  const icons = themeIconEntries(draft.icons);
  if (icons.length) {
    manifest.icons = Object.fromEntries(icons.map(entry => [entry.role, entry.id]));
    manifest.resources = icons.map(entry => ({ id: entry.id, path: entry.path, kind: 'image', mediaType: 'image/png',
      byteCount: entry.value.file.size, sha256: entry.record.sha256, license: entry.license }));
  }
  const bytes = utf8.encode(JSON.stringify(manifest));
  requireValue(bytes.length > 0 && bytes.length <= 64 * 1024, 'QUOTA_EXCEEDED');
  return bytes;
}

/** ZIP32 stored profile matches the native validator, including its exact local/central headers. */
export function themePackage(manifestBytes, icons = {}, signal = null) {
  requireValue(manifestBytes instanceof Uint8Array && manifestBytes.length > 0 && manifestBytes.length <= 64 * 1024, 'INVALID_INPUT');
  const entries = [{ path: 'theme.json', data: manifestBytes, size: manifestBytes.length, crc: new Crc32().update(manifestBytes).digest() },
    ...themeIconEntries(icons).map(entry => ({ path: entry.path, data: entry.value.file, size: entry.value.file.size, crc: entry.record.crc32 }))];
  const locals = [], centrals = []; let offset = 0, unpacked = 0, centralBytes = 0;
  for (const entry of entries) {
    signal?.throwIfAborted();
    const name = utf8.encode(entry.path), local = new Uint8Array(30 + name.length), central = new Uint8Array(46 + name.length);
    const a = new DataView(local.buffer), b = new DataView(central.buffer);
    a.setUint32(0, 0x04034b50, true); a.setUint16(4, 10, true); a.setUint16(6, 0x0800, true); a.setUint16(12, 0x21, true);
    a.setUint32(14, entry.crc, true); a.setUint32(18, entry.size, true); a.setUint32(22, entry.size, true); a.setUint16(26, name.length, true); local.set(name, 30);
    b.setUint32(0, 0x02014b50, true); b.setUint16(4, 20, true); b.setUint16(6, 10, true); b.setUint16(8, 0x0800, true); b.setUint16(14, 0x21, true);
    b.setUint32(16, entry.crc, true); b.setUint32(20, entry.size, true); b.setUint32(24, entry.size, true); b.setUint16(28, name.length, true); b.setUint32(42, offset, true); central.set(name, 46);
    locals.push(local, entry.data); centrals.push(central); offset += local.length + entry.size; unpacked += entry.size; centralBytes += central.length;
    requireValue(unpacked <= THEME_UNPACKED_BYTES && offset + centralBytes + 22 <= THEME_PACKAGE_BYTES, 'QUOTA_EXCEEDED');
  }
  signal?.throwIfAborted();
  const end = new Uint8Array(22), c = new DataView(end.buffer);
  c.setUint32(0, 0x06054b50, true); c.setUint16(8, entries.length, true); c.setUint16(10, entries.length, true); c.setUint32(12, centralBytes, true); c.setUint32(16, offset, true);
  return new Blob([...locals, ...centrals, end], { type: 'application/vnd.melox.theme+zip' });
}

class Reader {
  constructor(bytes) { this.bytes = bytes; this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.length); this.offset = 0; }
  reserve(count) { requireValue(Number.isInteger(count) && count >= 0 && this.offset + count <= this.bytes.length); const at = this.offset; this.offset += count; return at; }
  raw(count) { return this.bytes.subarray(this.reserve(count), this.offset); }
  int() { return this.view.getInt32(this.reserve(4), false); }
  long() { return this.view.getBigInt64(this.reserve(8), false); }
  positive() { const value = this.long(); requireValue(value >= 0n); return value; }
  bool() { const value = this.bytes[this.reserve(1)]; requireValue(value === 0 || value === 1); return value === 1; }
  uuid() { return bytesUuid(this.raw(16)); }
  optional(read) { return this.bool() ? read.call(this) : null; }
  text(characters = 4096, bytes = 16 * 1024) { const count = this.int(); requireValue(count >= 0 && count <= bytes); const value = decoder.decode(this.raw(count)); requireValue(value.length <= characters && !value.includes('\0')); return value; }
  id() { return identifier(this.text(128, 128)); }
  cursor() { return cursor(this.text(512, 512)); }
  revision() { return { catalogRevision: this.positive(), rulesRevision: this.positive() }; }
  row() {
    const type = this.int();
    if (type === 1) { const value = { type, id: this.id(), title: this.text(), artist: this.text(), album: this.text(), durationMs: this.optional(this.positive), available: this.bool() }; requireValue(value.durationMs == null || value.durationMs > 0n); return { ...value, subtitle: [value.artist, value.album].filter(Boolean).join(' · ') }; }
    if (type === 2) return { type, id: this.id(), title: this.text(), subtitle: this.text(), memberCount: this.positive(), revision: this.positive() };
    if (type === 3) return { type, id: this.id(), title: this.text(), automatic: this.bool(), revision: this.positive(), memberCount: this.positive() };
    if (type === 4) return { type, id: this.id(), ordinal: this.positive(), trackId: this.optional(this.id), title: this.text(), subtitle: this.text(), available: this.bool() };
    throw new WireError();
  }
  receipt() {
    const value = { operationId: this.uuid(), kind: this.int(), target: hex(this.raw(32)), peer: hex(this.raw(32)), payloadHash: hex(this.raw(32)), result: this.int(), revision: this.positive(), resultId: this.optional(this.id), actualBytes: this.optional(this.positive) };
    requireValue(value.kind >= 1 && value.kind <= 4 && value.result === value.kind);
    if (value.kind <= 2) requireValue(value.resultId != null && value.actualBytes > 0n && value.actualBytes <= BigInt(value.kind === 1 ? 1024 ** 3 : 16 * 1024 ** 2));
    else requireValue(value.actualBytes == null);
    return value;
  }
  displayState() { const value = { kind: this.int(), id: this.id(), revision: this.positive(), libraryRevision: this.revision(), name: this.text(), memberCount: this.positive() }; requireValue(value.kind === 1 || value.kind === 2); requireValue(value.revision === value.libraryRevision.catalogRevision); return value; }
  displayPatch() { const type = this.int(); if (type === 1) return { type: 'rename', name: this.text() }; requireValue(type === 2 || type === 3); const count = this.int(); requireValue(count >= 1 && count <= 100); return { type: type === 2 ? 'add' : 'remove', trackIds: Array.from({ length: count }, () => this.id()) }; }
  end() { requireValue(this.offset === this.bytes.length); }
}

export function decodeFrame(bytes) {
  requireValue(bytes.length >= 28 && bytes.length <= FRAME_BYTES);
  const header = new DataView(bytes.buffer, bytes.byteOffset, 28);
  requireValue(header.getUint32(0, false) === 0x4d585452 && header.getUint16(4, false) === 3 && bytes[7] === 0 && header.getInt32(24, false) === bytes.length - 28);
  const type = bytes[6], requestId = bytesUuid(bytes.subarray(8, 24));
  const reader = new Reader(bytes.subarray(28));
  let value = {};
  if (type === 64) value = { target: hex(reader.raw(32)), sessionId: reader.uuid(), remainingMs: reader.positive() };
  else if (type === 65 || type === 74) value = {};
  else if (type === 66) { value = { bearer: reader.raw(32).slice(), capabilities: reader.int(), remainingMs: reader.positive() }; requireValue(value.capabilities > 0 && (value.capabilities & 31) === value.capabilities); }
  else if (type === 67) value = { kind: reader.int(), viewId: reader.uuid(), revision: reader.positive(), libraryRevision: reader.revision(), totalCount: reader.positive(), firstOrdinal: reader.positive(), rowCount: reader.int(), nextCursor: reader.optional(reader.cursor) };
  else if (type === 68) value = { viewId: reader.uuid(), revision: reader.positive(), ordinal: reader.positive(), row: reader.row() };
  else if (type === 69) value = { viewId: reader.uuid(), revision: reader.positive(), rowCount: reader.int(), encodedBytes: reader.positive(), streamHash: hex(reader.raw(32)) };
  else if (type === 70) value = { previewId: reader.uuid(), kind: reader.int(), id: reader.id(), revision: reader.positive(), name: reader.text(), proposedName: reader.text(), patch: reader.displayPatch(), libraryRevision: reader.revision(), memberCount: reader.positive() };
  else if (type === 71) value = { ticket: reader.uuid() };
  else if (type === 72) value = { ticket: reader.uuid(), nextOffset: reader.positive() };
  else if (type === 73) value = { receipt: reader.receipt(), replay: reader.bool() };
  else if (type === 75) { const issue = issues[reader.int()]; requireValue(issue); value = { issue }; }
  else if (type === 76) value = reader.displayState();
  else if (type === 77) value = { receipt: reader.optional(reader.receipt) };
  else throw new WireError('INCOMPATIBLE_SCHEMA');
  reader.end(); return { type, requestId, ...value };
}

/** BYOB keeps reads bounded by one native frame even if the network coalesces pages. */
class FrameStream {
  constructor(body) { try { this.reader = body.getReader({ mode: 'byob' }); } catch { throw new WireError('INCOMPATIBLE_BROWSER'); } this.total = 0; }
  async fill(bytes, offset = 0) {
    while (offset < bytes.length) {
      const result = await this.reader.read(bytes.subarray(offset));
      const count = result.value?.byteLength ?? 0;
      requireValue(count > 0, 'INCOMPLETE_RESPONSE');
      bytes = new Uint8Array(result.value.buffer);
      offset += count;
      requireValue(!result.done || offset === bytes.length, 'INCOMPLETE_RESPONSE');
    }
    return bytes;
  }
  async frame() {
    const header = await this.fill(new Uint8Array(28));
    const view = new DataView(header.buffer); const length = view.getInt32(24, false);
    requireValue(length >= 0 && length <= FRAME_BYTES - 28);
    let bytes = new Uint8Array(28 + length); bytes.set(header);
    if (length) bytes = await this.fill(bytes, 28);
    this.total += bytes.length; requireValue(this.total <= PAGE_BYTES, 'QUOTA_EXCEEDED');
    return { raw: bytes, data: decodeFrame(bytes) };
  }
  async end() { const result = await this.reader.read(new Uint8Array(1)); requireValue(result.done && !result.value?.length, 'INVALID_RESPONSE'); }
  async close() { await this.reader.cancel().catch(() => {}); }
}

export async function readResponse(response, expectedId, expectedKind = null) {
  const stream = new FrameStream(response.body);
  try {
    const first = await stream.frame(); const begin = first.data;
    requireValue(begin.requestId === expectedId, 'WRONG_TARGET');
    if (begin.type === 75) { await stream.end(); throw new WireError(begin.issue, true); }
    if (begin.type !== 67) { await stream.end(); return begin; }
    requireValue(begin.kind >= 1 && begin.kind <= 7 && (expectedKind == null || begin.kind === expectedKind));
    requireValue(begin.rowCount >= 0 && begin.rowCount <= 100 && begin.totalCount >= begin.firstOrdinal && BigInt(begin.rowCount) <= begin.totalCount - begin.firstOrdinal);
    const digest = new Sha256().update(first.raw); const rows = [];
    let encoded = first.raw.length;
    for (let index = 0; index < begin.rowCount; index++) {
      const frame = await stream.frame(); const item = frame.data;
      requireValue(item.type === 68 && item.requestId === expectedId && item.viewId === begin.viewId && item.revision === begin.revision && item.ordinal === begin.firstOrdinal + BigInt(index), 'CONFLICT');
      const rowKind = begin.kind === 2 || begin.kind === 3 ? 2 : begin.kind === 4 ? 3 : begin.kind === 5 ? 4 : 1;
      requireValue(item.row.type === rowKind && (rowKind !== 2 || item.row.revision === begin.libraryRevision.catalogRevision), 'CONFLICT');
      digest.update(frame.raw); encoded += frame.raw.length; rows.push(item.row);
    }
    const end = (await stream.frame()).data;
    requireValue(end.type === 69 && end.requestId === expectedId && end.viewId === begin.viewId && end.revision === begin.revision && end.rowCount === rows.length && end.encodedBytes === BigInt(encoded) && end.streamHash === hex(digest.digest()), 'INTEGRITY_FAILED');
    await stream.end();
    return { ...begin, rows };
  } finally { await stream.close(); }
}

export function signedMessage(fields) {
  const writer = new Writer();
  fields.forEach(value => writer.text(value, 1024, 1024));
  return writer.finish();
}
