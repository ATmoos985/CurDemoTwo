import React, { useEffect, useState } from 'react';
import { ModalDialog } from '../../components/ModalDialog';
import { toast } from '../../lib/core/util.js';
import {
  ROLE_OPTIONS,
  UserAccountView,
  createUser,
  deleteUser,
  forceLogoutUser,
  resetUserPassword,
  updateUser,
  updateUserStatus
} from '../../utils/securityApi';

export type ConfirmGovernanceAction =
  | { kind: 'toggle-status'; user: UserAccountView; nextEnabled: boolean }
  | { kind: 'force-logout'; user: UserAccountView }
  | { kind: 'delete'; user: UserAccountView };

export interface CreateUserModalProps {
  open: boolean;
  callerIsSuperAdmin: boolean;
  onClose: () => void;
  onSuccess: () => Promise<void> | void;
}

export const CreateUserModal: React.FC<CreateUserModalProps> = ({
  open,
  callerIsSuperAdmin,
  onClose,
  onSuccess
}) => {
  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [role, setRole] = useState('PLANNER');
  const [department, setDepartment] = useState('');
  const [phone, setPhone] = useState('');
  const [password, setPassword] = useState('');
  const [mustChangePassword, setMustChangePassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [modalErr, setModalErr] = useState('');

  useEffect(() => {
    if (open) {
      setModalErr('');
    }
  }, [open]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (submitting) return;
    setModalErr('');
    setSubmitting(true);
    try {
      await createUser({
        username: username.trim(),
        displayName: displayName.trim() || username.trim(),
        role,
        roles: [role],
        department: department.trim() || undefined,
        phone: phone.trim() || undefined,
        password,
        mustChangePassword
      });
      toast(`已创建操作员账号 ${username.trim()}`);
      setUsername('');
      setDisplayName('');
      setDepartment('');
      setPhone('');
      setPassword('');
      setMustChangePassword(false);
      onClose();
      await onSuccess();
    } catch (err: any) {
      setModalErr(err?.message || '创建用户失败');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalDialog open={open} title="新建操作员账户" maxWidth={480} onClose={onClose}>
      <form className="sec-dialog-form" onSubmit={handleSubmit}>
        {modalErr && (
          <div className="sec-feedback is-err" role="alert">
            <span>{modalErr}</span>
          </div>
        )}
        <div className="sec-form-two-col">
          <div className="sec-field-group">
            <label htmlFor="create-user-name">用户名（2-64 位字母数字及 . _ -）</label>
            <input
              id="create-user-name"
              type="text"
              className="field num"
              required
              pattern="^[A-Za-z0-9._-]{2,64}$"
              placeholder="如 operator_02"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
            />
          </div>
          <div className="sec-field-group">
            <label htmlFor="create-user-display">显示名称</label>
            <input
              id="create-user-display"
              type="text"
              className="field"
              placeholder="如 裁床二班张工"
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
            />
          </div>
        </div>
        <div className="sec-form-two-col">
          <div className="sec-field-group">
            <label htmlFor="create-user-role">主岗位角色</label>
            <select
              id="create-user-role"
              className="field"
              value={role}
              onChange={(e) => setRole(e.target.value)}
            >
              {ROLE_OPTIONS.filter((r) => callerIsSuperAdmin || r.value !== 'ADMIN').map((r) => (
                <option key={r.value} value={r.value}>
                  {r.label}
                </option>
              ))}
            </select>
          </div>
          <div className="sec-field-group">
            <label htmlFor="create-user-dept">部门 / 车间（可选）</label>
            <input
              id="create-user-dept"
              type="text"
              className="field"
              placeholder="如 一号裁剪车间"
              value={department}
              onChange={(e) => setDepartment(e.target.value)}
            />
          </div>
        </div>
        <div className="sec-form-two-col">
          <div className="sec-field-group">
            <label htmlFor="create-user-pwd">初始密码（至少 6 位）</label>
            <input
              id="create-user-pwd"
              type="password"
              className="field"
              required
              minLength={6}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
            />
          </div>
          <div className="sec-field-group">
            <label htmlFor="create-user-phone">联系方式（可选）</label>
            <input
              id="create-user-phone"
              type="text"
              className="field num"
              placeholder="工位分机或手机号"
              value={phone}
              onChange={(e) => setPhone(e.target.value)}
            />
          </div>
        </div>
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, cursor: 'pointer' }}>
          <input
            type="checkbox"
            checked={mustChangePassword}
            onChange={(e) => setMustChangePassword(e.target.checked)}
          />
          <span>标记首次登录后提醒修改密码</span>
        </label>
        <div className="sec-dialog-foot">
          <button type="button" className="btn sm" onClick={onClose}>
            取消
          </button>
          <button type="submit" className="btn pri sm" disabled={submitting}>
            {submitting ? '正在创建…' : '创建用户'}
          </button>
        </div>
      </form>
    </ModalDialog>
  );
};

