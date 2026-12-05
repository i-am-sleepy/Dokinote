// Pure maths of dragging one row of a list (no DOM, so it is tested under node).

export interface RowRect {
  /** Distance of the row's top from the top of the list, before any dragging. */
  top: number;
  h: number;
}

/**
 * Where a dragged row lands and how far every other row has to shift to open the gap.
 * `dy` is how far the finger moved (scrolling included); `gap` is the space between rows.
 */
export function dragPlan(rects: RowRect[], index: number, dy: number, gap: number): { target: number; shifts: number[] } {
  const me = rects[index];
  const center = me.top + dy + me.h / 2;
  let target = 0;
  rects.forEach((r, i) => {
    if (i !== index && r.top + r.h / 2 < center) target++;
  });
  const step = me.h + gap;
  const shifts = rects.map((_, i) => {
    if (i === index) return 0;
    if (index < target && i > index && i <= target) return -step;
    if (index > target && i >= target && i < index) return step;
    return 0;
  });
  return { target, shifts };
}

/** `ids` with the one at `from` moved to `to`. */
export function moved<T>(ids: T[], from: number, to: number): T[] {
  const out = ids.slice();
  const [x] = out.splice(from, 1);
  out.splice(to, 0, x);
  return out;
}
