import {
  ListMusic,
  MessageSquareQuote,
  Pause,
  Play,
  Repeat,
  Repeat1,
  Shuffle,
  SkipBack,
  SkipForward,
  Volume,
  Volume1,
  Volume2,
  VolumeX,
  X,
} from "lucide-react";
import { useRef, type CSSProperties } from "react";
import { useApp } from "../../stores/app";
import { seek, togglePlayerPanel, toggleShuffle, useMusic, usePlaybackTime } from "../../stores/music";
import type { Track } from "../../stores/music";
import { Artwork, clock, Lyrics } from "../Player";

/** Thin progress line inside the player's centre display; click or drag to seek. */
function Scrubber() {
  const { position, duration } = usePlaybackTime();
  const value = Math.min(position, duration || 1);
  return (
    <div className="mac-scrubber">
      <span>{clock(position)}</span>
      <input
        aria-label="Playback position"
        type="range"
        min="0"
        max={duration || 1}
        step=".1"
        value={value}
        style={{ "--fill": `${duration ? (value / duration) * 100 : 0}%` } as CSSProperties}
        onChange={(e) => seek(+e.target.value)}
      />
      <span>{duration ? `-${clock(Math.max(0, duration - position))}` : "0:00"}</span>
    </div>
  );
}

/** Floating, frosted playback bar centred over the content area. */
export function PlaybackPill({ track }: { track?: Track }) {
  const s = useMusic();
  const inspector = useApp((a) => a.inspector);
  const toggleInspector = useApp((a) => a.toggleInspector);
  const lastVolume = useRef(0.8);
  const muted = s.volume === 0;
  const VolumeIcon = muted ? VolumeX : s.volume < 0.34 ? Volume : s.volume < 0.67 ? Volume1 : Volume2;
  return (
    <div className="mac-player">
      <div className="mac-player-transport">
        <button className={`mac-pbtn small ${s.shuffle ? "on" : ""}`} aria-label="Shuffle" aria-pressed={s.shuffle} title="Shuffle" onClick={toggleShuffle}><Shuffle size={14} /></button>
        <button className="mac-pbtn" aria-label="Previous track" title="Previous" onClick={() => s.next(-1)}><SkipBack size={17} fill="currentColor" /></button>
        <button className="mac-pbtn play" aria-label={s.playing ? "Pause" : "Play"} title={s.playing ? "Pause" : "Play"} disabled={!s.queue.length} onClick={s.toggle}>
          {s.playing ? <Pause size={22} fill="currentColor" /> : <Play size={22} fill="currentColor" />}
        </button>
        <button className="mac-pbtn" aria-label="Next track" title="Next" onClick={() => s.next()}><SkipForward size={17} fill="currentColor" /></button>
        <button className={`mac-pbtn small ${s.repeat !== "off" ? "on" : ""}`} aria-label={`Repeat: ${s.repeat}`} title={`Repeat: ${s.repeat}`} onClick={() => useMusic.setState({ repeat: s.repeat === "off" ? "all" : s.repeat === "all" ? "one" : "off" })}>
          {s.repeat === "one" ? <Repeat1 size={14} /> : <Repeat size={14} />}
        </button>
      </div>
      <div className={`mac-player-display ${track ? "" : "idle"}`}>
        {track ? (
          <>
            <button className="mac-player-art" aria-label="Open Now Playing" title="Open Now Playing" onClick={togglePlayerPanel}><Artwork track={track} small /></button>
            <div className="mac-player-meta">
              <button className="mac-player-title" onClick={togglePlayerPanel}><strong>{track.title}</strong><small>{track.artist}{track.album ? ` — ${track.album}` : ""}</small></button>
              <Scrubber />
            </div>
          </>
        ) : (
          <img className="mac-player-logo" src="/hertix-symbol.png" alt="Hertix" />
        )}
      </div>
      <div className="mac-player-actions">
        <button className={`mac-pbtn small ${inspector === "lyrics" ? "on" : ""}`} aria-label="Lyrics" aria-pressed={inspector === "lyrics"} title="Lyrics (Ctrl+L)" onClick={() => toggleInspector("lyrics")}><MessageSquareQuote size={15} /></button>
        <button className={`mac-pbtn small ${inspector === "queue" ? "on" : ""}`} aria-label="Up Next" aria-pressed={inspector === "queue"} title="Up Next" onClick={() => toggleInspector("queue")}><ListMusic size={16} /></button>
        <div className="mac-volume">
          <button className="mac-pbtn small" aria-label={muted ? "Unmute" : "Mute"} title={muted ? "Unmute" : "Mute"} onClick={() => { if (!muted) lastVolume.current = s.volume; useMusic.setState({ volume: muted ? lastVolume.current || 0.8 : 0 }); }}><VolumeIcon size={16} /></button>
          <div className="mac-volume-pop">
            <input aria-label="Mini player volume" type="range" min="0" max="1" step=".01" value={s.volume} style={{ "--fill": `${s.volume * 100}%` } as CSSProperties} onChange={(e) => useMusic.setState({ volume: +e.target.value })} />
          </div>
        </div>
      </div>
    </div>
  );
}

