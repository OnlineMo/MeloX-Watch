import { hash, hashFile, hex, unhex, WireError, requireValue, uuid, base64url, unbase64url, capabilityBits, kinds, displayKinds, requestFrame, readResponse, readHttpFailure, signedMessage, operationHash, sameRevision, themeManifest, themePackage, validateThemeIcon, CHUNK_BYTES } from './wire.js';
export { WireError, themeManifest, sameRevision, validateThemeIcon };

const ZERO_UUID = '00000000-0000-0000-0000-000000000000';
const algorithm = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };
const mimeTypes = { mp3: 'audio/mpeg', wav: 'audio/wav', flac: 'audio/flac', m4a: 'audio/mp4', mp4: 'audio/mp4', aac: 'audio/aac', ogg: 'audio/ogg', opus: 'audio/ogg', aiff: 'audio/x-aiff', aif: 'audio/x-aiff', ape: 'audio/x-ape', dsf: 'audio/x-dsf', dff: 'audio/x-dff' };
const qualificationIssues = ['UNAUTHENTICATED', 'EXPIRED', 'WRONG_TARGET', 'CLOSED', 'NOT_APPROVED'];
function uncertain(code, error) {
  const failure = new WireError(code);
  if (qualificationIssues.includes(error?.qualificationIssue ?? error?.code)) failure.qualificationIssue = error.qualificationIssue ?? error.code;
  return failure;
}

function localHost(value) {
  if (value === 'localhost') return true;
  const host = value.replace(/^\[|\]$/g, '').toLowerCase();
  const parts = host.split('.');
  if (parts.length === 4 && parts.every(part => /^\d{1,3}$/.test(part) && Number(part) <= 255)) {
    const [a, b] = parts.map(Number);
    return a === 127 || a === 10 || a === 172 && b >= 16 && b <= 31 || a === 192 && b === 168 || a === 169 && b === 254;
  }
  if (/^::1$/.test(host)) return true;
  if (!/^[0-9a-f:]+$/.test(host)) return false;
  const first = parseInt(host.split(':')[0], 16);
  return first >= 0xfc00 && first <= 0xfdff || first >= 0xfe80 && first <= 0xfebf;
}

export function localRuntime(environment = globalThis) {
  return environment.isSecureContext === true && environment.location?.protocol === 'https:' &&
    localHost(environment.location.hostname) && !!environment.crypto?.subtle &&
    typeof environment.crypto.randomUUID === 'function' && typeof environment.AbortSignal?.any === 'function';
}

async function delay(ms, signal) {
  signal.throwIfAborted();
  await new Promise((resolve, reject) => {
    const cancel = () => { clearTimeout(timer); signal.removeEventListener('abort', cancel); reject(signal.reason); };
    const timer = setTimeout(() => { signal.removeEventListener('abort', cancel); resolve(); }, ms);
    signal.addEventListener('abort', cancel, { once: true });
  });
}

/** A trusted local page owns one nonexportable key and one actual request until retirement. */
export class BrowserClient {
  constructor() {
    this.origin = location.origin;
    this.key = null; this.spki = null; this.peer = null; this.scope = null;
    this.opening = null; this.challenge = null; this.sequence = 0n; this.capabilities = 0;
    this.deadline = 0; this.tokenDeadline = 0; this.active = null; this.activeAbort = null;
    this.closing = null; this.view = null; this.uploads = new Map(); this.mutations = new Map(); this.displayPreview = null; this.recoveryRequired = false;
    this.pairDispatched = false;
  }
  get configured() { return localRuntime(); }
  get needsRecovery() { this.expireExitProof(); return this.recoveryRequired; }
  get activeSession() { return this.scope != null && !this.recoveryRequired && performance.now() < this.deadline; }
  get canQueryReceipts() { return this.scope != null && performance.now() < this.deadline; }
  get hasUnconfirmedMutation() { return [...this.mutations.values()].some(value => value.state === 'uncertain' && !value.detached); }
  canQueryMutation(operationId) {
    const entry = this.mutations.get(operationId);
    return this.canQueryReceipts && !!entry && !entry.detached && entry.expected.peer === this.peer && entry.expected.target === this.scope.target;
  }
  canQueryUpload(operationId) {
    const entry = this.uploads.get(operationId);
    return this.canQueryReceipts && !!entry && !entry.detached && entry.peer === this.peer && entry.target === this.scope.target;
  }
  canArchiveResult(operationId, kind) {
    const operationKind = { audio: 1, theme: 2, playlist: 3, display: 4 }[kind];
    if (!operationKind || this.needsRecovery) return false;
    const entry = (operationKind >= 3 ? this.mutations : this.uploads).get(operationId);
    return entry?.detached === true && (operationKind >= 3 ? entry.expected.kind : entry.kind) === operationKind;
  }
  archiveLocalResult(operationId, kind) {
    requireValue(this.canArchiveResult(operationId, kind), 'RESULT_UNCONFIRMED');
    const records = kind === 'playlist' || kind === 'display' ? this.mutations : this.uploads;
    const entry = records.get(operationId);
    if ('file' in entry) entry.file = null;
    if ('themeIcons' in entry) entry.themeIcons = null;
    records.delete(operationId);
  }

