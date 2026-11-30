import { useEffect, useRef, useState, type RefObject } from 'react';

const chapters = [
  { id: 'cp-material-story', label: '窗帘裁剪' },
  { id: 'cp-process-atlas', label: '衣片排法' },
  { id: 'cp-output-editions', label: '裁床交付' },
  { id: 'cp-example-library', label: '示例沙盒' }
] as const;

export function visitBrandChapter(page: HTMLElement | null, id: string) {
  const section = page?.querySelector<HTMLElement>(`#${id}`);
  if (!section) return;
  section.focus({ preventScroll: true });
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  section.scrollIntoView({ behavior: reduced ? 'instant' : 'smooth', block: 'start' });
}

export function BrandChapterNav({ pageRef }: { pageRef: RefObject<HTMLDivElement | null> }) {
  const [current, setCurrent] = useState('');
  const progress = useRef<HTMLSpanElement>(null);
  useEffect(() => {
    const page = pageRef.current;
    if (!page) return;
    const sections = chapters.map(({ id }) => page.querySelector<HTMLElement>(`#${id}`));
    let frame = 0;
    const measure = () => {
      frame = 0;
      const extent = page.scrollHeight - page.clientHeight;
      const ratio = extent > 0 ? Math.max(0, Math.min(1, page.scrollTop / extent)) : 0;
      if (progress.current) progress.current.style.transform = `scaleX(${ratio})`;
      const cursor = page.getBoundingClientRect().top + page.clientHeight * .4;
      const active = sections.filter(section => section && section.getBoundingClientRect().top <= cursor).at(-1);
      setCurrent(ratio >= .998 ? chapters[chapters.length - 1].id : active?.id ?? '');
    };
    const schedule = () => { if (!frame) frame = requestAnimationFrame(measure); };
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(schedule);
    observer?.observe(page);
    sections.forEach(section => { if (section) observer?.observe(section); });
    page.addEventListener('scroll', schedule, { passive: true });
    measure();
    return () => {
      observer?.disconnect();
      page.removeEventListener('scroll', schedule);
      cancelAnimationFrame(frame);
    };
  }, [pageRef]);
  return (
    <nav className="cp-chapter-nav" aria-label="品牌页章节">
      <span className="cp-chapter-label">本页导览</span>
      <div className="cp-chapter-links">
        {chapters.map((chapter, index) => (
          <button key={chapter.id} type="button" aria-controls={chapter.id}
            aria-current={current === chapter.id ? 'location' : undefined}
            onClick={() => visitBrandChapter(pageRef.current, chapter.id)}>
            <small aria-hidden="true">0{index + 1}</small>{chapter.label}
          </button>
        ))}
      </div>
      <span className="cp-chapter-meter" ref={progress} aria-hidden="true" />
    </nav>
  );
}
