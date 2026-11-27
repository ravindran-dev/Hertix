import { useState } from "react";
import type { Settings as SettingsType, EngineVersion } from "../types";
import { call, choose, confirmAction } from "../api";
import { useApp, perform } from "../stores/app";
import {
  FolderOpen,
  RotateCcw,
  RefreshCw,
  LoaderCircle,
  Check,
  AlertCircle,
} from "lucide-react";
import { bytes } from "../utils/media";
import Diagnostics from "../components/Diagnostics";
import { Group, Row, Segmented, SwitchRow } from "../components/prefs";
import { PlayerSettings } from "./PlaybackSettings";
import { UI_SCALES, applyUiScale, getUiScale, type UiScale } from "../utils/uiScale";

export function EnginePanel({
  versions,
  busy,
  refresh,
}: {
  versions: EngineVersion[];
  busy: boolean;
  refresh: () => void;
}) {
  return (
    <>
      <div className="engine-list">
        {versions.map((v) => (
          <div className="engine-row" key={v.name}>
            <span className={`engine-status ${v.error ? "bad" : "good"}`}>
              {v.error ? <AlertCircle size={17} /> : <Check size={17} />}
            </span>
            <div>
              <strong>{v.name}</strong>
              <small>{v.version || v.error}</small>
              <small className="muted wrap">{v.path}</small>
            </div>
          </div>
        ))}
      </div>
      <button className="secondary" disabled={busy} onClick={refresh}>
        {busy ? <LoaderCircle className="spin" size={15} /> : <RefreshCw size={15} />}{" "}
        {busy ? "Checking engines…" : "Check versions"}
      </button>
    </>
  );
}

const TABS = [
  ["general", "General"],
  ["playback", "Playback"],
  ["downloads", "Downloads"],
  ["advanced", "Advanced"],
] as const;
type Tab = (typeof TABS)[number][0];

