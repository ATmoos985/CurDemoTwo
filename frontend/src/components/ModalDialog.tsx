import React, { useId, useRef } from 'react';
import { createPortal } from 'react-dom';
import { useNativeDialog } from '../utils/domHooks';

declare module 'react' {
  interface DialogHTMLAttributes<T> extends HTMLAttributes<T> {
    closedby?: 'any' | 'closerequest' | 'none';
  }
  interface HTMLAttributes<T> {
    focusgroup?: string;
  }
}

export interface ModalDialogProps {
  open: boolean;
  title: string;
  onClose: () => void;
  maxWidth?: number;
  children: React.ReactNode;
}

/**
 * Native modal <dialog> following Google Chrome Modern Web Guidance:
 * - Opens via showModal() for top-layer rendering, inert background, focus containment, and Esc dismissal
 * - Uses declarative closedby="any" with pointer-coordinate fallback where closedBy is unsupported
 * - Resets dialog.returnValue on close so stale return values never leak
 */
export const ModalDialog: React.FC<ModalDialogProps> = ({
  open,
  title,
  onClose,
  maxWidth = 640,
  children
}) => {
  const dialogRef = useRef<HTMLDialogElement | null>(null);
  const titleId = useId();
  useNativeDialog(dialogRef, open, onClose);

  const dialogNode = (
    <dialog
      ref={dialogRef}
      closedby="any"
      aria-labelledby={titleId}
      className="native-modal-dialog"
      style={{ ['--modal-max-w' as string]: `${maxWidth}px` } as React.CSSProperties}
    >
      <div className="native-modal-head">
        <h2 id={titleId}>{title}</h2>
        <button
          type="button"
          className="btn sm"
          aria-label="关闭对话框"
          onClick={() => dialogRef.current?.close()}
        >
          关闭
        </button>
      </div>
      <div className="native-modal-body">{children}</div>
    </dialog>
  );

  // Portal 到 document.body 避免与外层 SettingsModal/AccountMenuDrawer 等 <dialog> 形成 DOM 嵌套；
  // SSR 单测无 document 时安全回退直接返回节点
  return typeof document !== 'undefined' ? createPortal(dialogNode, document.body) : dialogNode;
};
