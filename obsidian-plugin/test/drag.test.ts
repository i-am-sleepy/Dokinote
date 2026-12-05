import test from "node:test";
import assert from "node:assert/strict";
import { dragPlan, moved } from "../src/drag";

// Four rows 40 high with a 6 gap: tops 0, 46, 92, 138.
const rects = [0, 46, 92, 138].map((top) => ({ top, h: 40 }));

test("a row that has not moved stays where it is and nothing shifts", () => {
  const p = dragPlan(rects, 1, 0, 6);
  assert.equal(p.target, 1);
  assert.deepEqual(p.shifts, [0, 0, 0, 0]);
});

test("dragging down past the next row's middle lands after it and lifts that row up", () => {
  const p = dragPlan(rects, 0, 60, 6); // centre at 80, row 1's centre is 66, row 2's is 112
  assert.equal(p.target, 1);
  assert.deepEqual(p.shifts, [0, -46, 0, 0]);
});

test("dragging to the very bottom", () => {
  const p = dragPlan(rects, 0, 500, 6);
  assert.equal(p.target, 3);
  assert.deepEqual(p.shifts, [0, -46, -46, -46]);
});

test("dragging up pushes the rows above down", () => {
  const p = dragPlan(rects, 3, -100, 6); // centre at 58: rows 0 (20) and 1 (66)? only row 0 is above
  assert.equal(p.target, 1);
  assert.deepEqual(p.shifts, [0, 46, 46, 0]);
  assert.equal(dragPlan(rects, 3, -500, 6).target, 0);
});

test("rows of different heights shift by the dragged row's own height", () => {
  const r = [{ top: 0, h: 100 }, { top: 106, h: 30 }, { top: 142, h: 30 }];
  const p = dragPlan(r, 0, 100, 6); // centre 150: rows 1 (121) and 2 (157)? only row 1 is above
  assert.equal(p.target, 1);
  assert.deepEqual(p.shifts, [0, -106, 0]);
});

test("moved returns a new array with the item at its new place", () => {
  assert.deepEqual(moved(["a", "b", "c", "d"], 0, 2), ["b", "c", "a", "d"]);
  assert.deepEqual(moved(["a", "b", "c", "d"], 3, 0), ["d", "a", "b", "c"]);
  const src = ["a", "b"];
  moved(src, 0, 1);
  assert.deepEqual(src, ["a", "b"]);
});
