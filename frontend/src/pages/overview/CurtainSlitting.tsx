import { useEffect, useRef, useState } from 'react';
import '../../styles/curtain-slitting.css';

const motherWidth = 2800;
const orders = [
  { id: 'A', widths: [1200, 900, 600] },
  { id: 'B', widths: [1000, 1000, 750] }
] as const;

export function CurtainSlitting() {
  const [selection, setSelection] = useState(0);
  const [paused, setPaused] = useState(false);
  const [reduced, setReduced] = useState(false);
  const [visible, setVisible] = useState(false);
  const drawing = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const preference = window.matchMedia('(prefers-reduced-motion: reduce)');
    let inView = typeof IntersectionObserver === 'undefined';
    const syncVisibility = () => setVisible(inView && !document.hidden);
    const syncPreference = () => setReduced(preference.matches);
    const observer = typeof IntersectionObserver === 'undefined' ? null : new IntersectionObserver(([entry]) => {
      inView = entry.isIntersecting;
      syncVisibility();
    });
    if (drawing.current) observer?.observe(drawing.current);
    preference.addEventListener('change', syncPreference);
    document.addEventListener('visibilitychange', syncVisibility);
    syncPreference();
    syncVisibility();
    return () => {
      observer?.disconnect();
      preference.removeEventListener('change', syncPreference);
      document.removeEventListener('visibilitychange', syncVisibility);
    };
  }, []);

  const { widths } = orders[selection];
  const selvage = motherWidth - widths.reduce((sum, width) => sum + width, 0);
  const bands = [...widths, selvage];
  const dimensions = widths.join(' + ') + ' + ' + selvage + '（留边） = ' + motherWidth + ' mm';
  return (
    <section id="cp-curtain-slitting" className="cp-curtain-slitting" aria-labelledby="cp-slit-heading">
      <div className="cp-slit-copy">
        <h3 id="cp-slit-heading">一卷衬布，并幅分切</h3>
        <p>把不同订单的条宽排在同一母卷上。按条宽定位圆刀，沿卷长连续分切，每条衬布单独收卷。</p>
        <div className="cp-slit-orders" role="group" aria-label="选择衬布分切订单组合">
          {orders.map((order, index) => (
            <button type="button" key={order.id} aria-pressed={selection === index}
              aria-controls="cp-slit-view" onClick={() => setSelection(index)}>订单组合 {order.id}</button>
          ))}
        </div>
        <p className="cp-slit-recipe" aria-live="polite">{dimensions}</p>
      </div>
      <figure id="cp-slit-view" className="cp-slit-figure">
        <div ref={drawing} role="img" aria-label={'衬布母卷幅宽 2800 mm，分切为三条子卷，幅宽分别为 ' +
          widths.join('、') + ' mm，留边 ' + selvage + ' mm。'}
          className="cp-slit-drawing" data-running={visible && !paused && !reduced}>
          <div className="cp-slit-gauge"><span>母卷幅宽 {motherWidth} mm</span></div>
          <div className="cp-slit-mother" />
          <div className="cp-slit-feed" />
          <div className="cp-slit-bands" style={{gridTemplateColumns: bands.map(w => w + 'fr').join(' ')}}>
            {bands.map((width, index) => (
              <div className="cp-slit-band" data-width-mm={width} data-selvage={index === widths.length}
                key={index}>
                <i className="cp-slit-feed cp-slit-ribbon" />
                {index > 0 && <i className="cp-slit-blade" />}
                {index < widths.length && <>
                  <i className="cp-slit-reel" />
                  <span className="cp-slit-measure">{width}</span>
                </>}
              </div>
            ))}
          </div>
        </div>
        <figcaption>
          <span>窗帘衬布 <i aria-hidden="true">/</i> 纵向分切</span>
          {reduced ? <span>静态演示</span> : <button type="button"
            aria-label={paused ? '播放衬布分切演示' : '暂停衬布分切演示'} onClick={() => setPaused(value => !value)}>
            <i aria-hidden="true" className={paused ? 'cp-brand-play-icon' : 'cp-brand-pause-icon'} />
            {paused ? '播放' : '暂停'}
          </button>}
        </figcaption>
      </figure>
    </section>
  );
}
