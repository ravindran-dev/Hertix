import type { ReactNode } from "react";
import "./prefs.css";

/** A titled, rounded inset list in the style of macOS System Settings. */
export function Group({
  title,
  footer,
  children,
  aside,
}: {
  title?: string;
  footer?: ReactNode;
  children: ReactNode;
  aside?: ReactNode;
}) {
  return (
    <section className="pref-group">
      {(title || aside) && (
        <div className="pref-group-head">
          {title && <h3>{title}</h3>}
          {aside}
        </div>
      )}
      <div className="pref-list">{children}</div>
      {footer && <p className="pref-footer">{footer}</p>}
    </section>
  );
}

/** One row: label (and optional detail) on the left, control on the right. */
export function Row({
  label,
  detail,
  htmlFor,
  children,
  stacked,
}: {
  label: string;
  detail?: ReactNode;
  htmlFor?: string;
  children?: ReactNode;
  stacked?: boolean;
}) {
  return (
    <div className={`pref-row${stacked ? " stacked" : ""}`}>
      <div className="pref-label">
        {htmlFor ? <label htmlFor={htmlFor}>{label}</label> : <span>{label}</span>}
        {detail && <small>{detail}</small>}
      </div>
      {children && <div className="pref-control">{children}</div>}
    </div>
  );
}

/** A labelled on/off switch row. */
export function SwitchRow({
  label,
  detail,
  checked,
  onChange,
  disabled,
}: {
  label: string;
  detail?: ReactNode;
  checked: boolean;
  onChange: (value: boolean) => void;
  disabled?: boolean;
}) {
  return (
    <label className="pref-row pref-switch-row">
      <div className="pref-label">
        <span>{label}</span>
        {detail && <small>{detail}</small>}
      </div>
      <Switch label={label} checked={checked} onChange={onChange} disabled={disabled} />
    </label>
  );
}

export function Switch({
  label,
  checked,
  onChange,
  disabled,
}: {
  label: string;
  checked: boolean;
  onChange: (value: boolean) => void;
  disabled?: boolean;
}) {
  return (
    <input
      className="pref-switch"
      type="checkbox"
      role="switch"
      aria-label={label}
      checked={checked}
      disabled={disabled}
      onChange={(e) => onChange(e.target.checked)}
    />
  );
}

/** Segmented control; `value` is one of the option keys. */
export function Segmented<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: readonly (readonly [T, string])[];
  onChange: (value: T) => void;
}) {
  return (
    <div className="pref-segmented" role="radiogroup" aria-label={label}>
      {options.map(([key, text]) => (
        <button
          key={key}
          type="button"
          role="radio"
          aria-checked={value === key}
          className={value === key ? "active" : ""}
          onClick={() => onChange(key)}
        >
          {text}
        </button>
      ))}
    </div>
  );
}
