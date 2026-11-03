import { useCallback, useEffect, useRef, useState } from 'react';

const STORAGE_KEY = 'mdms-ledger.sidebarWidth';
export const DEFAULT_SIDEBAR_WIDTH = 300;
const MIN_WIDTH = 240;
const MAX_WIDTH = 640;
const KEY_STEP = 16;

/** The widest the sidebar may get: 640px, but never more than half the window. */
function maxWidth() {
  return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, Math.floor(window.innerWidth / 2)));
}

function clamp(width: number) {
  return Math.round(Math.min(maxWidth(), Math.max(MIN_WIDTH, width)));
}

function stored(): number {
  try {
    const value = Number(window.localStorage.getItem(STORAGE_KEY));
    return Number.isFinite(value) && value > 0 ? clamp(value) : DEFAULT_SIDEBAR_WIDTH;
  } catch {
    return DEFAULT_SIDEBAR_WIDTH;
  }
}

function remember(width: number) {
  try {
    window.localStorage.setItem(STORAGE_KEY, String(width));
  } catch {
    // storage blocked (private window): the width just isn't remembered
  }
}

/** Sidebar width, kept within limits and remembered in this browser. */
export function useSidebarWidth() {
  const [width, setWidth] = useState<number>(stored);

  // Shrinking the window must never leave the sidebar wider than half of it.
  useEffect(() => {
    const onResize = () => setWidth((w) => clamp(w));
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  const update = useCallback((next: number) => {
    const w = clamp(next);
    setWidth(w);
    remember(w);
  }, []);

  return [width, update] as const;
}

interface Props {
  width: number;
  onResize: (width: number) => void;
}

/**
 * Drag handle on the sidebar's right edge. Drag to resize, double-click to reset,
 * or focus it and use the arrow keys.
 *
 * While dragging, the width goes straight into the layout's --sidebar-w and the handle's position
 * (at most once per frame) instead of through React state: re-rendering the whole app on every mouse move is what made
 * dragging lag. The final width is handed to `onResize` when the drag ends.
 */
export function SidebarResizer({ width, onResize }: Props) {
  const [dragging, setDragging] = useState(false);
  const drag = useRef({ x: 0, width, next: width, frame: 0, handle: null as HTMLElement | null });

  const apply = () => {
    const d = drag.current;
    d.frame = 0;
    d.handle?.parentElement?.style.setProperty('--sidebar-w', `${d.next}px`);
    if (d.handle) d.handle.style.left = `${d.next}px`;
  };

  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.currentTarget.setPointerCapture(e.pointerId);
    drag.current = { ...drag.current, x: e.clientX, width, next: width, handle: e.currentTarget };
    setDragging(true);
  };

  const onPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging) return;
    const d = drag.current;
    d.next = clamp(d.width + e.clientX - d.x);
    if (!d.frame) d.frame = requestAnimationFrame(apply);
  };

  const stop = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging) return;
    if (e.currentTarget.hasPointerCapture(e.pointerId)) e.currentTarget.releasePointerCapture(e.pointerId);
    const d = drag.current;
    if (d.frame) cancelAnimationFrame(d.frame);
    apply();
    setDragging(false);
    onResize(d.next);
  };

  useEffect(() => () => cancelAnimationFrame(drag.current.frame), []);

  // No text selection and a resize cursor everywhere while dragging.
  useEffect(() => {
    document.body.classList.toggle('resizing', dragging);
    return () => document.body.classList.remove('resizing');
  }, [dragging]);

  const onKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const step = e.shiftKey ? KEY_STEP * 4 : KEY_STEP;
    if (e.key === 'ArrowLeft') onResize(width - step);
    else if (e.key === 'ArrowRight') onResize(width + step);
    else if (e.key === 'Home') onResize(MIN_WIDTH);
    else if (e.key === 'End') onResize(maxWidth());
    else return;
    e.preventDefault();
  };

  return (
    <div
      className={`sidebar-resizer${dragging ? ' active' : ''}`}
      role="separator"
      aria-orientation="vertical"
      aria-label="Resize sidebar"
      aria-valuemin={MIN_WIDTH}
      aria-valuemax={maxWidth()}
      aria-valuenow={width}
      tabIndex={0}
      title="Drag to resize · double-click to reset"
      style={{ left: width }}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={stop}
      onPointerCancel={stop}
      onDoubleClick={() => onResize(DEFAULT_SIDEBAR_WIDTH)}
      onKeyDown={onKeyDown}
    />
  );
}