export default function SettingsPage({
  versions,
  refresh,
  checking,
}: {
  versions: EngineVersion[];
  refresh: () => void;
  checking: boolean;
}) {
  const db = useApp((st) => st.db)!;
  const [s, setS] = useState<SettingsType>(db.settings);
  const [tab, setTab] = useState<Tab>("general");
  const [uiScale, setUiScale] = useState<UiScale>(getUiScale);
  const [saving, setSaving] = useState(false);
  const [updating, setUpdating] = useState(false);
  const [free, setFree] = useState<{ download: number; temp: number; zip: number } | null>(null);
  const dirty = JSON.stringify(s) !== JSON.stringify(db.settings);

  const change = <K extends keyof SettingsType>(k: K, v: SettingsType[K]) =>
    setS((prev) => ({ ...prev, [k]: v }));
  const persist = async (next: SettingsType) => {
    await call("save_settings", { settings: next });
    const current = useApp.getState().db;
    if (current) useApp.getState().setDb({ ...current, settings: next });
  };
  const save = async () => {
    setSaving(true);
    await perform(async () => {
      await persist(s);
      useApp.getState().notify("Settings saved.");
    });
    setSaving(false);
  };
  // Appearance applies immediately, like macOS, without touching other edits.
  const setTheme = (theme: string) => {
    setS((prev) => ({ ...prev, theme }));
    void perform(() => persist({ ...db.settings, theme }));
  };

  const id = (key: string) => `pref-${key}`;
  const folder = (key: "downloadDir" | "tempDir" | "zipDir", label: string, detail?: string) => (
    <Row label={label} detail={detail}>
      <div className="pref-path">
        <span title={s[key]}>{s[key] || "Not set"}</span>
        <button
          type="button"
          className="pref-button"
          aria-label={`Choose ${label}`}
          onClick={() =>
            void perform(async () => {
              const p = await choose(true);
              if (p) change(key, p);
            })
          }
        >
          <FolderOpen size={13} /> Choose…
        </button>
      </div>
    </Row>
  );
  const file = (key: "ytDlpPath" | "ffmpegPath" | "ffprobePath" | "cookiesFile", label: string, detail?: string) => (
    <Row label={label} detail={detail} htmlFor={id(key)} stacked>
      <input id={id(key)} type="text" autoComplete="off" placeholder="Default" value={s[key]} onChange={(e) => change(key, e.target.value)} />
      <button
        type="button"
        className="pref-button"
        aria-label={`Choose ${label}`}
        onClick={() =>
          void perform(async () => {
            const p = await choose(false);
            if (p) change(key, p);
          })
        }
      >
        Choose…
      </button>
    </Row>
  );
  const toggle = (key: keyof SettingsType, label: string, detail?: string) => (
    <SwitchRow label={label} detail={detail} checked={Boolean(s[key])} onChange={(v) => change(key, v as never)} />
  );
  const select = (key: keyof SettingsType, label: string, options: [string, string][], detail?: string) => (
    <Row label={label} detail={detail} htmlFor={id(key)}>
      <select id={id(key)} value={String(s[key])} onChange={(e) => change(key, e.target.value as never)}>
        {options.map(([v, l]) => (
          <option key={v} value={v}>{l}</option>
        ))}
      </select>
    </Row>
  );
  const number = (
    key:
      | "concurrency" | "retries" | "fragments" | "socketTimeout" | "ffmpegConcurrency" | "hostConcurrency"
      | "bandwidthLimit" | "retryBackoff" | "progressHz" | "diskSafetyMb" | "fragmentBudget" | "prefetch",
    label: string,
    min: number,
    max: number,
    detail?: string,
  ) => (
    <Row label={label} detail={detail} htmlFor={id(key)}>
      <input id={id(key)} type="number" min={min} max={max} value={s[key]} onChange={(e) => change(key, Number(e.target.value))} />
    </Row>
  );
  const text = (key: "filenameTemplate" | "playlistTemplate" | "proxy", label: string, detail?: string) => (
    <Row label={label} detail={detail} htmlFor={id(key)} stacked>
      <input id={id(key)} type={key === "proxy" ? "password" : "text"} autoComplete="off" value={s[key]} onChange={(e) => change(key, e.target.value)} />
    </Row>
  );

  return (
    <div className="prefs">
      <div className="prefs-header">
        <h1>Settings</h1>
        {tab !== "playback" && (
          <button className="prefs-save" disabled={saving || !dirty} onClick={() => void save()}>
            {saving && <LoaderCircle className="spin" size={14} />}
            {saving ? "Saving…" : "Save changes"}
          </button>
        )}
      </div>
      <div className="prefs-tabs">
        <Segmented label="Settings section" value={tab} options={TABS} onChange={setTab} />
      </div>

      {tab === "general" && (
        <>
          <Group title="Appearance">
            <Row label="Theme">
              <Segmented
                label="Theme"
                value={(s.theme === "dark" || s.theme === "system" ? s.theme : "light") as "light" | "dark" | "system"}
                options={[["light", "Light"], ["dark", "Dark"], ["system", "Auto"]] as const}
                onChange={setTheme}
              />
            </Row>
            <Row label="Interface size" detail="Zooms the whole window, like Ctrl + in a browser.">
              <Segmented
                label="Interface size"
                value={uiScale}
                options={UI_SCALES}
                onChange={(v) => {
                  setUiScale(v);
                  void applyUiScale(v);
                }}
              />
            </Row>
          </Group>
          <Group title="Storage">
            {folder("downloadDir", "Download folder")}
          </Group>
          <Group title="Startup">
            {toggle("startWithWindows", "Open Hertix when Windows starts")}
            {toggle("startMinimized", "Start hidden in the system tray")}
            {toggle("notifications", "Notifications", "Tell me when downloads finish or need attention.")}
          </Group>
        </>
      )}

      {tab === "playback" && <PlayerSettings />}

      {tab === "downloads" && (
        <>
          <Group title="Quality" footer="320 kbps can't add detail that the source doesn't have.">
            {select("audioQuality", "Default MP3 quality", [
              ["128", "128 kbps"], ["192", "192 kbps"], ["256", "256 kbps"], ["320", "320 kbps"], ["best", "Best available"],
            ])}
            {select("videoQuality", "Video resolution", [
              ["best", "Best available"], ["2160", "4K (2160p)"], ["1440", "1440p"], ["1080", "1080p"], ["720", "720p"], ["480", "480p"],
            ])}
            {select("container", "Video format", [["mp4", "MP4"], ["mkv", "MKV"]])}
            {select("codec", "Prefer", [["compatible", "Best compatibility"], ["quality", "Highest quality"]])}
          </Group>
          <Group title="Behavior">
            {toggle("autoStart", "Start downloads automatically")}
            {number("concurrency", "Concurrent downloads", 1, s.advancedConcurrency ? 12 : 6)}
            {select("duplicate", "If a file already exists", [
              ["skip", "Skip it"], ["rename", "Keep both"], ["overwrite", "Replace it"],
            ])}
            {toggle("embedThumbnail", "Add cover art")}
            {toggle("embedMetadata", "Add title and artist tags")}
          </Group>
          <Group title="Playlists">
            {toggle("preserveOrder", "Keep playlist order")}
            {toggle("autoZip", "Create a ZIP when a playlist finishes")}
            {s.autoZip && toggle("keepFolder", "Keep the folder after zipping")}
            {s.autoZip && toggle("zipPartial", "Zip even if some items failed", "The archive is labeled incomplete.")}
          </Group>
        </>
      )}

      {tab === "advanced" && (
        <>
          <Group title="Folders">
            {folder("tempDir", "Temporary files", "Partial downloads are kept here so they can resume.")}
            {folder("zipDir", "ZIP archives")}
            <Row label="Free space">
              <button type="button" className="pref-button" onClick={() => void perform(async () => setFree(await call("disk_space")))}>
                Check
              </button>
              {free && (
                <span className="pref-value">
                  {bytes(free.download)} · {bytes(free.temp)} · {bytes(free.zip)}
                </span>
              )}
            </Row>
          </Group>
          <Group title="File names">
            {text("filenameTemplate", "File name format", "yt-dlp template, e.g. %(title).150B [%(id)s].%(ext)s")}
            {text("playlistTemplate", "Playlist item format", "Use %(playlist_index)03d to number items.")}
          </Group>
          <Group title="Network">
            {number("bandwidthLimit", "Speed limit (bytes/s)", 0, 1000000000, "0 means unlimited.")}
            {text("proxy", "Proxy", "Optional http(s) or SOCKS proxy URL.")}
            {file("cookiesFile", "Cookies file", "Netscape-format cookies you supply.")}
            {number("socketTimeout", "Timeout (seconds)", 5, 300)}
            {number("retries", "Retries", 0, 20)}
            {number("retryBackoff", "Retry delay (seconds)", 1, 60)}
          </Group>
          <Group title="Performance" footer="Higher concurrency can make YouTube throttle downloads.">
            {toggle("adaptiveConcurrency", "Adapt to throttling automatically")}
            {toggle("advancedConcurrency", "Allow up to 12 downloads at once")}
            {number("ffmpegConcurrency", "Simultaneous conversions", 1, 4)}
            {number("hostConcurrency", "Connections per host", 1, 12)}
            {number("fragments", "Fragments per download", 1, 8)}
            {number("fragmentBudget", "Total fragment budget", 12, 64)}
            {number("prefetch", "Playlist staging window", 8, 64)}
            {number("progressHz", "Progress updates per second", 1, 10)}
            {number("diskSafetyMb", "Keep free on disk (MiB)", 64, 4096)}
          </Group>
          <Group title="Media engine" footer="Leave paths empty to use the bundled engines. FFmpeg and FFprobe should come from the same build.">
            <div className="pref-row stacked">
              <EnginePanel versions={versions} busy={checking} refresh={refresh} />
            </div>
            <Row label="yt-dlp updates">
              <button
                type="button"
                className="pref-button"
                disabled={updating}
                onClick={() =>
                  void perform(async () => {
                    setUpdating(true);
                    try {
                      const result = await call<string>("update_engine");
                      useApp.getState().notify(result || "Engine update finished.");
                      refresh();
                    } finally {
                      setUpdating(false);
                    }
                  })
                }
              >
                {updating ? <LoaderCircle className="spin" size={13} /> : <RefreshCw size={13} />}
                {updating ? "Updating…" : "Update now"}
              </button>
            </Row>
            {file("ytDlpPath", "Custom yt-dlp")}
            {file("ffmpegPath", "Custom FFmpeg")}
            {file("ffprobePath", "Custom FFprobe")}
          </Group>
          <Group title="Troubleshooting">
            {select("logging", "Logging", [["normal", "Normal"], ["verbose", "Verbose"]])}
            <Row label="Logs and temporary data">
              <button type="button" className="pref-button" onClick={() => void perform(() => call("open_output", { kind: "logs" }))}>
                <FolderOpen size={13} /> Open logs
              </button>
              <button
                type="button"
                className="pref-button"
                onClick={() =>
                  void perform(async () => {
                    if (await confirmAction("Remove temporary data for finished downloads? Failed downloads may need to start over.")) {
                      await call("clean_temporary");
                      useApp.getState().notify("Temporary data removed.");
                    }
                  })
                }
              >
                Clean up
              </button>
            </Row>
            <Row label="Reset all settings" detail="Restores defaults; save to apply.">
              <button
                type="button"
                className="pref-button danger"
                onClick={() =>
                  void perform(async () => {
                    if (await confirmAction("Reset preferences to defaults? Save changes to apply the reset."))
                      setS(await call<SettingsType>("default_settings"));
                  })
                }
              >
                <RotateCcw size={13} /> Reset…
              </button>
            </Row>
          </Group>
          <Diagnostics />
        </>
      )}
    </div>
  );
}
