import { isTauri } from "@tauri-apps/api/core";

/** Interface zoom levels offered in Settings → General. */
export const UI_SCALES = [
  ["1", "Default"],
  ["1.1", "Large"],
  ["1.25", "Larger"],
] as const;
export type UiScale = (typeof UI_SCALES)[number][0];
const KEY = "hertix-ui-scale";

export function getUiScale(): UiScale {
  try {
    const saved = localStorage.getItem(KEY);
    if (UI_SCALES.some(([v]) => v === saved)) return saved as UiScale;
  } catch {
    /* storage unavailable */
  }
  return "1.1";
}

/** Apply the zoom like Ctrl + in a browser, so layout stays consistent. */
export async function applyUiScale(scale: UiScale = getUiScale()) {
  try {
    localStorage.setItem(KEY, scale);
  } catch {
    /* storage unavailable */
  }
  if (isTauri()) {
    const { getCurrentWebview } = await import("@tauri-apps/api/webview");
    await getCurrentWebview().setZoom(Number(scale)).catch(() => {});
  } else {
    document.documentElement.style.setProperty("zoom", scale);
  }
}

const SIDEBAR_KEY = "hertix-sidebar-collapsed";
export function getSidebarCollapsed() {
  try {
    return localStorage.getItem(SIDEBAR_KEY) === "1";
  } catch {
    return false;
  }
}
export function setSidebarCollapsed(collapsed: boolean) {
  document.documentElement.dataset.sidebar = collapsed ? "collapsed" : "expanded";
  try {
    localStorage.setItem(SIDEBAR_KEY, collapsed ? "1" : "0");
  } catch {
    /* storage unavailable */
  }
}