export interface EditUserModalProps {
  target: UserAccountView | null;
  callerIsSuperAdmin: boolean;
  onClose: () => void;
  onSuccess: () => Promise<void> | void;
}

export const EditUserModal: React.FC<EditUserModalProps> = ({
  target,
  callerIsSuperAdmin,
  onClose,
  onSuccess
}) => {
  const [displayName, setDisplayName] = useState('');
  const [role, setRole] = useState('PLANNER');
  const [department, setDepartment] = useState('');
  const [phone, setPhone] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [modalErr, setModalErr] = useState('');

  useEffect(() => {
    if (target) {
      setDisplayName(target.displayName || target.username);
      setRole(target.role || 'PLANNER');
      setDepartment(target.department || '');
      setPhone(target.phone || '');
      setModalErr('');
    }
  }, [target]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!target || submitting) return;
    setModalErr('');
    setSubmitting(true);
    try {
      await updateUser(target.username, {
        displayName: displayName.trim() || target.username,
        role,
        department: department.trim(),
        phone: phone.trim()
      });
      toast(`已更新 ${target.username} 的资料与角色`);
      onClose();
      await onSuccess();
    } catch (err: any) {
      setModalErr(err?.message || '更新用户失败');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalDialog open={Boolean(target)} title={`编辑账户：${target?.username || ''}`} maxWidth={460} onClose={onClose}>
      <form className="sec-dialog-form" onSubmit={handleSubmit}>
        {modalErr && (
          <div className="sec-feedback is-err" role="alert">
            <span>{modalErr}</span>
          </div>
        )}
        <div className="sec-field-group">
          <label htmlFor="edit-user-display">显示名称</label>
          <input
            id="edit-user-display"
            type="text"
            className="field"
            required
            value={displayName}
            onChange={(e) => setDisplayName(e.target.value)}
          />
        </div>
        <div className="sec-form-two-col">
          <div className="sec-field-group">
            <label htmlFor="edit-user-role">主岗位角色</label>
            <select
              id="edit-user-role"
              className="field"
              disabled={Boolean(target?.superAdmin)}
              value={role}
              onChange={(e) => setRole(e.target.value)}
            >
              {ROLE_OPTIONS.filter((r) => callerIsSuperAdmin || r.value !== 'ADMIN' || role === 'ADMIN').map((r) => (
                <option key={r.value} value={r.value}>
                  {r.label}
                </option>
              ))}
            </select>
          </div>
          <div className="sec-field-group">
            <label htmlFor="edit-user-dept">部门 / 车间</label>
            <input
              id="edit-user-dept"
              type="text"
              className="field"
              placeholder="如 一号裁剪车间"
              value={department}
              onChange={(e) => setDepartment(e.target.value)}
            />
          </div>
        </div>
        <div className="sec-field-group">
          <label htmlFor="edit-user-phone">联系方式</label>
          <input
            id="edit-user-phone"
            type="text"
            className="field num"
            placeholder="工位分机或手机号"
            value={phone}
            onChange={(e) => setPhone(e.target.value)}
          />
        </div>
        <div className="sec-dialog-foot">
          <button type="button" className="btn sm" onClick={onClose}>
            取消
          </button>
          <button type="submit" className="btn pri sm" disabled={submitting}>
            {submitting ? '正在保存…' : '保存变更'}
          </button>
        </div>
      </form>
    </ModalDialog>
  );
};

export interface ResetPasswordModalProps {
  target: UserAccountView | null;
  onClose: () => void;
  onSuccess: () => Promise<void> | void;
}

