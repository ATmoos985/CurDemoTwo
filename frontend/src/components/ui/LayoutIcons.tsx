import React from 'react';

interface IconProps {
  className?: string;
}

export interface SvgIconProps {
  d?: string;
  size?: number;
  viewBox?: string;
  strokeWidth?: number;
  className?: string;
  children?: React.ReactNode;
}

export const SvgIcon: React.FC<SvgIconProps> = ({
  d,
  size = 14,
  viewBox = '0 0 16 16',
  strokeWidth = 1.5,
  className,
  children,
}) => (
  <svg
    className={className}
    viewBox={viewBox}
    width={size}
    height={size}
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    aria-hidden="true"
  >
    {d ? <path d={d} /> : children}
  </svg>
);

export const CollapseLeftIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} d="M9.5 4.25 5.75 8l3.75 3.75M13 4.25 9.25 8 13 11.75" />
);

export const ExpandLeftIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} size={11} viewBox="0 0 12 12" strokeWidth={1.6} d="M4.5 2.75 7.75 6 4.5 9.25" />
);

export const CollapseRightIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} d="M6.5 4.25 10.25 8 6.5 11.75M3 4.25 6.75 8 3 11.75" />
);

export const ExpandRightIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} size={11} viewBox="0 0 12 12" strokeWidth={1.6} d="M7.5 2.75 4.25 6 7.5 9.25" />
);

export const FocusCanvasIcon: React.FC<{ active?: boolean; className?: string }> = ({
  active = false,
  className,
}) => (
  <SvgIcon
    className={className}
    d={
      active
        ? 'M13.5 6.5h-4v-4M9.5 6.5 13.5 2.5M2.5 9.5h4v4M6.5 9.5 2.5 13.5'
        : 'M9.5 2.5h4v4M13.5 2.5 9 7M6.5 13.5h-4v-4M2.5 13.5 7 9'
    }
  />
);

export const ZoomMinusIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} size={12} viewBox="0 0 12 12" strokeWidth={1.45} d="M2.5 6h7" />
);

export const ZoomPlusIcon: React.FC<IconProps> = ({ className }) => (
  <SvgIcon className={className} size={12} viewBox="0 0 12 12" strokeWidth={1.45} d="M6 2.5v7M2.5 6h7" />
);
