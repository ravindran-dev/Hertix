import type { CSSProperties } from "react";
import { EQ_FREQUENCIES, EQ_PRESETS } from "../audio/effects";
import { useMusic, usePlaybackTime } from "../stores/music";
import { Group, Row, Switch, SwitchRow } from "../components/prefs";

const fill = (value: number, min: number, max: number) =>
  ({ "--fill": `${((value - min) / (max - min)) * 100}%` }) as CSSProperties;

/** Music playback preferences, saved automatically on this device. */
export function PlayerSettings() {
  const s = useMusic();
  const effectsSupported = usePlaybackTime((p) => p.effectsSupported);
  const normalizationStatus = usePlaybackTime((p) => p.normalizationStatus);
  const set = s.settings;
  const change = <K extends keyof typeof set>(key: K, value: (typeof set)[K]) =>
    useMusic.setState({ settings: { ...set, [key]: value } });
  const setBand = (i: number, value: number) => {
    const eq = [...set.eq];
    eq[i] = value;
    useMusic.setState({ settings: { ...set, eq, eqPreset: "Custom", eqEnabled: true } });
  };
  return (
    <div className="prefs-pane">
      <Group title="Playback">
        <SwitchRow label="Play next track automatically" checked={set.autoNext} onChange={(v) => change("autoNext", v)} />
        <SwitchRow
          label="Gapless playback"
          detail="Preloads the next track for a seamless transition."
          checked={set.gapless}
          onChange={(v) => change("gapless", v)}
        />
        <Row label="Crossfade" htmlFor="pref-crossfade">
          <select id="pref-crossfade" aria-label="Crossfade duration" value={set.crossfade} onChange={(e) => change("crossfade", +e.target.value)}>
            {[0, 1, 2, 3, 5, 8, 12].map((n) => (
              <option key={n} value={n}>{n ? `${n} seconds` : "Off"}</option>
            ))}
          </select>
        </Row>
        <Row label="Playback speed" htmlFor="pref-speed">
          <select id="pref-speed" value={set.speed} onChange={(e) => change("speed", +e.target.value)}>
            {[0.5, 0.75, 1, 1.25, 1.5, 2].map((n) => (
              <option key={n} value={n}>{n === 1 ? "Normal" : `${n}×`}</option>
            ))}
          </select>
        </Row>
        <Row label="Skip interval" htmlFor="pref-skip">
          <select id="pref-skip" value={set.skip} onChange={(e) => change("skip", +e.target.value)}>
            {[5, 10, 15, 30, 60].map((n) => (
              <option key={n} value={n}>{n} seconds</option>
            ))}
          </select>
        </Row>
        <SwitchRow
          label="Resume where you left off"
          detail="Restores the last track, queue and position after restart."
          checked={set.resume && set.remember}
          onChange={(v) => useMusic.setState({ settings: { ...set, resume: v, remember: v } })}
        />
      </Group>

      <Group
        title="Equalizer"
        aside={
          <Switch
            label="Equalizer"
            checked={set.eqEnabled}
            disabled={!effectsSupported}
            onChange={(v) => change("eqEnabled", v)}
          />
        }
        footer={!effectsSupported ? "Audio effects need Web Audio support. Basic playback and crossfade still work." : undefined}
      >
        <Row label="Preset" htmlFor="pref-eq-preset">
          <select
            id="pref-eq-preset"
            aria-label="EQ preset"
            disabled={!effectsSupported}
            value={set.eqPreset}
            onChange={(e) =>
              useMusic.setState({
                settings: {
                  ...set,
                  eqEnabled: true,
                  eqPreset: e.target.value,
                  eq: [...(EQ_PRESETS[e.target.value] || set.eq)],
                },
              })
            }
          >
            {[...Object.keys(EQ_PRESETS), "Custom"].map((p) => (
              <option key={p}>{p}</option>
            ))}
          </select>
        </Row>
        <div className="pref-eq" aria-disabled={!set.eqEnabled || !effectsSupported}>
          <div className="pref-eq-bands">
            <div className="pref-eq-scale" aria-hidden="true">
              <span>+12 dB</span>
              <span>0 dB</span>
              <span>−12 dB</span>
            </div>
            {EQ_FREQUENCIES.map((hz, i) => (
              <div className="pref-eq-band" key={hz}>
                <input
                  aria-label={`EQ ${hz} Hz`}
                  title={`${(set.eq[i] || 0) > 0 ? "+" : ""}${set.eq[i] || 0} dB`}
                  type="range"
                  min="-12"
                  max="12"
                  step="1"
                  disabled={!effectsSupported}
                  value={set.eq[i] || 0}
                  onChange={(e) => setBand(i, +e.target.value)}
                  onDoubleClick={() => setBand(i, 0)}
                />
                <span>{hz >= 1000 ? `${hz / 1000}K` : hz}</span>
              </div>
            ))}
          </div>
        </div>
      </Group>

      <Group title="Sound" footer="EQ boosts reserve headroom to avoid clipping. Double-click an EQ band to reset it.">
        <Row label="Bass boost">
          <input className="pref-slider" aria-label="Bass boost" type="range" min="0" max="12" step="1" disabled={!effectsSupported}
            style={fill(set.bass, 0, 12)} value={set.bass} onChange={(e) => change("bass", +e.target.value)} />
          <span className="pref-value">{set.bass ? `+${set.bass} dB` : "Off"}</span>
        </Row>
        <Row label="Stereo width">
          <input className="pref-slider" aria-label="Stereo width" type="range" min="0" max="1.5" step=".1" disabled={!effectsSupported}
            style={fill(set.stereoWidth, 0, 1.5)} value={set.stereoWidth} onChange={(e) => change("stereoWidth", +e.target.value)} />
          <span className="pref-value">{set.stereoWidth === 0 ? "Mono" : `${Math.round(set.stereoWidth * 100)}%`}</span>
        </Row>
        <Row label="Balance">
          <input className="pref-slider" aria-label="Stereo balance" type="range" min="-1" max="1" step=".1" disabled={!effectsSupported}
            style={fill(set.balance, -1, 1)} value={set.balance} onChange={(e) => change("balance", +e.target.value)} />
          <span className="pref-value">
            {set.balance === 0 ? "Center" : `${Math.round(Math.abs(set.balance) * 100)}% ${set.balance < 0 ? "L" : "R"}`}
          </span>
        </Row>
        <SwitchRow
          label="Sound Check"
          detail={set.normalization ? normalizationStatus || "Evens out loudness between tracks (−16 LUFS)." : "Evens out loudness between tracks."}
          checked={set.normalization}
          disabled={!effectsSupported}
          onChange={(v) => change("normalization", v)}
        />
      </Group>

      <Group title="Library" footer="Shortcuts: Space play/pause · Ctrl+F search · Ctrl+, settings · Esc close.">
        <SwitchRow label="Add finished audio downloads to the library" checked={set.autoAdd} onChange={(v) => change("autoAdd", v)} />
        <SwitchRow label="Create playlists from downloaded playlists" checked={set.autoPlaylist} onChange={(v) => change("autoPlaylist", v)} />
        <SwitchRow label="Play finished downloads right away" checked={set.autoPlay} onChange={(v) => change("autoPlay", v)} />
        <SwitchRow label="Library notifications" checked={set.notify} onChange={(v) => change("notify", v)} />
      </Group>
    </div>
  );
}
