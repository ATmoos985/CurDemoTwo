import { useEffect, useState, type RefObject } from 'react';

const REDUCE_MOTION_QUERY = '(prefers-reduced-motion: reduce)';

export function allowsAutomaticPlayback(): boolean {
  if (typeof window === 'undefined') return false;
  const themeMotion = document.documentElement.dataset.motion;
  return (
    themeMotion !== 'off' &&
    themeMotion !== '0' &&
    window.matchMedia?.(REDUCE_MOTION_QUERY).matches === false
  );
}

export function useBrandMotion(): boolean {
  const [autoPlayback, setAutoPlayback] = useState(allowsAutomaticPlayback);

  useEffect(() => {
    const preference = window.matchMedia?.(REDUCE_MOTION_QUERY);
    const sync = () => setAutoPlayback(allowsAutomaticPlayback());
    const theme = new MutationObserver(sync);
    theme.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-motion']
    });
    preference?.addEventListener('change', sync);
    sync();
    return () => {
      theme.disconnect();
      preference?.removeEventListener('change', sync);
    };
  }, []);

  return autoPlayback;
}

export function useInViewport(ref: RefObject<HTMLElement | null>, threshold = 0.08): boolean {
  const [visible, setVisible] = useState(true);

  useEffect(() => {
    const el = ref.current;
    if (!el || typeof IntersectionObserver === 'undefined') {
      setVisible(true);
      return;
    }
    const observer = new IntersectionObserver(
      entries => {
        for (const entry of entries) {
          if (entry.target === el) {
            setVisible(entry.isIntersecting);
          }
        }
      },
      { threshold }
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [ref, threshold]);

  return visible;
}
