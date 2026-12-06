import { useCallback, useEffect, useRef, useState } from 'react';
import { formatErrorMessage } from './format';

export interface AbortableToken {
  seq: number;
  signal: AbortSignal;
  isCurrent: () => boolean;
}

/** Manages monotonic sequence + AbortController cancellation for async page loaders. */
export function useAbortableLoader() {
  const seqRef = useRef(0);
  const abortRef = useRef<AbortController | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      abortRef.current?.abort();
      abortRef.current = null;
    };
  }, []);

  const begin = useCallback((): AbortableToken => {
    abortRef.current?.abort();
    const controller = new AbortController();
    abortRef.current = controller;
    const seq = ++seqRef.current;
    return {
      seq,
      signal: controller.signal,
      isCurrent: () => mountedRef.current && seq === seqRef.current,
    };
  }, []);

  const isCurrent = useCallback((seq: number) => mountedRef.current && seq === seqRef.current, []);

  return { begin, isCurrent, mountedRef };
}

export function isAbortError(err: unknown): boolean {
  return err instanceof DOMException && err.name === 'AbortError';
}

export async function runBusyTask<T>(
  setBusy: (busy: boolean) => void,
  task: () => Promise<T>,
  onError?: (message: string, err: unknown) => void,
  fallbackError = '操作失败'
): Promise<T | undefined> {
  setBusy(true);
  try {
    return await task();
  } catch (err) {
    onError?.(formatErrorMessage(err, fallbackError), err);
    return undefined;
  } finally {
    setBusy(false);
  }
}

export function useAsyncResource<T>(
  fetcher: (signal: AbortSignal) => Promise<T>,
  deps: React.DependencyList,
  initialValue: T,
  fallbackError = '加载失败'
) {
  const loader = useAbortableLoader();
  const [data, setData] = useState<T>(initialValue);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;

  const reload = useCallback(async () => {
    const token = loader.begin();
    setLoading(true);
    setError(null);
    try {
      const next = await fetcherRef.current(token.signal);
      if (token.isCurrent()) setData(next);
    } catch (err) {
      if (token.isCurrent() && !isAbortError(err)) {
        setError(formatErrorMessage(err, fallbackError));
      }
    } finally {
      if (token.isCurrent()) setLoading(false);
    }
  }, [loader, fallbackError]);

  useEffect(() => {
    void reload();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);

  return { data, setData, loading, error, setError, reload };
}