  async run(external, action, allowRecovery = false) {
    requireValue(this.configured, 'TRANSPORT_UNAVAILABLE');
    requireValue(this.active == null && this.closing == null, 'BUSY');
    this.expireExitProof();
    requireValue(!this.recoveryRequired || allowRecovery, 'RECOVERY_REQUIRED');
    const abort = new AbortController(); const signal = external ? AbortSignal.any([external, abort.signal]) : abort.signal;
    this.activeAbort = abort;
    const task = Promise.resolve().then(() => action(signal)); this.active = task;
    let result, failure;
    try { result = await task; }
    catch (error) { failure = error; }
    finally { if (this.active === task) { this.active = null; this.activeAbort = null; } }
    if (failure) {
      if (qualificationIssues.includes(failure.qualificationIssue ?? failure.code)) await this.disconnect().catch(() => {});
      throw failure;
    }
    return result;
  }

  async fetch(path, options, signal, timeout = 60_000, onSent = null) {
    requireValue(this.configured && location.origin === this.origin, 'WRONG_TARGET');
    signal?.throwIfAborted();
    onSent?.();
    const response = await globalThis.fetch(path, { ...options, signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(timeout)]) : AbortSignal.timeout(timeout), credentials: 'omit', cache: 'no-store', redirect: 'error', referrerPolicy: 'no-referrer' });
    if (!response.ok) throw await readHttpFailure(response);
    return response;
  }

  async exchange(bytes, requestId, signal, kind = null, method = 'POST', path = '/bridge/v1/request', onSent = null) {
    const key = this.key;
    requireValue(key && this.opening && this.challenge && (method === 'DELETE' || performance.now() < this.deadline), 'EXPIRED');
    const nonce = base64url(crypto.getRandomValues(new Uint8Array(16)));
    const sequence = String(++this.sequence); requireValue(this.sequence < 1n << 63n, 'EXPIRED');
    const bodyHash = hex(hash(bytes));
    const fields = ['MeloXBrowserBridge/1', method, path, this.origin, this.opening.target, this.opening.sessionId, this.peer, this.challenge.id, this.challenge.nonce, sequence, nonce, bodyHash];
    const signature = new Uint8Array(await crypto.subtle.sign(algorithm, key.privateKey, signedMessage(fields)));
    signal?.throwIfAborted(); requireValue(key === this.key, 'EXPIRED');
    const headers = {
      'Content-Type': 'application/octet-stream', 'X-MeloX-Bridge': '1', 'X-MeloX-Target': this.opening.target,
      'X-MeloX-Session': this.opening.sessionId, 'X-MeloX-Peer': this.peer, 'X-MeloX-Challenge': this.challenge.id,
      'X-MeloX-Sequence': sequence, 'X-MeloX-Nonce': nonce, 'X-MeloX-Body-SHA256': bodyHash,
      'X-MeloX-Signature': base64url(signature),
    };
    if (bytes[6] === 1) headers['X-MeloX-Public-Key'] = base64url(this.spki);
    const response = await this.fetch(path, { method, headers, body: bytes, ...(method === 'DELETE' ? { keepalive: true } : {}) }, signal, 60_000, onSent);
    if (method === 'DELETE') { requireValue(response.status === 204); return null; }
    if (response.headers.get('Content-Type')?.split(';')[0] !== 'application/octet-stream') {
      await response.body?.cancel().catch(() => {}); throw new WireError('INCOMPATIBLE_SCHEMA');
    }
    return readResponse(response, requestId, kind);
  }

  async authenticate(signal) {
    const requestId = crypto.randomUUID();
    const started = performance.now();
    const result = await this.exchange(requestFrame(2, requestId, null, this.opening), requestId, signal);
    requireValue(result.type === 66 && result.remainingMs > 0n && result.remainingMs <= 120000n && (result.capabilities & this.requested) === result.capabilities, 'PERMISSION_DENIED');
    if (this.capabilities && result.capabilities !== this.capabilities) { result.bearer.fill(0); throw new WireError('NOT_APPROVED'); }
    this.scope?.bearer.fill(0);
    this.scope = { target: this.opening.target, sessionId: this.opening.sessionId, bearer: result.bearer };
    this.capabilities = result.capabilities;
    this.tokenDeadline = Math.min(this.deadline, started + Number(result.remainingMs));
    requireValue(performance.now() < this.tokenDeadline, 'EXPIRED');
  }

  connect(input, { signal, onPeer } = {}) {
    return this.run(signal, async current => {
      requireValue(this.key == null && this.scope == null && typeof input.code === 'string' && /^\d{8}$/.test(input.code), 'INVALID_INPUT');
      requireValue(input.endpoint == null, 'WRONG_TARGET');
      requireValue(Array.isArray(input.permissions) && input.permissions.length > 0 && input.permissions.every(value => capabilityBits[value]), 'PERMISSION_DENIED');
      this.requested = input.permissions.reduce((mask, value) => mask | capabilityBits[value], 0);
      this.key = await crypto.subtle.generateKey({ ...algorithm, modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]) }, false, ['sign', 'verify']);
      this.spki = new Uint8Array(await crypto.subtle.exportKey('spki', this.key.publicKey)); requireValue(this.spki.length <= 1024);
      this.peer = hex(hash(this.spki));
      current.throwIfAborted();
      const observed = performance.now();
      const response = await this.fetch('/bridge/v1/hello', { method: 'GET' }, current, 10_000);
      let challengeId, nonce;
      try {
        requireValue(response.headers.get('X-MeloX-Bridge') === '1', 'INCOMPATIBLE_SCHEMA');
        challengeId = uuid(response.headers.get('X-MeloX-Challenge'));
        nonce = response.headers.get('X-MeloX-Challenge-Nonce'); unbase64url(nonce, 32);
      } catch (error) { await response.body?.cancel().catch(() => {}); throw error; }
      const opening = await readResponse(response, ZERO_UUID);
      requireValue(opening.type === 64 && opening.remainingMs > 0n && opening.remainingMs <= 600000n, 'EXPIRED');
      this.opening = opening; this.deadline = observed + Number(opening.remainingMs);
      this.challenge = { id: challengeId, nonce }; this.sequence = 0n;
      onPeer?.({ target: opening.target, peer: this.peer });
      const requestId = crypto.randomUUID();
      let result;
      try {
        result = await this.exchange(requestFrame(1, requestId, null, { ...opening, code: input.code, capabilities: this.requested }), requestId, current, null, 'POST', '/bridge/v1/request', () => { this.pairDispatched = true; });
      } catch (error) {
        // These complete native failures prove that this key was never enrolled.
        if (error.rejected && ['PAIRING_FAILED', 'PAIRING_LOCKED'].includes(error.code)) this.pairDispatched = false;
        throw error;
      }
      requireValue(result.type === 65, 'NOT_APPROVED');
      const end = Math.min(this.deadline, performance.now() + 90_000);
      while (performance.now() < end) {
        current.throwIfAborted(); requireValue(document.visibilityState === 'visible', 'CLOSED');
        try {
          await this.authenticate(current);
          return { target: opening.target, label: '本地手表', permissions: Object.keys(capabilityBits).filter(value => this.capabilities & capabilityBits[value]), expiresAt: Date.now() + Math.max(0, this.deadline - performance.now()) };
        } catch (error) { if (error.code !== 'NOT_APPROVED') throw error; }
        await delay(2_000, current);
      }
      throw new WireError('EXPIRED');
    }).catch(async error => { await this.disconnect().catch(() => {}); throw error; });
  }

  async authorized(capability, signal) {
    requireValue(this.scope && performance.now() < this.deadline, 'NOT_CONNECTED');
    if (this.tokenDeadline - performance.now() <= 60_000) await this.authenticate(signal);
    requireValue(this.capabilities & capabilityBits[capability], 'PERMISSION_DENIED'); return this.scope;
  }

  catalog(input, { signal } = {}) {
    return this.run(signal, async current => {
      const scope = await this.authorized('read_library', current);
      const kind = kinds[input.kind]; requireValue(kind);
      const key = `${kind}\0${input.query ?? ''}\0${input.parentId ?? ''}`;
      if (input.cursor == null && this.view) {
        const id = crypto.randomUUID();
        const closed = await this.exchange(requestFrame(13, id, scope, { kind: this.view.kind, viewId: this.view.viewId }), id, current);
        requireValue(closed.type === 74, 'RECOVERY_REQUIRED'); this.view = null;
      }
      requireValue(input.cursor == null || this.view?.key === key, 'CONFLICT');
      const values = { kind, query: input.query ?? '', parentId: input.parentId, cursor: input.cursor, ...(input.cursor ? { viewId: this.view.viewId, revision: this.view.revision, libraryRevision: this.view.libraryRevision } : {}) };
      const requestId = crypto.randomUUID();
      const page = await this.exchange(requestFrame(3, requestId, scope, values), requestId, current, kind);
      requireValue(page.type === 67 && (!values.viewId || page.viewId === values.viewId && page.revision === values.revision && sameRevision(page.libraryRevision, values.libraryRevision)), 'CONFLICT');
      this.view = { key, kind, viewId: page.viewId, revision: page.revision, libraryRevision: page.libraryRevision, parentId: input.parentId }; return page;
    });
  }

  validateReceipt(receipt, expected) {
    requireValue(receipt && receipt.operationId === expected.operationId && receipt.kind === expected.kind && receipt.target === expected.target && receipt.peer === expected.peer && receipt.payloadHash === expected.payloadHash && receipt.actualBytes === expected.actualBytes &&
      (expected.resultId == null || receipt.resultId === expected.resultId) && (expected.minimumRevision == null || receipt.revision >= expected.minimumRevision), 'INTEGRITY_FAILED'); return receipt;
  }

  upload(file, options = {}) {
    return this.run(options.signal, signal => this.uploadSelected(file, options, signal, 1));
  }

  async uploadSelected(file, options, signal, kind) {
      const capability = kind === 1 ? 'upload_audio' : 'upload_theme';
      const scope = await this.authorized(capability, signal); requireValue(options.target === scope.target, 'WRONG_TARGET');
      requireValue(file instanceof Blob && typeof file.name === 'string' && file.size >= 1 && file.size <= (kind === 1 ? 1024 ** 3 : 16 * 1024 ** 2) && [...file.name].length <= 255 && !/[\/\\\u0000-\u001f\u007f]/.test(file.name), 'INVALID_INPUT');
      const mediaType = kind === 1 ? mimeTypes[file.name.split('.').at(-1).toLowerCase()] : 'application/vnd.melox.theme+zip'; requireValue(mediaType, 'UNSUPPORTED_TYPE');
      const operationId = uuid(options.operationId);
      const values = { kind, name: file.name, size: file.size, mediaType, revision: 0n, sha256: await hashFile(file, signal) };
      const expected = { operationId, kind, target: scope.target, peer: this.peer, payloadHash: hex(operationHash(kind, operationId, scope, this.peer, values)), actualBytes: BigInt(file.size), manifestHash: options.manifestHash ?? null, themeIcons: options.themeIcons ?? null };
      const old = this.uploads.get(operationId);
      requireValue(!old || (old.complete || old.file === file) && old.payloadHash === expected.payloadHash && old.target === expected.target && old.peer === expected.peer, 'CONFLICT');
      for (const [id, item] of this.uploads) if (this.uploads.size >= 32 && item.complete) this.uploads.delete(id);
      requireValue(this.uploads.size < 32 || old, 'QUOTA_EXCEEDED'); this.uploads.set(operationId, expected);
      expected.file = file;
      let ticket = null, beginSent = false, finishSent = false, lastChunk = 0, lastProgress = 0;
      const completed = receipt => { const verified = this.validateReceipt(receipt, expected); expected.complete = true; expected.uncertain = false; expected.receipt = verified; expected.file = null; expected.themeIcons = null; return { committed: true, awaitingConfirmation: kind === 2, receipt: verified }; };
      try {
        const currentScope = await this.authorized(capability, signal);
        const begin = await this.exchange(requestFrame(7, operationId, currentScope, values), operationId, signal, null, 'POST', '/bridge/v1/request', () => { beginSent = true; });
        if (begin.type === 73) return completed(begin.receipt);
        requireValue(begin.type === 71); ticket = begin.ticket;
        let offset = 0;
        while (offset < file.size) {
          signal.throwIfAborted(); const bytes = new Uint8Array(await file.slice(offset, offset + CHUNK_BYTES).arrayBuffer()); signal.throwIfAborted();
          const active = await this.authorized(capability, signal); const id = crypto.randomUUID();
          if (lastChunk) await delay(Math.max(0, 34 - (performance.now() - lastChunk)), signal);
          lastChunk = performance.now();
          const accepted = await this.exchange(requestFrame(8, id, active, { ticket, offset, bytes }), id, signal);
          requireValue(accepted.type === 72 && accepted.ticket === ticket && accepted.nextOffset === BigInt(offset + bytes.length), 'INVALID_OFFSET');
          offset += bytes.length;
          if (performance.now() - lastProgress >= 100 || offset === file.size) { options.onProgress?.(offset); lastProgress = performance.now(); }
        }
        const id = crypto.randomUUID();
        const result = await this.exchange(requestFrame(9, id, await this.authorized(capability, signal), { ticket }), id, signal, null, 'POST', '/bridge/v1/request', () => { finishSent = true; });
        requireValue(result.type === 73); return completed(result.receipt);
      } catch (error) {
        // A failure frame can follow allocation or commit; it is not a physical retirement receipt.
        if (beginSent && !ticket) { expected.uncertain = true; this.recoveryRequired = true; throw uncertain('RESULT_UNCONFIRMED', error); }
        if (ticket) {
          const commitUncertain = finishSent;
          if (error.code === 'RECOVERY_REQUIRED') this.recoveryRequired = true;
          try {
            const cleanup = AbortSignal.timeout(10_000); const active = await this.authorized(capability, cleanup);
            if (commitUncertain) {
              const id = crypto.randomUUID();
              const result = await this.exchange(requestFrame(12, id, active, { operationId, kind, payloadHash: unhex(expected.payloadHash) }), id, cleanup);
              if (result.type === 77 && result.receipt) return completed(result.receipt);
              throw new WireError('RESULT_UNCONFIRMED');
            }
            const id = crypto.randomUUID(); const cancelled = await this.exchange(requestFrame(10, id, active, { ticket }), id, cleanup);
            requireValue(cancelled.type === 74, 'RESULT_UNCONFIRMED');
          } catch (cleanupError) {
            if (!commitUncertain && cleanupError.rejected && cleanupError.code === 'NOT_FOUND') throw error;
            expected.uncertain = true; this.recoveryRequired = true; throw uncertain(commitUncertain ? 'RESULT_UNCONFIRMED' : 'RECOVERY_REQUIRED',
              qualificationIssues.includes(cleanupError.code) ? cleanupError : error);
          }
        }
        throw error;
      }
  }

  readUploadReceipt(operationId, { signal } = {}) {
    return this.run(signal, async current => {
      const expected = this.uploads.get(uuid(operationId)); requireValue(expected, 'NOT_FOUND');
      const scope = await this.authorized(expected.kind === 1 ? 'upload_audio' : 'upload_theme', current);
      requireValue(scope.target === expected.target && this.peer === expected.peer, 'WRONG_TARGET');
      const id = crypto.randomUUID();
      const result = await this.exchange(requestFrame(12, id, scope, { operationId, kind: expected.kind, payloadHash: unhex(expected.payloadHash) }), id, current);
      requireValue(result.type === 77);
      if (!result.receipt) return { committed: false };
      const receipt = this.validateReceipt(result.receipt, expected);
      expected.complete = true; expected.uncertain = false; expected.receipt = receipt; expected.file = null; expected.themeIcons = null;
      return { committed: true, awaitingConfirmation: expected.kind === 2, receipt };
    }, true);
  }

  editPlaylist(input, { signal } = {}) {
    return this.run(signal, async current => {
      const scope = await this.authorized('write_playlists', current); requireValue(input.target === scope.target, 'WRONG_TARGET');
      const operationId = uuid(input.operationId);
      const old = this.mutations.get(operationId), edit = structuredClone(input.edit);
      requireValue(!['delete', 'remove'].includes(edit.type) || edit.confirmed === true, 'NOT_APPROVED');
      const values = { playlistId: edit.type === 'create' ? old?.values.playlistId ?? crypto.randomUUID() : input.playlistId,
        revision: edit.type === 'create' ? 0n : input.revision,
        libraryRevision: ['remove', 'move', 'add'].includes(edit.type) ? input.libraryRevision ?? null : null, edit };
      requireValue(edit.type !== 'add' || values.libraryRevision != null, 'INVALID_INPUT');
      const entry = this.rememberMutation(3, operationId, scope, values);
      requireValue(entry.state !== 'uncertain', 'RESULT_UNCONFIRMED');
      return this.dispatchMutation(entry, scope, current);
    });
  }

  rememberMutation(kind, operationId, scope, values) {
    const expected = { operationId, kind, target: scope.target, peer: this.peer,
      payloadHash: hex(operationHash(kind, operationId, scope, this.peer, values)), actualBytes: null,
      resultId: kind === 3 ? values.playlistId : this.displayPreview?.result.id, minimumRevision: BigInt(values.revision) };
    const old = this.mutations.get(operationId);
    requireValue(!old || old.expected.kind === kind && old.expected.target === expected.target && old.expected.peer === expected.peer && old.expected.payloadHash === expected.payloadHash, 'CONFLICT');
    requireValue(![...this.mutations.values()].some(value => value.state === 'uncertain' && !value.detached && value !== old), 'RESULT_UNCONFIRMED');
    if (old) return old;
    for (const [id, entry] of this.mutations) if (this.mutations.size >= 32 && ['complete', 'rejected'].includes(entry.state)) this.mutations.delete(id);
    requireValue(this.mutations.size < 32, 'QUOTA_EXCEEDED');
    const entry = { expected, values: structuredClone(values), state: 'ready', lastIssue: null, rejectedFailure: false, receipt: null };
    this.mutations.set(operationId, entry); return entry;
  }

  mutationCompleted(entry, receipt) {
    entry.receipt = this.validateReceipt(receipt, entry.expected); entry.state = 'complete';
    return { committed: true, receipt: entry.receipt };
  }

  async dispatchMutation(entry, scope, signal) {
    requireValue(scope.target === entry.expected.target && this.peer === entry.expected.peer, 'WRONG_TARGET');
    let sent = false;
    try {
      const result = await this.exchange(requestFrame(entry.expected.kind === 3 ? 4 : 6, entry.expected.operationId, scope, entry.values),
        entry.expected.operationId, signal, null, 'POST', '/bridge/v1/request', () => { sent = true; });
      requireValue(result.type === 73, 'INVALID_RESPONSE');
      return this.mutationCompleted(entry, result.receipt);
    } catch (error) {
      // Even a complete failure may follow a commit; a new operation cannot replace this identity.
      if (sent) {
        entry.state = 'uncertain'; entry.lastIssue = typeof error.code === 'string' && /^[A-Z_]{1,32}$/.test(error.code) ? error.code : null; entry.rejectedFailure = error.rejected === true;
        throw uncertain('RESULT_UNCONFIRMED', error);
      }
      throw error;
    }
  }

  async queryMutation(entry, scope, signal) {
    requireValue(scope.target === entry.expected.target && this.peer === entry.expected.peer, 'WRONG_TARGET');
    const id = crypto.randomUUID();
    const result = await this.exchange(requestFrame(12, id, scope, { operationId: entry.expected.operationId,
      kind: entry.expected.kind, payloadHash: unhex(entry.expected.payloadHash) }), id, signal);
    requireValue(result.type === 77, 'INVALID_RESPONSE');
    if (result.receipt) return this.mutationCompleted(entry, result.receipt);
    // This serialized read is after a fully verified refusal; an unknown network result stays unknown.
    const rejected = entry.rejectedFailure && ['CONFLICT', 'INVALID_INPUT', 'NOT_FOUND'].includes(entry.lastIssue);
    if (rejected) entry.state = 'rejected';
    return { committed: false, rejected, issue: rejected ? entry.lastIssue : null };
  }

  readMutationReceipt(operationId, { signal } = {}) {
    return this.run(signal, async current => {
      const entry = this.mutations.get(uuid(operationId)); requireValue(entry, 'NOT_FOUND');
      const scope = await this.authorized(entry.expected.kind === 3 ? 'write_playlists' : 'write_display_metadata', current);
      return this.queryMutation(entry, scope, current);
    }, true);
  }

  retryMutation(operationId, { signal } = {}) {
    return this.run(signal, async current => {
      const entry = this.mutations.get(uuid(operationId)); requireValue(entry, 'NOT_FOUND');
      const scope = await this.authorized(entry.expected.kind === 3 ? 'write_playlists' : 'write_display_metadata', current);
      const observed = await this.queryMutation(entry, scope, current);
      if (observed.committed) return observed;
      if (observed.rejected) return observed;
      return this.dispatchMutation(entry, scope, current);
    });
  }

  readDisplay(input, { signal } = {}) {
    return this.run(signal, async current => {
      const scope = await this.authorized('write_display_metadata', current);
      requireValue(input.target === scope.target && displayKinds[input.kind], 'WRONG_TARGET');
      const values = { kind: displayKinds[input.kind], entityId: input.entityId }, id = crypto.randomUUID();
      const result = await this.exchange(requestFrame(11, id, scope, values), id, current);
      requireValue(result.type === 76 && result.kind === values.kind && result.id === values.entityId, 'CONFLICT');
      return result;
    });
  }

  previewDisplay(input, { signal } = {}) {
    return this.run(signal, async current => {
      const scope = await this.authorized('write_display_metadata', current);
      requireValue(input.target === scope.target && displayKinds[input.kind], 'WRONG_TARGET');
      const values = { kind: displayKinds[input.kind], entityId: input.entityId, revision: input.revision,
        libraryRevision: input.libraryRevision, patch: structuredClone(input.patch) };
      requireValue(BigInt(values.revision) === values.libraryRevision.catalogRevision, 'CONFLICT');
      const id = input.requestId ? uuid(input.requestId) : crypto.randomUUID();
      const result = await this.exchange(requestFrame(5, id, scope, values), id, current);
      requireValue(result.type === 70 && result.previewId === id && result.kind === values.kind && result.id === values.entityId &&
        result.revision === BigInt(values.revision) && sameRevision(result.libraryRevision, values.libraryRevision) &&
        result.patch.type === values.patch.type && (values.patch.type === 'rename' ? result.patch.name === values.patch.name :
          result.patch.trackIds.length === values.patch.trackIds.length && result.patch.trackIds.every((value, index) => value === values.patch.trackIds[index])) &&
        result.proposedName === (values.patch.type === 'rename' ? values.patch.name : result.name), 'CONFLICT');
      this.displayPreview = { target: scope.target, peer: this.peer, result, values: structuredClone(values) };
      return result;
    });
  }

  editDisplay(input, { signal } = {}) {
    return this.run(signal, async current => {
      const scope = await this.authorized('write_display_metadata', current), preview = this.displayPreview;
      requireValue(input.confirmed === true, 'INVALID_INPUT');
      requireValue(preview != null, 'CONFLICT');
      requireValue(input.target === scope.target && preview.target === scope.target && preview.peer === this.peer &&
        input.previewId === preview.result.previewId && BigInt(input.revision) === preview.result.revision, 'CONFLICT');
      const entry = this.rememberMutation(4, uuid(input.operationId), scope, { previewId: input.previewId, revision: input.revision });
      requireValue(entry.state !== 'uncertain', 'RESULT_UNCONFIRMED');
      return this.dispatchMutation(entry, scope, current);
    });
  }

  uploadTheme(draft, options = {}) {
    return this.run(options.signal, async current => {
      const scope = await this.authorized('upload_theme', current); requireValue(options.target === scope.target, 'WRONG_TARGET');
      const operationId = uuid(options.operationId), old = this.uploads.get(operationId);
      const { icons = {}, ...fields } = draft;
      const snapshot = { ...structuredClone(fields), icons: Object.fromEntries(Object.entries(icons).map(([role, value]) => {
        const { file, ...metadata } = value; return [role, { ...structuredClone(metadata), file }];
      })) };
      const manifest = themeManifest(snapshot, operationId);
      const themeIcons = Object.fromEntries(Object.entries(snapshot.icons).map(([role, value]) => [role, value.file]));
      requireValue(!old || old.kind === 2 && old.target === scope.target && old.peer === this.peer, 'CONFLICT');
      requireValue(!old || old.complete || Object.keys(old.themeIcons ?? {}).length === Object.keys(themeIcons).length &&
        Object.entries(themeIcons).every(([role, file]) => old.themeIcons?.[role] === file), 'CONFLICT');
      for (const value of Object.values(snapshot.icons)) {
        const checked = await validateThemeIcon(value.file, value.license, current);
        requireValue(checked.sha256 === value.sha256 && checked.width === value.width && checked.height === value.height, 'INTEGRITY_FAILED');
      }
      const manifestHash = hex(hash(manifest));
      requireValue(!old || old.manifestHash === manifestHash, 'CONFLICT');
      const file = old?.file ?? new File([themePackage(manifest, snapshot.icons, current)], 'melox-theme.zip', { type: 'application/vnd.melox.theme+zip' });
      return this.uploadSelected(file, { ...options, manifestHash, themeIcons }, current, 2);
    });
  }

  retireQualification() {
    this.scope?.bearer.fill(0); this.scope = null; this.view = null;
    this.capabilities = 0; this.tokenDeadline = 0; this.displayPreview = null;
    // Unknown identities and original File objects stay in bounded RAM, without usable credentials.
    for (const [id, entry] of this.uploads) {
      if (entry.uncertain && !entry.complete) entry.detached = true; else this.uploads.delete(id);
    }
    for (const [id, entry] of this.mutations) {
      if (entry.state === 'uncertain') entry.detached = true; else this.mutations.delete(id);
    }
  }

  forgetExitProof() {
    this.spki?.fill(0); this.spki = null; this.key = null; this.peer = null;
    this.opening = null; this.challenge = null; this.deadline = 0; this.sequence = 0n;
    this.pairDispatched = false;
  }

  expireExitProof() {
    if (this.key && this.pairDispatched && performance.now() >= this.deadline && this.active == null && this.closing == null) {
      this.retireQualification(); this.forgetExitProof(); this.recoveryRequired = false;
    }
  }

  disconnect() {
    if (this.closing) return this.closing;
    this.activeAbort?.abort(); const active = this.active;
    const closing = (async () => {
      let stopped = false, proofExpired = false;
      try {
        await active?.catch(() => {});
        if (this.pairDispatched) {
          if (performance.now() >= this.deadline) { proofExpired = true; throw new WireError('EXPIRED'); }
          await this.exchange(new Uint8Array(), ZERO_UUID, AbortSignal.timeout(10_000), null, 'DELETE', '/bridge/v1/peer');
        }
        stopped = true;
      } catch (error) {
        // A terminal session cannot accept a fresh signed exit; this does not manufacture a 204 receipt.
        proofExpired ||= error.rejected === true && ['EXPIRED', 'CLOSED', 'WRONG_TARGET'].includes(error.code);
        if (proofExpired) throw new WireError('EXPIRED');
        throw new WireError('RECOVERY_REQUIRED');
      } finally {
        this.retireQualification(); this.recoveryRequired = !stopped && !proofExpired;
        if (stopped || proofExpired) this.forgetExitProof();
      }
    })();
    this.closing = closing; return closing.finally(() => { if (this.closing === closing) this.closing = null; });
  }
}
