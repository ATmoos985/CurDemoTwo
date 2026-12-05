// 宿主层公共工具：API 请求、UUID、数值/时间格式化、轻提示、幂等写入队列与 SheetJS 按需加载。
export {requestJSON, ApiError} from './api-request.js';
import {createUuid} from './uuid.js';
export {createUuid};

export const fmtM = (mm, d = 1) => (Number(mm) / 1000).toLocaleString('zh-CN', {maximumFractionDigits: d});
/** 千分位 + 小数位；舍入后为 0 的负数显示为 0，不出现 “-0”。 */
export const fmtN = (n, d = 0) => {
    const v = Number(Number(n ?? 0).toFixed(d));
    return (v === 0 ? 0 : v).toLocaleString('zh-CN', {maximumFractionDigits: d});
};
export const fmtTime = t => {
    if (!t) return '—';
    const d = new Date(typeof t === 'number' ? t : String(t).replace(' ', 'T'));
    return isNaN(d) ? String(t) : `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
};
export const shortId = id => String(id ?? '').slice(0, 8);

let toastTimer = 0;
let toastHideTimer = 0;
let toastFrame = 0;
const TOAST_EXIT_MS = 220;

function isMotionDisabled() {
    if (typeof document !== 'undefined' && document.documentElement?.dataset?.motion === 'off') {
        return true;
    }
    return (
        typeof window !== 'undefined' &&
        typeof window.matchMedia === 'function' &&
        window.matchMedia('(prefers-reduced-motion: reduce)').matches
    );
}

export function toast(message, error = false) {
    if (typeof document === 'undefined') return;
    const el = document.getElementById('toast');
    if (!el) return;

    clearTimeout(toastTimer);
    clearTimeout(toastHideTimer);
    toastTimer = 0;
    toastHideTimer = 0;
    if (toastFrame && typeof cancelAnimationFrame === 'function') {
        cancelAnimationFrame(toastFrame);
        toastFrame = 0;
    }

    const alreadyOpen = !el.hidden && el.dataset?.open === '1';
    el.textContent = message;
    el.className = 'toast' + (error ? ' err' : '');

    if (!alreadyOpen) {
        if (el.dataset) delete el.dataset.open;
        el.hidden = false;
        if (isMotionDisabled() || typeof requestAnimationFrame !== 'function') {
            if (el.dataset) el.dataset.open = '1';
        } else {
            // 强制提交一次初始关闭态布局，确保下一帧切换 data-open="1" 触发对称进场过渡
            void el.offsetWidth;
            toastFrame = requestAnimationFrame(() => {
                toastFrame = 0;
                if (el.dataset) el.dataset.open = '1';
            });
        }
    }

    toastTimer = setTimeout(() => {
        toastTimer = 0;
        if (el.dataset) delete el.dataset.open;
        if (isMotionDisabled()) {
            el.hidden = true;
            return;
        }
        toastHideTimer = setTimeout(() => {
            toastHideTimer = 0;
            el.hidden = true;
        }, TOAST_EXIT_MS);
    }, error ? 6000 : 3000);
}

const ACTIVE_TENANT_STORAGE_KEY = 'cutplan.auth.tenantId';
const TENANT_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{0,62}$/;

function resolvePendingTenantId() {
    if (typeof localStorage === 'undefined') return 'default';
    try {
        const raw = String(localStorage.getItem(ACTIVE_TENANT_STORAGE_KEY) || '').trim().toLowerCase();
        if (!raw || raw === 'default') return 'default';
        return TENANT_ID_PATTERN.test(raw) ? raw : 'default';
    } catch {
        return 'default';
    }
}

function pendingStorageKey(slot) {
    const baseKey = 'cutplan.app.pending.' + slot;
    const tenantId = resolvePendingTenantId();
    return tenantId === 'default' ? baseKey : `${tenantId}:${baseKey}`;
}

/**
 * 幂等写入：先落盘（含 Idempotency-Key）再发送；成功或确定被拒（400/401/403/409/422）后清除，
 * 网络中断等结果未知时保留，页面可用 pendingWrite + retryWrite 原样重发，避免重复记账。
 */
export async function idempotentPost(slot, url, body) {
    const key = pendingStorageKey(slot);
    const storage = typeof localStorage !== 'undefined' ? localStorage : null;
    const old = storage ? JSON.parse(storage.getItem(key) || 'null') : null;
    if (old && JSON.stringify(old.body) !== JSON.stringify(body)) throw new Error('上次提交结果尚未确认，请先重试原操作或放弃后再提交新内容');
    const intent = old || {url, body, idempotencyKey: createUuid()};
    if (storage) storage.setItem(key, JSON.stringify(intent));
    return sendIntent(key, intent);
}
export const pendingWrite = slot => (typeof localStorage !== 'undefined' ? JSON.parse(localStorage.getItem(pendingStorageKey(slot)) || 'null') : null);
export function retryWrite(slot) {
    if (typeof localStorage === 'undefined') return Promise.resolve(null);
    const key = pendingStorageKey(slot), intent = JSON.parse(localStorage.getItem(key) || 'null');
    return intent ? sendIntent(key, intent) : Promise.resolve(null);
}
export function dropWrite(slot) {
    if (typeof localStorage !== 'undefined') localStorage.removeItem(pendingStorageKey(slot));
}
async function sendIntent(key, intent) {
    const {requestJSON: send} = await import('./api-request.js');
    const storage = typeof localStorage !== 'undefined' ? localStorage : null;
    try {
        const result = await send(intent.url, intent.body, {'Idempotency-Key': intent.idempotencyKey});
        if (storage) storage.removeItem(key);
        return result;
    } catch (e) {
        if (storage && [400, 401, 403, 409, 422].includes(e.httpStatus)) storage.removeItem(key);
        throw e;
    }
}

/** 按需加载本地 SheetJS（Excel 读写），失败可重试。 */
let sheetLib;
export function loadSheetLib() {
    sheetLib ||= import('../../vendor/sheetjs/xlsx.mini.min.js')
        .then(mod => {
            const lib = [mod, mod?.default, globalThis.XLSX].find(x => x && typeof x.read === 'function' && x.utils && typeof x.writeFile === 'function');
            if (!lib) throw new Error('表格组件加载失败，请重试');
            try {
                if (typeof globalThis !== 'undefined') globalThis.XLSX = lib;
            } catch { /* ignore readonly global */ }
            return lib;
        })
        .catch(() => {
            sheetLib = null;
            throw new Error('表格组件加载失败，请重试');
        });
    return sheetLib;
}
