import React from 'react';
import {
  STUDIO_ACCENT_PRESETS,
  StudioAccentColor
} from '../../store/studioSettings';
import { NumberInput } from './NumberInput';

export interface SettingsGroupCardProps {
  id?: string;
  title?: React.ReactNode;
  badge?: React.ReactNode;
  action?: React.ReactNode;
  ariaLabelledBy?: string;
  titleId?: string;
  className?: string;
  children: React.ReactNode;
}

/**
 * 极简纯白分组列表容器：对齐参考图的纯白圆角分组容器 + 可选顶部标题栏。
 */
export const SettingsGroupCard: React.FC<SettingsGroupCardProps> = ({
  id,
  title,
  badge,
  action,
  ariaLabelledBy,
  titleId,
  className = '',
  children
}) => {
  return (
    <section
      id={id}
      aria-labelledby={ariaLabelledBy || (title && titleId ? titleId : undefined)}
      className={`mp-cfg-card ${className}`.trim()}
    >
      {(title || badge || action) && (
        <header className="mp-cfg-group-head">
          <div className="mp-cfg-group-title-wrap">
            {title && (
              <h2 id={titleId} className="mp-cfg-group-title">
                {title}
              </h2>
            )}
            {badge}
          </div>
          {action && <div className="mp-cfg-group-action">{action}</div>}
        </header>
      )}
      <div className="mp-cfg-list">{children}</div>
    </section>
  );
};

export interface SettingsRowProps {
  label: React.ReactNode;
  description?: React.ReactNode;
  htmlFor?: string;
  rowId?: string;
  highlighted?: boolean;
  stacked?: boolean;
  className?: string;
  dataAttributes?: Record<string, string>;
  children: React.ReactNode;
}

/**
 * 极简单行设置项：左标签（+ 可选极简副说明），右控件，1px 极淡底部分隔线。
 */
export const SettingsRow: React.FC<SettingsRowProps> = ({
  label,
  description,
  htmlFor,
  rowId,
  highlighted = false,
  stacked = false,
  className = '',
  dataAttributes,
  children
}) => {
  return (
    <div
      id={rowId}
      className={`mp-cfg-row ${stacked ? 'is-stacked' : ''} ${
        highlighted ? 'is-highlighted' : ''
      } ${className}`.trim()}
      {...dataAttributes}
    >
      <div className="mp-cfg-row-meta">
        {htmlFor ? (
          <label htmlFor={htmlFor} className="mp-cfg-row-label">
            {label}
          </label>
        ) : (
          <div className="mp-cfg-row-label">{label}</div>
        )}
        {description && <div className="mp-cfg-row-desc">{description}</div>}
      </div>
      <div className="mp-cfg-row-ctrl">{children}</div>
    </div>
  );
};

export interface SegmentedOption<T extends string> {
  value: T;
  label: string;
  title?: string;
}

export interface SegmentedPillProps<T extends string> {
  options: SegmentedOption<T>[];
  value: T;
  onChange: (next: T) => void;
  ariaLabel: string;
  size?: 'sm' | 'md';
  id?: string;
}

/**
 * 浅灰轨道 + 淡蓝高亮选中胶囊分段控制器。
 */
export function SegmentedPill<T extends string>({
  options,
  value,
  onChange,
  ariaLabel,
  size = 'md',
  id
}: SegmentedPillProps<T>) {
  return (
    <div
      id={id}
      className={`mp-cfg-seg size-${size}`}
      role="radiogroup"
      aria-label={ariaLabel}
    >
      {options.map((opt) => {
        const active = opt.value === value;
        return (
          <button
            key={opt.value}
            type="button"
            role="radio"
            aria-checked={active}
            title={opt.title}
            className={`mp-cfg-seg-btn ${active ? 'is-active' : ''}`}
            onClick={() => onChange(opt.value)}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}

export interface BinarySegmentedProps {
  checked: boolean;
  onChange: (next: boolean) => void;
  ariaLabel: string;
  offLabel?: string;
  onLabel?: string;
  id?: string;
}

/**
 * 二态切换胶囊：默认「关闭 | 开启」。
 */
export const BinarySegmented: React.FC<BinarySegmentedProps> = ({
  checked,
  onChange,
  ariaLabel,
  offLabel = '关闭',
  onLabel = '开启',
  id
}) => {
  return (
    <SegmentedPill<'off' | 'on'>
      id={id}
      ariaLabel={ariaLabel}
      value={checked ? 'on' : 'off'}
      options={[
        { value: 'off', label: offLabel },
        { value: 'on', label: onLabel }
      ]}
      onChange={(next) => onChange(next === 'on')}
    />
  );
};

export interface AccentColorPickerProps {
  value: StudioAccentColor;
  onChange: (next: StudioAccentColor) => void;
}

/**
 * 全局强调色圆点选择器。
 */
export const AccentColorPicker: React.FC<AccentColorPickerProps> = ({
  value,
  onChange
}) => {
  return (
    <div className="mp-accent-dots" role="radiogroup" aria-label="全局强调色">
      {STUDIO_ACCENT_PRESETS.map((preset) => {
        const active = preset.id === value;
        return (
          <button
            key={preset.id}
            type="button"
            role="radio"
            aria-checked={active}
            aria-label={preset.label}
            title={preset.label}
            className={`mp-accent-dot ${active ? 'is-active' : ''}`}
            style={{ '--dot-color': preset.swatch } as React.CSSProperties}
            onClick={() => onChange(preset.id)}
          />
        );
      })}
    </div>
  );
};

export interface PresetNumberControlProps {
  id: string;
  ariaLabel: string;
  value: number;
  presets: readonly { value: number; label: string }[];
  unit: string;
  min: number;
  max: number;
  step?: number;
  integer?: boolean;
  inputWidth?: number;
  customSuffix?: string;
  onChange: (next: number) => void;
}

export const PresetNumberControl: React.FC<PresetNumberControlProps> = ({
  id,
  ariaLabel,
  value,
  presets,
  unit,
  min,
  max,
  step = 1,
  integer = true,
  inputWidth = 58,
  customSuffix = unit,
  onChange
}) => {
  const isPreset = presets.some((p) => p.value === value);
  return (
    <div style={{ display: 'inline-flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
      <SegmentedPill<string>
        ariaLabel={ariaLabel}
        size="sm"
        value={isPreset ? String(value) : 'custom'}
        options={[
          ...presets.map((p) => ({ value: String(p.value), label: p.label })),
          ...(isPreset ? [] : [{ value: 'custom', label: `${value}${customSuffix}` }])
        ]}
        onChange={(v) => {
          if (v !== 'custom') onChange(Number(v));
        }}
      />
      <div className="settings-unit-input">
        <NumberInput
          id={id}
          min={min}
          max={max}
          step={step}
          integer={integer}
          className="field num"
          style={{ width: inputWidth }}
          value={value}
          onValueChange={onChange}
        />
        <span>{unit}</span>
      </div>
    </div>
  );
};
