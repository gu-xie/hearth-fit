export const version = /^(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})$/;

export function newer(candidate: string, installed: string) {
  const left = candidate.split(".").map(Number);
  const right = installed.split(".").map(Number);
  const index = left.findIndex((n, i) => n !== right[i]);
  return index >= 0 && left[index] > right[index];
}
