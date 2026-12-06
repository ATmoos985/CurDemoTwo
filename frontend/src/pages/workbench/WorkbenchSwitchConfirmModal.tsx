import React from 'react';
import { ActionModal } from '../../components/ui/PagePrimitives';

export interface PendingConfirmAction {
  title: string;
  description: string;
  action: () => void;
}

interface WorkbenchSwitchConfirmModalProps {
  pendingConfirm: PendingConfirmAction | null;
  onCancel: () => void;
  onConfirm: () => void;
}

export const WorkbenchSwitchConfirmModal: React.FC<WorkbenchSwitchConfirmModalProps> = ({
  pendingConfirm,
  onCancel,
  onConfirm
}) => (
  <ActionModal
    open={Boolean(pendingConfirm)}
    title={pendingConfirm?.title || '确认切换操作'}
    onClose={onCancel}
    onConfirm={onConfirm}
    submitLabel="确认切换"
    maxWidth={440}
  >
    <p style={{ margin: '0 0 16px', fontSize: 13, lineHeight: 1.6 }}>
      {pendingConfirm?.description}
    </p>
  </ActionModal>
);
