import React from 'react';
import { AuthSession } from '../utils/authClient';
import { AccountProfilePanel } from '../components/AccountProfilePanel';

export interface ProfilePageProps {
  auth: AuthSession;
  onRefreshAuth: () => Promise<void>;
  onLogout: () => Promise<void> | void;
}

export const ProfilePage: React.FC<ProfilePageProps> = ({
  auth,
  onRefreshAuth,
  onLogout
}) => {
  return (
    <div className="mp-page-shell">
      <div className="mp-page-head">
        <div className="mp-page-title-block">
          <h1>个人中心</h1>
          <span className="mp-page-summary">个人资料、界面偏好与账号安全</span>
        </div>
      </div>

      <AccountProfilePanel
        auth={auth}
        onLogout={onLogout}
        onRefreshAuth={onRefreshAuth}
      />
    </div>
  );
};
