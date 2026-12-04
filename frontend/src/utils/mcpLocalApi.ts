import { requestJSON } from '../lib/core/util.js';
import type { McpHostFlags } from './mcpCatalog';

export type LocalMcpClientId = 'codex' | 'claude-desktop' | 'claude-code' | 'workbuddy' | 'cursor';

export interface LocalMcpClientStatus {
  id: LocalMcpClientId;
  label: string;
  format: 'TOML' | 'JSON';
  configPath: string;
  clientDetected: boolean;
  connected: boolean;
  enabled: boolean;
  entryMatchesCurrentRepo: boolean;
  configuredApiUrl: string | null;
  configuredFlags: McpHostFlags | null;
  hasAgentToken: boolean;
  restartHint: string;
}

export interface LocalMcpStatusView {
  deploymentMode: 'local' | 'cloud';
  localConnectAvailable: boolean;
  localConnectDisabledReason: string | null;
  apiOrigin: string;
  cloudMcpEndpoint: string;
  repoRoot: string;
  entryScriptPath: string;
  entryScriptExists: boolean;
  nodeAvailable: boolean;
  nodeVersion: string | null;
  dependenciesInstalled: boolean;
  authEnabled: boolean;
  clients: LocalMcpClientStatus[];
}

export interface LocalMcpConnectPayload {
  clientId: LocalMcpClientId;
  flags: McpHostFlags;
  agentToken?: string;
  autoIssueToken?: boolean;
  apiUrl?: string;
  preserveExistingTokenWhenBlank?: boolean;
}

export interface LocalMcpConnectResponse {
  connected: boolean;
  client: LocalMcpClientStatus;
  issuedAgent: {
    agentId: string;
    name: string;
    ownerUsername: string;
    scopes: string[];
  } | null;
  backupPath: string | null;
  createdNew: boolean;
  restartHint: string;
  message: string;
}

export interface LocalMcpDisconnectResponse {
  connected: boolean;
  client: LocalMcpClientStatus;
  backupPath: string | null;
  message: string;
}

export interface LocalMcpProbeResponse {
  ok: boolean;
  nodeVersion: string | null;
  toolCount: number;
  sampleTools: string[];
  elapsedMs: number;
  message: string;
}

export function fetchLocalMcpStatus(): Promise<LocalMcpStatusView> {
  return requestJSON('/api/v2/mcp/local/status');
}

export function connectLocalMcpClient(
  payload: LocalMcpConnectPayload
): Promise<LocalMcpConnectResponse> {
  return requestJSON('/api/v2/mcp/local/connect', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}

export function disconnectLocalMcpClient(
  clientId: LocalMcpClientId
): Promise<LocalMcpDisconnectResponse> {
  return requestJSON('/api/v2/mcp/local/disconnect', {
    method: 'POST',
    body: JSON.stringify({ clientId })
  });
}

export function probeLocalMcpAdapter(payload: {
  flags: McpHostFlags;
  agentToken?: string;
  apiUrl?: string;
}): Promise<LocalMcpProbeResponse> {
  return requestJSON('/api/v2/mcp/local/probe', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
}
