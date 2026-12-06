/**
 * 极简 IndexedDB 键值存储。
 * - 目录授权句柄（FileSystemDirectoryHandle）与导入副本（Blob）只在 IndexedDB 里能持久保存；
 * - 隐私模式 / 浏览器禁用时退回内存实现，并在 UI 里如实说明“本次会话有效”。
 */
const DB_NAME = "melox-local-media";
const STORE = "kv";

let dbp: Promise<IDBDatabase | null> | null = null;
const mem = new Map<string, unknown>();
let memoryOnly = false;

export const isMemoryOnly = () => memoryOnly;

function open(): Promise<IDBDatabase | null> {
  if (!dbp) {
    dbp = new Promise((resolve) => {
      try {
        if (typeof indexedDB === "undefined") return resolve(null);
        const req = indexedDB.open(DB_NAME, 1);
        req.onupgradeneeded = () => {
          const db = req.result;
          if (!db.objectStoreNames.contains(STORE)) db.createObjectStore(STORE);
        };
        req.onsuccess = () => resolve(req.result);
        req.onerror = () => resolve(null);
        req.onblocked = () => resolve(null);
      } catch {
        resolve(null);
      }
    });
  }
  return dbp;
}

async function tx<T>(mode: IDBTransactionMode, fn: (s: IDBObjectStore) => IDBRequest): Promise<T | undefined> {
  const db = await open();
  if (!db) {
    memoryOnly = true;
    return undefined;
  }
  return new Promise((resolve) => {
    try {
      const t = db.transaction(STORE, mode);
      const req = fn(t.objectStore(STORE));
      req.onsuccess = () => resolve(req.result as T);
      req.onerror = () => resolve(undefined);
      t.onabort = () => resolve(undefined);
    } catch {
      resolve(undefined);
    }
  });
}

export const db = {
  async get<T>(key: string): Promise<T | undefined> {
    if (mem.has(key)) return mem.get(key) as T;
    const v = await tx<T>("readonly", (s) => s.get(key));
    if (v !== undefined) mem.set(key, v);
    return v;
  },
  async set(key: string, value: unknown): Promise<boolean> {
    mem.set(key, value);
    const ok = await tx("readwrite", (s) => s.put(value, key));
    return ok !== undefined;
  },
  async del(key: string): Promise<void> {
    mem.delete(key);
    await tx("readwrite", (s) => s.delete(key));
  },
  async keys(prefix = ""): Promise<string[]> {
    const all = await tx<IDBValidKey[]>("readonly", (s) => s.getAllKeys());
    const keys = (all ?? []).map(String).filter((k) => k.startsWith(prefix));
    for (const k of mem.keys()) if (k.startsWith(prefix) && !keys.includes(k)) keys.push(k);
    return keys;
  },
  async clear(prefix = ""): Promise<void> {
    const keys = await db.keys(prefix);
    for (const k of keys) await db.del(k);
  },
};

/** 申请持久存储，避免浏览器在空间紧张时清掉授权句柄与副本。 */
export async function requestPersist(): Promise<boolean> {
  try {
    if (navigator.storage?.persist) return await navigator.storage.persist();
  } catch {
    /* 不支持 */
  }
  return false;
}

export async function storageEstimate(): Promise<{ usage: number; quota: number } | null> {
  try {
    const e = await navigator.storage?.estimate?.();
    if (e && typeof e.usage === "number") return { usage: e.usage, quota: e.quota ?? 0 };
  } catch {
    /* 不支持 */
  }
  return null;
}
