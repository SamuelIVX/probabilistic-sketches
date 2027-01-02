"use client";

import * as React from "react";

type Theme = "light" | "dark" | "system";
type ResolvedTheme = "light" | "dark";

type ThemeProviderProps = {
  children: React.ReactNode;
  defaultTheme?: Theme;
  storageKey?: string;
};

function getSystemTheme(): ResolvedTheme {
  if (typeof window === "undefined") {
    return "light";
  }
  return window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light";
}

function getStoredTheme(storageKey: string): Theme | null {
  if (typeof window === "undefined") {
    return null;
  }
  try {
    const stored = window.localStorage.getItem(storageKey);
    if (stored === "light" || stored === "dark" || stored === "system") {
      return stored;
    }
  } catch {
    // ignore
  }
  return null;
}

export function ThemeProvider({
  children,
  defaultTheme = "system",
  storageKey = "sketch-theme",
}: ThemeProviderProps) {
  const [theme, setTheme] = React.useState<Theme>(defaultTheme);
  const [systemTheme, setSystemTheme] = React.useState<ResolvedTheme>("light");
  const [mounted, setMounted] = React.useState(false);

  // Read browser preference only after mount so SSR and first client render match.
  React.useEffect(() => {
    const stored = getStoredTheme(storageKey);
    if (stored) {
      setTheme(stored);
    }
    setSystemTheme(getSystemTheme());
    setMounted(true);

    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const onChange = (e: MediaQueryListEvent) => {
      setSystemTheme(e.matches ? "dark" : "light");
    };
    mq.addEventListener("change", onChange);
    return () => mq.removeEventListener("change", onChange);
  }, [storageKey]);

  const resolvedTheme: ResolvedTheme =
    theme === "system" ? (mounted ? systemTheme : "light") : theme;

  React.useEffect(() => {
    if (!mounted) {
      return;
    }
    const root = window.document.documentElement;
    root.classList.remove("light", "dark");
    root.classList.add(resolvedTheme);
    try {
      window.localStorage.setItem(storageKey, theme);
    } catch {
      // ignore
    }
  }, [mounted, resolvedTheme, theme, storageKey]);

  const setThemeValue = (next: Theme) => {
    setTheme(next);
  };

  const toggle = () => {
    setTheme((prev) => {
      const current = prev === "system" ? systemTheme : prev;
      return current === "light" ? "dark" : "light";
    });
  };

  return (
    <ThemeContext.Provider value={{ theme, setTheme: setThemeValue, toggle, resolvedTheme }}>
      {children}
    </ThemeContext.Provider>
  );
}

const ThemeContext = React.createContext<{
  theme: Theme;
  setTheme: (next: Theme) => void;
  toggle: () => void;
  resolvedTheme: ResolvedTheme;
}>({
  theme: "system",
  setTheme: () => {},
  toggle: () => {},
  resolvedTheme: "light",
});

export function useTheme() {
  return React.useContext(ThemeContext);
}
