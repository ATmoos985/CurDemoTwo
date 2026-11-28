import React from 'react';

interface IconProps {
  className?: string;
}

/** 收起左侧栏图标：极简线性双左折线（ChevronsLeft） */
export const CollapseLeftIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 16 16"
    width="14"
    height="14"
    fill="none"
    aria-hidden="true"
  >
    <path
      d="M9.5 4.25 5.75 8l3.75 3.75M13 4.25 9.25 8 13 11.75"
      stroke="currentColor"
      strokeWidth="1.5"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);

/** 展开左侧栏图标：用于左侧边缘半圆拉手的极简单右折线 */
export const ExpandLeftIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 12 12"
    width="11"
    height="11"
    fill="none"
    aria-hidden="true"
  >
    <path
      d="M4.5 2.75 7.75 6 4.5 9.25"
      stroke="currentColor"
      strokeWidth="1.6"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);

/** 收起右侧栏图标：极简线性双右折线（ChevronsRight） */
export const CollapseRightIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 16 16"
    width="14"
    height="14"
    fill="none"
    aria-hidden="true"
  >
    <path
      d="M6.5 4.25 10.25 8 6.5 11.75M3 4.25 6.75 8 3 11.75"
      stroke="currentColor"
      strokeWidth="1.5"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);

/** 展开右侧栏图标：用于右侧边缘半圆拉手的极简单左折线 */
export const ExpandRightIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 12 12"
    width="11"
    height="11"
    fill="none"
    aria-hidden="true"
  >
    <path
      d="M7.5 2.75 4.25 6 7.5 9.25"
      stroke="currentColor"
      strokeWidth="1.6"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);

/** 专注画布 / 恢复面板图标：2 笔斜向 45° 外扩或内收极简双箭头 */
export const FocusCanvasIcon: React.FC<{ active?: boolean; className?: string }> = ({
  active = false,
  className
}) => (
  <svg
    className={className}
    viewBox="0 0 16 16"
    width="14"
    height="14"
    fill="none"
    aria-hidden="true"
  >
    {active ? (
      <path
        d="M13.5 6.5h-4v-4M9.5 6.5 13.5 2.5M2.5 9.5h4v4M6.5 9.5 2.5 13.5"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
    ) : (
      <path
        d="M9.5 2.5h4v4M13.5 2.5 9 7M6.5 13.5h-4v-4M2.5 13.5 7 9"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
    )}
  </svg>
);

export const ZoomMinusIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 12 12"
    width="12"
    height="12"
    fill="none"
    aria-hidden="true"
  >
    <path d="M2.5 6h7" stroke="currentColor" strokeWidth="1.45" strokeLinecap="round" />
  </svg>
);

export const ZoomPlusIcon: React.FC<IconProps> = ({ className }) => (
  <svg
    className={className}
    viewBox="0 0 12 12"
    width="12"
    height="12"
    fill="none"
    aria-hidden="true"
  >
    <path d="M6 2.5v7M2.5 6h7" stroke="currentColor" strokeWidth="1.45" strokeLinecap="round" />
  </svg>
);
