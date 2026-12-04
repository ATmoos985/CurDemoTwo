import { useEffect, useRef, useState } from 'react';

export interface ShowroomCameraOptions {
  activeIndex: number;
  count: number;
  enabled: boolean;
  motionEnabled: boolean;
  onSelectIndex: (nextIndex: number) => void;
}

export interface ShowroomCameraState {
  cameraPos: number;
  isDragging: boolean;
  isMoving: boolean;
  onPointerDown: (event: React.PointerEvent<HTMLElement>) => void;
  onPointerMove: (event: React.PointerEvent<HTMLElement>) => void;
  onPointerUp: (event: React.PointerEvent<HTMLElement>) => void;
  onPointerCancel: (event: React.PointerEvent<HTMLElement>) => void;
  onWheel: (event: React.WheelEvent<HTMLElement>) => void;
}

const STIFFNESS = 175;
const DAMPING = 25;
const REST_EPS = 0.0008;
const INTERACTIVE_SELECTOR = 'button, a, input, select, textarea, aside, [role="button"], [role="slider"]';

function dampEdge(val: number, maxIndex: number): number {
  if (val < 0) return val * 0.28;
  if (val > maxIndex) return maxIndex + (val - maxIndex) * 0.28;
  return val;
}

/**
 * Pure critically-damped spring camera for multi-bay showroom navigation.
 * Supports smooth mid-flight interrupts, pointer drag-to-scrub, horizontal
 * trackpad wheel swipes, and zero-RAF instant snap under reduced motion.
 */