/** Up Next list for the inspector. */
function UpNext() {
  const s = useMusic();
  const upcoming = s.queue.slice(s.index + 1, s.index + 101);
  const current = s.tracks.find((t) => t.id === s.queue[s.index]);
  return (
    <div className="mac-queue">
      {current && <>
        <div className="mac-queue-label">Playing</div>
        <div className="mac-queue-row current"><Artwork track={current} small /><span><strong>{current.title}</strong><small>{current.artist}</small></span></div>
      </>}
      <div className="mac-queue-label">
        <span>Up Next</span>
        {upcoming.length > 0 && <button className="mac-link" onClick={() => useMusic.setState({ queue: s.queue.slice(0, s.index + 1) })}>Clear</button>}
      </div>
      {upcoming.length === 0 && <p className="mac-muted">Nothing queued. Choose “Play Next” or “Add to Queue” on any song.</p>}
      {upcoming.map((id, i) => {
        const t = s.tracks.find((x) => x.id === id);
        const index = s.index + 1 + i;
        return t && (
          <div className="mac-queue-row" key={`${id}-${index}`}>
            <button className="mac-queue-play" onClick={() => useMusic.setState({ index, request: s.request + 1, playing: true })}>
              <Artwork track={t} small /><span><strong>{t.title}</strong><small>{t.artist}</small></span>
            </button>
            <button className="mac-icon-button" aria-label={`Remove ${t.title} from queue`} onClick={() => useMusic.setState({ queue: s.queue.filter((_, n) => n !== index) })}><X size={13} /></button>
          </div>
        );
      })}
    </div>
  );
}

/** Right-hand panel for lyrics or the play queue, like the Music app's inspector. */
export function Inspector({ track }: { track?: Track }) {
  const inspector = useApp((a) => a.inspector);
  const toggleInspector = useApp((a) => a.toggleInspector);
  if (!inspector) return null;
  return (
    <aside className="mac-inspector" aria-label={inspector === "lyrics" ? "Lyrics" : "Up Next"}>
      <div className="mac-inspector-head">
        <div className="mac-segmented" role="tablist">
          <button role="tab" aria-selected={inspector === "lyrics"} className={inspector === "lyrics" ? "selected" : ""} onClick={() => inspector !== "lyrics" && toggleInspector("lyrics")}>Lyrics</button>
          <button role="tab" aria-selected={inspector === "queue"} className={inspector === "queue" ? "selected" : ""} onClick={() => inspector !== "queue" && toggleInspector("queue")}>Up Next</button>
        </div>
        <button className="mac-icon-button" aria-label="Close panel" onClick={() => useApp.setState({ inspector: null })}><X size={15} /></button>
      </div>
      <div className="mac-inspector-body">
        {inspector === "lyrics" ? <Lyrics track={track} /> : <UpNext />}
      </div>
    </aside>
  );
}
