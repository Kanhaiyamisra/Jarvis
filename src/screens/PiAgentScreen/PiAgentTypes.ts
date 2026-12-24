export type PiTab = 'agent' | 'files' | 'tree' | 'terminal' | 'config';

export interface PiProject {
  name: string;
  path: string;
  lastModified?: number;
}

export interface PiFileEntry {
  name: string;
  path: string;
  relativePath: string;
  isDirectory: boolean;
  size: number;
  depth: number;
}

export interface PiRuntimeStatus {
  nativeLibDir: string;
  workspaceRoot: string;
  piConfigDir: string;
  piExtracted: boolean;
  piVersion: string;
  hasNode: boolean;
  hasBusybox: boolean;
  hasGit: boolean;
  hasRg: boolean;
  hasJarvisWeb: boolean;
  rpcRunning: boolean;
  terminalRunning: boolean;
}

export interface PiToolExecution {
  id: string;
  name: string;
  args: Record<string, unknown>;
  status: 'running' | 'completed' | 'error' | 'awaiting_approval';
  output?: string;
  diff?: string;
  startedAt: number;
  endedAt?: number;
}

export interface PiChatEntry {
  id: string;
  role: 'user' | 'assistant' | 'system' | 'tool';
  text: string;
  thinking?: string;
  timestamp: number;
  tool?: PiToolExecution;
  streaming?: boolean;
  error?: boolean;
}

export interface PiSlashCommand {
  command: string;
  description: string;
  localAction?: boolean;
}

export const PI_SLASH_COMMANDS: PiSlashCommand[] = [
  {command: '/new', description: 'Start a fresh Pi session'},
  {command: '/compact', description: 'Compact conversation context now'},
  {command: '/tree', description: 'Open session branch tree view', localAction: true},
  {command: '/fork', description: 'Fork session from current state'},
  {command: '/resume', description: 'List and resume saved sessions'},
  {command: '/model', description: 'Show or switch active model'},
  {command: '/thinking', description: 'Cycle thinking mode (off/low/medium/high)'},
  {command: '/reload', description: 'Reload AGENTS.md, skills & extensions'},
  {command: '/export', description: 'Export session transcript to shareable HTML', localAction: true},
];

export interface PiSessionStats {
  contextUsed?: number;
  contextWindow?: number;
  totalTokens?: number;
  turnCount: number;
  compacting: boolean;
}
