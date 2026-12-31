import { useCallback, useEffect, useState } from "react";

export type AppearanceMode = "system" | "light" | "dark";
export type ResolvedTheme = "dark" | "light";

export const APPEARANCE_STORAGE_KEY = "hearthfit.vault.appearance";

export function parseAppearance(raw: string | null | undefined): AppearanceMode {
  if (raw === "light" || raw === "dark" || raw === "system") return raw;
  return "system";
}

export function readStoredAppearance(): AppearanceMode {
  try {
    return parseAppearance(window.localStorage.getItem(APPEARANCE_STORAGE_KEY));
  } catch {
    return "system";
  }
}

export function writeStoredAppearance(mode: AppearanceMode): void {
  try {
    if (mode === "system") {
      window.localStorage.removeItem(APPEARANCE_STORAGE_KEY);
    } else {
      window.localStorage.setItem(APPEARANCE_STORAGE_KEY, mode);
    }
  } catch {
    // Storage unavailable (e.g. private browsing) — keep in-memory state.
  }
}

export function systemPrefersLight(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") {
    return false;
  }
  return window.matchMedia("(prefers-color-scheme: light)").matches;
}

export function resolveTheme(mode: AppearanceMode, prefersLight: boolean): ResolvedTheme {
  if (mode === "light") return "light";
  if (mode === "dark") return "dark";
  return prefersLight ? "light" : "dark";
}

export function applyThemeToDocument(mode: AppearanceMode, resolved: ResolvedTheme): void {
  if (typeof document === "undefined") return;
  const root = document.documentElement;
  root.setAttribute("data-appearance", mode);
  root.setAttribute("data-theme", resolved);
  root.style.colorScheme = resolved;
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) {
    meta.setAttribute("content", resolved === "light" ? "#edf2f7" : "#0e1014");
  }
}

export function useAppearance(): {
  appearance: AppearanceMode;
  resolvedTheme: ResolvedTheme;
  setAppearance: (next: AppearanceMode) => void;
} {
  const [appearance, setAppearanceState] = useState<AppearanceMode>(() => readStoredAppearance());
  const [prefersLight, setPrefersLight] = useState<boolean>(() => systemPrefersLight());

  const resolvedTheme = resolveTheme(appearance, prefersLight);

  useEffect(() => {
    applyThemeToDocument(appearance, resolvedTheme);
  }, [appearance, resolvedTheme]);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mql = window.matchMedia("(prefers-color-scheme: light)");
    const handleChange = (ev: MediaQueryListEvent) => {
      setPrefersLight(ev.matches);
    };
    setPrefersLight(mql.matches);
    if (typeof mql.addEventListener === "function") {
      mql.addEventListener("change", handleChange);
      return () => mql.removeEventListener("change", handleChange);
    }
    mql.addListener(handleChange);
    return () => mql.removeListener(handleChange);
  }, []);

  const setAppearance = useCallback((next: AppearanceMode) => {
    writeStoredAppearance(next);
    setAppearanceState(next);
  }, []);

  return { appearance, resolvedTheme, setAppearance };
}
