import { Sha256, hash, hex, unhex } from './sha256.js';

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

/** A local color draft becomes one schema-1 theme.json; no implicit images or fonts. */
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
    license: { name: themeText(draft.license?.name, 512), text: themeText(draft.license?.text, 16 * 1024, true) },
    colors, background: { mode, blurLevel, darkMaskPercent }, resources: [],
  };
  const bytes = utf8.encode(JSON.stringify(manifest));
  requireValue(bytes.length > 0 && bytes.length <= 64 * 1024, 'QUOTA_EXCEEDED');
  return bytes;
}

/** ZIP32 stored profile matches the native validator, including its exact local/central headers. */
export function themePackage(manifestBytes) {
  requireValue(manifestBytes instanceof Uint8Array && manifestBytes.length > 0 && manifestBytes.length <= 64 * 1024, 'INVALID_INPUT');
  const name = utf8.encode('theme.json');
  let crc = 0xffffffff;
  for (const value of manifestBytes) {
    crc ^= value;
    for (let bit = 0; bit < 8; bit++) crc = crc >>> 1 ^ (crc & 1 ? 0xedb88320 : 0);
  }
  crc = (crc ^ 0xffffffff) >>> 0;
  const local = new Uint8Array(30 + name.length), central = new Uint8Array(46 + name.length), end = new Uint8Array(22);
  const a = new DataView(local.buffer), b = new DataView(central.buffer), c = new DataView(end.buffer);
  a.setUint32(0, 0x04034b50, true); a.setUint16(4, 10, true); a.setUint16(6, 0x0800, true); a.setUint16(12, 0x21, true);
  a.setUint32(14, crc, true); a.setUint32(18, manifestBytes.length, true); a.setUint32(22, manifestBytes.length, true); a.setUint16(26, name.length, true); local.set(name, 30);
  b.setUint32(0, 0x02014b50, true); b.setUint16(4, 20, true); b.setUint16(6, 10, true); b.setUint16(8, 0x0800, true); b.setUint16(14, 0x21, true);
  b.setUint32(16, crc, true); b.setUint32(20, manifestBytes.length, true); b.setUint32(24, manifestBytes.length, true); b.setUint16(28, name.length, true); central.set(name, 46);
  c.setUint32(0, 0x06054b50, true); c.setUint16(8, 1, true); c.setUint16(10, 1, true); c.setUint32(12, central.length, true); c.setUint32(16, local.length + manifestBytes.length, true);
  return new Blob([local, manifestBytes, central, end], { type: 'application/vnd.melox.theme+zip' });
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
