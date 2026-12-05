import React, { useEffect, useRef } from 'react';
import { fmtN } from '../../lib/core/util.js';

export interface CursorCoords {
  x: number;
  y: number;
}

export interface CursorChannel {
  publish: (pt: CursorCoords | null) => void;
  subscribe: (fn: (pt: CursorCoords | null) => void) => () => void;
  getSnapshot: () => CursorCoords | null;
}

export function createCursorChannel(): CursorChannel {
  let current: CursorCoords | null = null;
  const listeners = new Set<(pt: CursorCoords | null) => void>();
  return {
    publish(pt) {
      if (
        (current === null && pt === null) ||
        (current !== null && pt !== null && current.x === pt.x && current.y === pt.y)
      ) {
        return;
      }
      current = pt;
      for (const fn of listeners) {
        fn(pt);
      }
    },
    subscribe(fn) {
      listeners.add(fn);
      return () => {
        listeners.delete(fn);
      };
    },
    getSnapshot() {
      return current;
    }
  };
}

export interface WorkbenchCursorReadoutProps {
  channel: CursorChannel;
  summaryText: string;
}

export const WorkbenchCursorReadout: React.FC<WorkbenchCursorReadoutProps> = React.memo(
  ({ channel, summaryText }) => {
    const coordSpanRef = useRef<HTMLSpanElement | null>(null);

    useEffect(() => {
      const applyCoords = (pt: CursorCoords | null) => {
        if (coordSpanRef.current) {
          coordSpanRef.current.textContent = pt
            ? ` · X ${fmtN(pt.x, 1)} / Y ${fmtN(pt.y, 1)}`
            : '';
        }
      };
      applyCoords(channel.getSnapshot());
      return channel.subscribe(applyCoords);
    }, [channel]);

    return (
      <span className="num ctool-readout">
        {summaryText}
        <span ref={coordSpanRef} />
      </span>
    );
  }
);