export const ResetPasswordModal: React.FC<ResetPasswordModalProps> = ({
  target,
  onClose,
  onSuccess
}) => {
  const [newPwd, setNewPwd] = useState('');
  const [mustChange, setMustChange] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [modalErr, setModalErr] = useState('');

  useEffect(() => {
    if (target) {
      setNewPwd('');
      setMustChange(true);
      setModalErr('');
    }
  }, [target]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!target || submitting) return;
    setModalErr('');
    setSubmitting(true);
    try {
      const res = await resetUserPassword(target.username, newPwd, mustChange);
      toast(`已重置 ${target.username} 密码（令牌版本升至 v${res.tokenVersion}）`);
      onClose();
      await onSuccess();
    } catch (err: any) {
      setModalErr(err?.message || '重置密码失败');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalDialog open={Boolean(target)} title={`重置密码：${target?.username || ''}`} maxWidth={420} onClose={onClose}>
      <form className="sec-dialog-form" onSubmit={handleSubmit}>
        {modalErr && (
          <div className="sec-feedback is-err" role="alert">
            <span>{modalErr}</span>
          </div>
        )}
        <p className="muted" style={{ margin: 0, fontSize: 12 }}>
          重置密码会立即使该账号所有既有的登录令牌失效。
        </p>
        <div className="sec-field-group">
          <label htmlFor="reset-user-pwd">新密码（至少 6 位）</label>
          <input
            id="reset-user-pwd"
            type="password"
            className="field"
            required
            minLength={6}
            value={newPwd}
            onChange={(e) => setNewPwd(e.target.value)}
          />
        </div>
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 12, cursor: 'pointer' }}>
          <input
            type="checkbox"
            checked={mustChange}
            onChange={(e) => setMustChange(e.target.checked)}
          />
          <span>登录后提醒操作员更新密码</span>
        </label>
        <div className="sec-dialog-foot">
          <button type="button" className="btn sm" onClick={onClose}>
            取消
          </button>
          <button type="submit" className="btn pri sm" disabled={submitting}>
            {submitting ? '正在提交…' : '确认重置密码'}
          </button>
        </div>
      </form>
    </ModalDialog>
  );
};

export interface ConfirmGovernanceModalProps {
  action: ConfirmGovernanceAction | null;
  onClose: () => void;
  onSuccess: () => Promise<void> | void;
}

export const ConfirmGovernanceModal: React.FC<ConfirmGovernanceModalProps> = ({
  action,
  onClose,
  onSuccess
}) => {
  const [submitting, setSubmitting] = useState(false);
  const [modalErr, setModalErr] = useState('');

  useEffect(() => {
    if (action) setModalErr('');
  }, [action]);

  const title = !action
    ? ''
    : action.kind === 'delete'
    ? `确认删除账号：${action.user.username}`
    : action.kind === 'force-logout'
    ? `强制踢下线：${action.user.username}`
    : `${action.nextEnabled ? '启用' : '禁用'}账号：${action.user.username}`;

  const handleConfirm = async () => {
    if (!action || submitting) return;
    setModalErr('');
    setSubmitting(true);
    try {
      if (action.kind === 'toggle-status') {
        const updated = await updateUserStatus(action.user.username, action.nextEnabled);
        toast(
          updated.enabled
            ? `已启用账号 ${updated.username}`
            : `已禁用账号 ${updated.username}，其存量令牌已立即吊销`
        );
      } else if (action.kind === 'force-logout') {
        const updated = await forceLogoutUser(action.user.username);
        toast(`已强制下线 ${updated.username}（令牌版本升至 v${updated.tokenVersion}）`);
      } else if (action.kind === 'delete') {
        await deleteUser(action.user.username);
        toast(`已删除账号 ${action.user.username}`);
      }
      onClose();
      await onSuccess();
    } catch (err: any) {
      setModalErr(err?.message || '操作失败');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <ModalDialog open={Boolean(action)} title={title} maxWidth={430} onClose={onClose}>
      {action && (
        <div className="sec-dialog-form">
          {modalErr && (
            <div className="sec-feedback is-err" role="alert">
              <span>{modalErr}</span>
            </div>
          )}
          <div className={`sec-feedback ${action.kind === 'delete' ? 'is-err' : 'is-warn'}`}>
            <strong>
              {action.kind === 'delete'
                ? '此操作将永久移除该操作员账号（审计日志保留留痕）'
                : action.kind === 'force-logout'
                ? '将立即递增令牌版本并使该账号全部在线会话失效'
                : action.nextEnabled
                ? '确认重新启用该操作员账号？'
                : '禁用后该账号所有在线令牌将立即失效且无法登录'}
            </strong>
            <span>
              目标账号：{action.user.displayName}（<code className="num">{action.user.username}</code>）
            </span>
          </div>
          <div className="sec-dialog-foot">
            <button type="button" className="btn sm" onClick={onClose}>
              取消
            </button>
            <button
              type="button"
              className={`btn sm ${action.kind === 'delete' ? 'mp-btn-danger' : 'pri'}`}
              disabled={submitting}
              onClick={() => void handleConfirm()}
            >
              {submitting ? '正在执行…' : '确认执行'}
            </button>
          </div>
        </div>
      )}
    </ModalDialog>
  );
};
