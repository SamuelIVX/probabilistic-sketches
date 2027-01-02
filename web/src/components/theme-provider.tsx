"use client";

import * as React from "react";

type Theme = "light" | "dark" | "system";

type ThemeProviderProps = {
  children: React.ReactNode;
  defaultTheme?: Theme;
  storageKey?: string;
};

function getSystemTheme(): "light" | "dark" {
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

  const resolvedTheme = React.useMemo(() => {
    const stored = getStoredTheme(storageKey);
    if (stored) {
      return stored;
    }
    if (theme === "system") {
      return getSystemTheme();
    }
    return theme;
  }, [theme, storageKey, defaultTheme]);

  React.useEffect(() => {
    const root = window.document.documentElement;
    root.classList.remove("light", "dark");
    root.classList.add(resolvedTheme);
    try {
      window.localStorage.setItem(storageKey, resolvedTheme);
    } catch {
      // ignore
    }
  }, [resolvedTheme, storageKey]);

  const setThemeValue = (next: Theme) => {
    setTheme(next);
    const root = window.document.documentElement;
    root.classList.remove("light", "dark");
    root.classList.add(next === "system" ? getSystemTheme() : next);
    try {
      window.localStorage.setItem(storageKey, next);
    } catch {
      // ignore
    }
  };

  const toggle = () => {
    setTheme((prev) => (prev === "light" ? "dark" : "light"));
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
  resolvedTheme: Theme;
}>({
  theme: "system",
  setTheme: () => {},
  toggle: () => {},
  resolvedTheme: "light",
});

export function useTheme() {
  return React.useContext(ThemeContext);
}
