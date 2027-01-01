import { useCallback, useEffect, useState } from "react";

export type AppearanceMode = "system" | "light" | "dark";
export type ResolvedTheme = "dark" | "light";

export const APPEARANCE_STORAGE_KEY = "hf_theme";

interface HearthThemeController {
  get: () => AppearanceMode;
  set: (value: AppearanceMode) => void;
}

declare global {
  interface Window {
    hearthTheme?: HearthThemeController;
  }
}

export function parseAppearance(raw: string | null | undefined): AppearanceMode {
  if (raw === "light" || raw === "dark" || raw === "system") return raw;
  return "system";
}

export function readStoredAppearance(): AppearanceMode {
  if (typeof window !== "undefined" && window.hearthTheme) {
    return parseAppearance(window.hearthTheme.get());
  }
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
  if (mode === "light" || mode === "dark") {
    root.setAttribute("data-theme", mode);
  } else {
    root.removeAttribute("data-theme");
  }
  root.style.colorScheme = resolved;
  let meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]');
  if (!meta && document.head) {
    meta = document.createElement("meta");
    meta.name = "theme-color";
    document.head.appendChild(meta);
  }
  if (meta) {
    meta.content = resolved === "light" ? "#EDF2F7" : "#0B111B";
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

  // When /theme-init.js already initialized window.hearthTheme before paint,
  // avoid touching root attributes on mount; only apply directly as a fallback
  // (e.g. isolated unit tests where /theme-init.js did not run).
  useEffect(() => {
    if (typeof window !== "undefined" && window.hearthTheme) return;
    applyThemeToDocument(appearance, resolvedTheme);
  }, [appearance, resolvedTheme]);

  useEffect(() => {
    if (typeof window === "undefined") return;

    const onThemeChange = () => {
      if (window.hearthTheme) {
        setAppearanceState(parseAppearance(window.hearthTheme.get()));
      } else {
        setAppearanceState(readStoredAppearance());
      }
      setPrefersLight(systemPrefersLight());
    };

    const onStorage = (event: StorageEvent) => {
      if (event.key === APPEARANCE_STORAGE_KEY || event.key === null) {
        if (!window.hearthTheme) {
          setAppearanceState(readStoredAppearance());
        }
      }
    };

    window.addEventListener("hearth-theme-change", onThemeChange);
    window.addEventListener("storage", onStorage);

    let cleanupMedia: (() => void) | undefined;
    if (typeof window.matchMedia === "function") {
      const mql = window.matchMedia("(prefers-color-scheme: light)");
      const handleChange = (ev: MediaQueryListEvent) => {
        setPrefersLight(ev.matches);
      };
      setPrefersLight(mql.matches);
      if (typeof mql.addEventListener === "function") {
        mql.addEventListener("change", handleChange);
        cleanupMedia = () => mql.removeEventListener("change", handleChange);
      } else {
        mql.addListener(handleChange);
        cleanupMedia = () => mql.removeListener(handleChange);
      }
    }

    return () => {
      window.removeEventListener("hearth-theme-change", onThemeChange);
      window.removeEventListener("storage", onStorage);
      cleanupMedia?.();
    };
  }, []);

  const setAppearance = useCallback((next: AppearanceMode) => {
    const normalized = parseAppearance(next);
    if (typeof window !== "undefined" && window.hearthTheme) {
      window.hearthTheme.set(normalized);
      setAppearanceState(parseAppearance(window.hearthTheme.get()));
    } else {
      writeStoredAppearance(normalized);
      setAppearanceState(normalized);
    }
  }, []);

  return { appearance, resolvedTheme, setAppearance };
}