export function useShowroomCamera({
  activeIndex,
  count,
  enabled,
  motionEnabled,
  onSelectIndex
}: ShowroomCameraOptions): ShowroomCameraState {
  const [cameraPos, setCameraPos] = useState(activeIndex);
  const [isDragging, setIsDragging] = useState(false);
  const [isMoving, setIsMoving] = useState(false);

  const posRef = useRef(activeIndex);
  const velRef = useRef(0);
  const targetRef = useRef(activeIndex);
  const rafRef = useRef(0);
  const lastTsRef = useRef(0);
  const wheelLockRef = useRef(0);

  const dragRef = useRef<{
    pointerId: number;
    startX: number;
    startY: number;
    lastX: number;
    lastTs: number;
    vx: number;
    locked: 'none' | 'x' | 'y';
    width: number;
    basePos: number;
  } | null>(null);

  const stopRaf = () => {
    if (rafRef.current) {
      window.cancelAnimationFrame(rafRef.current);
      rafRef.current = 0;
    }
    lastTsRef.current = 0;
  };

  const startSpring = () => {
    if (!motionEnabled || count <= 1) {
      stopRaf();
      posRef.current = targetRef.current;
      velRef.current = 0;
      setCameraPos(targetRef.current);
      setIsMoving(false);
      return;
    }
    if (rafRef.current) return;
    setIsMoving(true);
    const step = (now: number) => {
      if (!lastTsRef.current) lastTsRef.current = now;
      const dt = Math.min(0.032, Math.max(0.001, (now - lastTsRef.current) / 1000));
      lastTsRef.current = now;

      const displacement = posRef.current - targetRef.current;
      const accel = -STIFFNESS * displacement - DAMPING * velRef.current;
      velRef.current += accel * dt;
      posRef.current += velRef.current * dt;

      if (Math.abs(posRef.current - targetRef.current) < REST_EPS && Math.abs(velRef.current) < REST_EPS) {
        posRef.current = targetRef.current;
        velRef.current = 0;
        setCameraPos(targetRef.current);
        setIsMoving(false);
        rafRef.current = 0;
        lastTsRef.current = 0;
        return;
      }

      setCameraPos(posRef.current);
      rafRef.current = window.requestAnimationFrame(step);
    };
    rafRef.current = window.requestAnimationFrame(step);
  };

  useEffect(() => {
    targetRef.current = activeIndex;
    if (!motionEnabled || count <= 1) {
      stopRaf();
      posRef.current = activeIndex;
      velRef.current = 0;
      setCameraPos(activeIndex);
      setIsMoving(false);
      return;
    }
    if (!dragRef.current || dragRef.current.locked !== 'x') {
      startSpring();
    }
  }, [activeIndex, count, motionEnabled]);

  useEffect(() => () => stopRaf(), []);

  function onPointerDown(event: React.PointerEvent<HTMLElement>) {
    if (!enabled || count <= 1) return;
    if (event.pointerType === 'mouse' && event.button !== 0) return;
    const target = event.target as HTMLElement | null;
    if (target?.closest(INTERACTIVE_SELECTOR)) return;

    const rect = event.currentTarget.getBoundingClientRect();
    dragRef.current = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      lastX: event.clientX,
      lastTs: performance.now(),
      vx: 0,
      locked: 'none',
      width: Math.max(320, rect.width),
      basePos: posRef.current
    };
  }

  function onPointerMove(event: React.PointerEvent<HTMLElement>) {
    const drag = dragRef.current;
    if (!drag || drag.pointerId !== event.pointerId) return;

    const dx = event.clientX - drag.startX;
    const dy = event.clientY - drag.startY;
    if (drag.locked === 'none') {
      if (Math.hypot(dx, dy) < 8) return;
      if (Math.abs(dx) > Math.abs(dy) * 1.15) {
        drag.locked = 'x';
        stopRaf();
        setIsDragging(true);
        setIsMoving(true);
        try {
          event.currentTarget.setPointerCapture(event.pointerId);
        } catch {
          // ignore synthetic pointer capture errors
        }
      } else {
        drag.locked = 'y';
        return;
      }
    }
    if (drag.locked !== 'x') return;

    const now = performance.now();
    const dt = Math.max(4, now - drag.lastTs);
    drag.vx = (event.clientX - drag.lastX) / dt;
    drag.lastX = event.clientX;
    drag.lastTs = now;

    if (motionEnabled) {
      const rawPos = drag.basePos - dx / drag.width;
      const clamped = dampEdge(rawPos, count - 1);
      posRef.current = clamped;
      setCameraPos(clamped);
    }
  }

  function finishDrag(event: React.PointerEvent<HTMLElement>) {
    const drag = dragRef.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    dragRef.current = null;

    if (drag.locked !== 'x') return;
    setIsDragging(false);

    const dx = event.clientX - drag.startX;
    const ratio = dx / drag.width;
    const fastSwipe = Math.abs(drag.vx) > 0.42;

    let nextIdx = activeIndex;
    if (ratio < -0.14 || (fastSwipe && drag.vx < -0.42)) {
      nextIdx = (activeIndex + 1) % count;
    } else if (ratio > 0.14 || (fastSwipe && drag.vx > 0.42)) {
      nextIdx = (activeIndex - 1 + count) % count;
    }

    if (motionEnabled) {
      // Carry release velocity into the spring (scaled to index units/sec)
      velRef.current = Math.max(-4.5, Math.min(4.5, (-drag.vx * 1000) / drag.width));
    }
    if (nextIdx !== activeIndex) {
      targetRef.current = nextIdx;
      onSelectIndex(nextIdx);
    } else {
      targetRef.current = activeIndex;
      startSpring();
    }
  }

  function onWheel(event: React.WheelEvent<HTMLElement>) {
    if (!enabled || count <= 1) return;
    const absX = Math.abs(event.deltaX);
    const absY = Math.abs(event.deltaY);
    if (absX < 28 || absX < absY * 1.35) return;
    const now = performance.now();
    if (now - wheelLockRef.current < 480) return;
    wheelLockRef.current = now;
    const delta = event.deltaX > 0 ? 1 : -1;
    onSelectIndex((activeIndex + delta + count) % count);
  }

  return {
    cameraPos,
    isDragging,
    isMoving,
    onPointerDown,
    onPointerMove,
    onPointerUp: finishDrag,
    onPointerCancel: finishDrag,
    onWheel
  };
}
