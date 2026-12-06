import React from 'react';
import { SvgIcon } from './LayoutIcons';
import { ModalDialog } from '../ModalDialog';

export interface TableColumn<T> {
  key: string;
  header: React.ReactNode;
  className?: string;
  headerClassName?: string;
  render: (row: T, index: number) => React.ReactNode;
}

export interface DataTableProps<T> {
  rows: T[];
  columns: TableColumn<T>[];
  rowKey: (row: T, index: number) => React.Key;
  className?: string;
  wrapClassName?: string;
  rowClassName?: (row: T, index: number) => string | undefined;
  onRowClick?: (row: T, index: number) => void;
  empty?: React.ReactNode;
  style?: React.CSSProperties;
}

export function DataTable<T>({
  rows,
  columns,
  rowKey,
  className = 't',
  wrapClassName,
  rowClassName,
  onRowClick,
  empty = null,
  style
}: DataTableProps<T>) {
  if (!rows.length && empty !== null) return <>{empty}</>;
  const table = (
    <table className={className} style={style}>
      <thead>
        <tr>
          {columns.map((c) => (
            <th key={c.key} className={c.headerClassName}>
              {c.header}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {rows.map((row, idx) => (
          <tr
            key={rowKey(row, idx)}
            className={rowClassName?.(row, idx)}
            onClick={onRowClick ? () => onRowClick(row, idx) : undefined}
          >
            {columns.map((c) => (
              <td key={c.key} className={c.className}>
                {c.render(row, idx)}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  );
  return wrapClassName ? <div className={wrapClassName}>{table}</div> : table;
}

export interface MetricItem {
  key?: string;
  label: React.ReactNode;
  value: React.ReactNode;
  unit?: string;
  sub?: React.ReactNode;
  tone?: string;
  className?: string;
  title?: string;
  onClick?: () => void;
}

export const MetricStrip: React.FC<{
  items: MetricItem[];
  className?: string;
  ariaLabel?: string;
}> = ({ items, className = 'metric', ariaLabel }) => (
  <div className={className} aria-label={ariaLabel}>
    {items.map((it, idx) => (
      <div
        key={it.key ?? idx}
        className={it.className}
        title={it.title}
        onClick={it.onClick}
        style={it.onClick ? { cursor: 'pointer' } : undefined}
      >
        <small>{it.label}</small>
        <b className={it.tone}>
          {it.value}
          {it.unit && <em>{it.unit}</em>}
        </b>
        {it.sub && <small>{it.sub}</small>}
      </div>
    ))}
  </div>
);

export interface FilterOption {
  value: string;
  label: string;
}

export const FilterSelect: React.FC<{
  value: string;
  onChange: (value: string) => void;
  options: FilterOption[];
  ariaLabel: string;
  className?: string;
  id?: string;
  disabled?: boolean;
}> = ({ value, onChange, options, ariaLabel, className = 'field', id, disabled }) => (
  <select
    id={id}
    className={className}
    aria-label={ariaLabel}
    value={value}
    disabled={disabled}
    onChange={(e) => onChange(e.target.value)}
  >
    {options.map((opt) => (
      <option key={opt.value} value={opt.value}>
        {opt.label}
      </option>
    ))}
  </select>
);

export interface ActionModalProps {
  open: boolean;
  title: string;
  onClose: () => void;
  onSubmit?: (e: React.FormEvent) => void;
  onConfirm?: () => void;
  maxWidth?: number;
  busy?: boolean;
  cancelLabel?: string;
  submitLabel?: string;
  busyLabel?: string;
  submitClassName?: string;
  submitDisabled?: boolean;
  formClassName?: string;
  formTestId?: string;
  submitTestId?: string;
  footClassName?: string;
  smallButtons?: boolean;
  hideFooter?: boolean;
  footerExtra?: React.ReactNode;
  children: React.ReactNode;
}

export const ActionModal: React.FC<ActionModalProps> = ({
  open,
  title,
  onClose,
  onSubmit,
  onConfirm,
  maxWidth = 520,
  busy = false,
  cancelLabel = '取消',
  submitLabel = '确认',
  busyLabel,
  submitClassName = 'btn pri',
  submitDisabled = false,
  formClassName,
  formTestId,
  submitTestId,
  footClassName,
  smallButtons = false,
  hideFooter = false,
  footerExtra,
  children
}) => {
  const btnSz = smallButtons ? ' sm' : '';
  const footer = !hideFooter && (
    <div
      className={footClassName}
      style={footClassName ? undefined : { display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 12 }}
    >
      {footerExtra}
      <button type="button" className={`btn${btnSz}`} disabled={busy} onClick={onClose}>
        {cancelLabel}
      </button>
      {(onSubmit || onConfirm) && (
        <button
          type={onSubmit ? 'submit' : 'button'}
          className={`${submitClassName}${btnSz}`}
          data-testid={submitTestId}
          disabled={busy || submitDisabled}
          onClick={onSubmit ? undefined : onConfirm}
        >
          {busy ? busyLabel || `${submitLabel}…` : submitLabel}
        </button>
      )}
    </div>
  );

  return (
    <ModalDialog open={open} title={title} maxWidth={maxWidth} onClose={() => { if (!busy) onClose(); }}>
      {onSubmit ? (
        <form className={formClassName} data-testid={formTestId} onSubmit={onSubmit}>
          {children}
          {footer}
        </form>
      ) : (
        <div className={formClassName} data-testid={formTestId}>
          {children}
          {footer}
        </div>
      )}
    </ModalDialog>
  );
};

export interface RadioSegmentOption<T extends string = string> {
  value: T;
  label: React.ReactNode;
  title?: string;
  disabled?: boolean;
}

export function SegmentedRadioGroup<T extends string = string>({
  value,
  options,
  onChange,
  ariaLabel,
  className = 'seg',
  stretch = false,
  size
}: {
  value: T | null | undefined;
  options: readonly RadioSegmentOption<T>[];
  onChange: (value: T) => void;
  ariaLabel: string;
  className?: string;
  stretch?: boolean;
  size?: 'sm';
}) {
  return (
    <div
      className={className}
      role="radiogroup"
      aria-label={ariaLabel}
      style={stretch ? { width: '100%' } : undefined}
    >
      {options.map((opt) => {
        const checked = value === opt.value;
        return (
          <button
            key={opt.value}
            type="button"
            role="radio"
            aria-checked={checked}
            disabled={opt.disabled}
            title={opt.title}
            style={stretch ? { flex: 1, justifyContent: 'center' } : undefined}
            className={`${checked ? 'on' : ''}${size === 'sm' ? ' sm' : ''}`.trim() || undefined}
            onClick={() => onChange(opt.value)}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}

export const ScopeChipPicker: React.FC<{
  options: readonly { value: string }[];
  selected: readonly string[];
  onToggle: (scope: string) => void;
  surfaceBg?: string;
}> = ({ options, selected, onToggle, surfaceBg = 'var(--cp-surface)' }) => (
  <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
    {options.map((opt) => (
      <label
        key={opt.value}
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          gap: 4,
          fontSize: 11,
          padding: '3px 7px',
          borderRadius: 6,
          border: '1px solid var(--cp-border)',
          background: surfaceBg,
          cursor: 'pointer'
        }}
      >
        <input type="checkbox" checked={selected.includes(opt.value)} onChange={() => onToggle(opt.value)} />
        <span className="num">{opt.value}</span>
      </label>
    ))}
  </div>
);

export const SearchInput: React.FC<{
  value: string;
  onChange: (value: string) => void;
  ariaLabel: string;
  placeholder: string;
  id?: string;
  inputClassName?: string;
  wrapStyle?: React.CSSProperties;
  withIcon?: boolean;
}> = ({
  value,
  onChange,
  ariaLabel,
  placeholder,
  id,
  inputClassName = 'mp-search-input',
  wrapStyle,
  withIcon = true
}) => (
  <div className="mp-search-wrap" style={wrapStyle}>
    {withIcon && (
      <span className="mp-search-ico" aria-hidden="true">
        <SvgIcon><circle cx="7.2" cy="7.2" r="4.6" /><path d="m10.8 10.8 2.8 2.8" /></SvgIcon>
      </span>
    )}
    <input
      id={id}
      type="search"
      className={inputClassName}
      aria-label={ariaLabel}
      placeholder={placeholder}
      value={value}
      onChange={(e) => onChange(e.target.value)}
    />
  </div>
);

export const DIMENSION_UNIT_OPTIONS = [
  ['mm', '毫米 (mm)'],
  ['cm', '厘米 (cm)'],
  ['m', '米 (m)'],
  ['inch', '英寸 (inch)'],
  ['ft', '英尺 (ft)']
] as const;

export function IndustryPresetGrid<T extends string>({
  options,
  value,
  onChange,
  testIdPrefix
}: {
  options: ReadonlyArray<{ id: T; label: string; subtitle: string }>;
  value: T;
  onChange: (next: T) => void;
  testIdPrefix: string;
}) {
  return (
    <div className="sec-industry-grid" role="radiogroup" aria-label="选择行业工艺预设">
      {options.map((opt) => {
        const active = value === opt.id;
        return (
          <button
            key={opt.id}
            type="button"
            role="radio"
            aria-checked={active}
            className={`sec-industry-chip ${active ? 'is-active' : ''}`}
            data-testid={`${testIdPrefix}-${opt.id}`}
            onClick={() => onChange(opt.id)}
          >
            <strong>{opt.label}</strong>
            <span>{opt.subtitle}</span>
          </button>
        );
      })}
    </div>
  );
}
