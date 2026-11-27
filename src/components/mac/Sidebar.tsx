import {
  Album,
  ArrowDownToLine,
  Clock3,
  Folder,
  History,
  Home,
  LayoutGrid,
  ListMusic,
  MicVocal,
  Music2,
  Minus,
  Plus,
  Search,
  Square,
  X,
  Settings,
  Star,
  UserRound,
  PanelLeftClose,
  PanelLeftOpen,
} from "lucide-react";
import { useState, type ComponentType } from "react";
import { getSidebarCollapsed, setSidebarCollapsed } from "../../utils/uiScale";
import { call, desktop } from "../../api";
import { useAccount } from "../../account/auth";
import { perform, useApp } from "../../stores/app";
import { useMusic } from "../../stores/music";
import type { Page } from "../../types";

type Icon = ComponentType<{ size?: number; strokeWidth?: number }>;

/** Windows caption buttons for the frameless Hertix window. */
export function WindowControls({ onClose }: { onClose: () => void }) {
  const act = (action: string) => {
    if (desktop) void perform(() => call("window_action", { action }));
  };
  return (
    <div className="win-caption" role="group" aria-label="Window controls">
      <button className="win-caption-btn" aria-label="Minimize window" title="Minimize" onClick={() => act("minimize")}><Minus size={15} strokeWidth={1.4} /></button>
      <button className="win-caption-btn" aria-label="Maximize window" title="Maximize" onClick={() => act("maximize")}><Square size={12} strokeWidth={1.4} /></button>
      <button className="win-caption-btn close" aria-label="Close window" title="Close" onClick={onClose}><X size={16} strokeWidth={1.4} /></button>
    </div>
  );
}

function Item({ label, Icon, active, badge, onClick }: { label: string; Icon: Icon; active: boolean; badge?: number; onClick: () => void }) {
  return (
    <button className={`mac-nav-item ${active ? "active" : ""}`} aria-current={active ? "page" : undefined} title={label} onClick={onClick}>
      <Icon size={18} strokeWidth={1.75} />
      <span>{label}</span>
      {badge ? <small className="mac-badge">{badge}</small> : null}
    </button>
  );
}

const top: { page: Page; label: string; Icon: Icon }[] = [
  { page: "search", label: "Search", Icon: Search },
  { page: "dashboard", label: "Home", Icon: Home },
  { page: "explore", label: "Explore", Icon: LayoutGrid },
  { page: "downloads", label: "Downloads", Icon: ArrowDownToLine },
  { page: "history", label: "History", Icon: History },
];
const library: { tab: string; Icon: Icon }[] = [
  { tab: "Recently Added", Icon: Clock3 },
  { tab: "Artists", Icon: MicVocal },
  { tab: "Albums", Icon: Album },
  { tab: "Songs", Icon: Music2 },
  { tab: "Favorites", Icon: Star },
  { tab: "Recently Played", Icon: History },
  { tab: "Folders", Icon: Folder },
];

export default function Sidebar({ activeDownloads }: { activeDownloads: number }) {
  const { page, navigate, libraryTab, showLibrary } = useApp();
  const playlists = useMusic((s) => s.playlists);
  const selectedPlaylist = useMusic((s) => s.selectedPlaylist);
  const account = useAccount();
  const user = account.user;
  const name = user ? String(user.user_metadata?.display_name || user.user_metadata?.full_name || user.email || "Account") : "Sign in";
  const avatar = user?.user_metadata?.avatar_url || user?.user_metadata?.picture;
  const [collapsed, setCollapsed] = useState(getSidebarCollapsed);
  const toggle = () => {
    setSidebarCollapsed(!collapsed);
    setCollapsed(!collapsed);
  };
  const openPlaylist = (id: string | null) => {
    useMusic.setState({ selectedPlaylist: id });
    navigate("playlists");
  };
  return (
    <aside className={`mac-sidebar${collapsed ? " collapsed" : ""}`} aria-label="Sidebar">
      <div className="mac-sidebar-top" data-tauri-drag-region>
        {collapsed ? (
          <img className="mac-sidebar-mark" src="/hertix-symbol.png" alt="Hertix" data-tauri-drag-region />
        ) : (
          <>
            <img className="mac-sidebar-logo on-light" src="/hertix-logo-light.png" alt="Hertix" data-tauri-drag-region />
            <img className="mac-sidebar-logo on-dark" src="/hertix-logo.png" alt="" aria-hidden="true" data-tauri-drag-region />
          </>
        )}
        <button
          className="mac-sidebar-toggle"
          aria-label={collapsed ? "Show sidebar" : "Hide sidebar"}
          aria-expanded={!collapsed}
          title={collapsed ? "Show sidebar" : "Hide sidebar"}
          onClick={toggle}
        >
          {collapsed ? <PanelLeftOpen size={18} strokeWidth={1.75} /> : <PanelLeftClose size={18} strokeWidth={1.75} />}
        </button>
      </div>
      <nav className="mac-nav" aria-label="Main navigation">
        <div className="mac-nav-group">
          {top.map(({ page: p, label, Icon }) => (
            <Item key={p} label={label} Icon={Icon} active={page === p} badge={p === "downloads" ? activeDownloads : undefined} onClick={() => navigate(p)} />
          ))}
        </div>
        <div className="mac-nav-group">
          <div className="mac-nav-heading">Library</div>
          {library.map(({ tab, Icon }) => (
            <Item key={tab} label={tab} Icon={Icon} active={page === "library" && libraryTab === tab} onClick={() => showLibrary(tab)} />
          ))}
        </div>
        <div className="mac-nav-group">
          <div className="mac-nav-heading">
            <span>Playlists</span>
            <button className="mac-heading-action" aria-label="New playlist" title="New playlist" onClick={() => { openPlaylist(null); setTimeout(() => window.dispatchEvent(new Event("hertix:new-playlist")), 0); }}><Plus size={13} /></button>
          </div>
          <Item label="All Playlists" Icon={LayoutGrid} active={page === "playlists" && !selectedPlaylist} onClick={() => openPlaylist(null)} />
          {playlists.map((p) => (
            <Item key={p.id} label={p.title} Icon={ListMusic} active={page === "playlists" && selectedPlaylist === p.id} onClick={() => openPlaylist(p.id)} />
          ))}
        </div>
      </nav>
      <div className="mac-profile">
        <button className={`mac-profile-main ${page === "account" ? "active" : ""}`} onClick={() => navigate("account")} aria-label="Account" title={name}>
          <span className="mac-avatar">{avatar ? <img src={String(avatar)} alt="" /> : user ? name.trim().charAt(0).toUpperCase() : <UserRound size={15} />}</span>
          <span className="mac-profile-name">{name}</span>
        </button>
        <button className={`mac-icon-button ${page === "settings" || page === "about" ? "active" : ""}`} aria-label="Settings" title="Settings (Ctrl+,)" onClick={() => navigate("settings")}><Settings size={18} strokeWidth={1.75} /></button>
      </div>
    </aside>
  );
}
